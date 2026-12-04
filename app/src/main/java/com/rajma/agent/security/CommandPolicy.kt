package com.rajma.agent.security

/** Effect of a policy rule for a matched action. */
enum class PolicyEffect { ALLOW, DENY, ASK }

data class PolicyRule(
    val pattern: String,
    val effect: PolicyEffect,
    val description: String = "",
)

/** Outcome of evaluating one action against the policy stack. */
data class PolicyDecision(
    val effect: PolicyEffect,
    val matchedRule: String? = null,
    val reason: String = "",
    val riskScore: Int = 10,
) {
    val isAllowed: Boolean get() = effect == PolicyEffect.ALLOW
    val needsApproval: Boolean get() = effect == PolicyEffect.ASK
}

/**
 * Layered command guardrail.
 *
 * Layer 1 (host): the agent's execution surface is the session workspace directory; everything
 *   outside is unreachable (enforced by [PathGuard] + the sandbox runner).
 * Layer 2 (tool): this policy — parsed from the workspace `.opencode.json`, with safe built-in
 *   defaults. Rules are globs of the form `Tool(arg glob)`, e.g. `Bash(sudo *)`. A leading
 *   `**` in an argument glob matches across path separators, so the credential rules read
 *   `Read(` followed by the glob for `.env` at any depth.
 * Layer 3 (human): [PolicyEffect.ASK] outcomes become [com.rajma.agent.core.ApprovalRequest]s
 *   bound to the exact arguments, so a captured approval cannot be replayed.
 */
class CommandPolicy private constructor(
    private val rules: List<PolicyRule>,
    private val source: String,
) {

    fun describeRules(): List<PolicyRule> = rules

    fun source(): String = source

    /** Evaluate a tool action. `argument` is the human-readable signature of the call. */
    fun evaluate(tool: String, argument: String): PolicyDecision {
        val signatures = signaturesFor(tool, argument)
        // Deny wins over everything; ASK beats ALLOW; explicit rules beat tool-class defaults.
        val matched = rules.filter { matches(it.pattern, tool, signatures) }
        matched.firstOrNull { it.effect == PolicyEffect.DENY }?.let { deny ->
            return PolicyDecision(
                effect = PolicyEffect.DENY,
                matchedRule = deny.pattern,
                reason = deny.description.ifBlank { "Denied by policy: ${deny.pattern}" },
                riskScore = 100,
            )
        }
        matched.firstOrNull { it.effect == PolicyEffect.ASK }?.let { ask ->
            return PolicyDecision(
                effect = PolicyEffect.ASK,
                matchedRule = ask.pattern,
                reason = ask.description.ifBlank { "Requires approval: ${ask.pattern}" },
                riskScore = 70,
            )
        }
        val allow = matched.firstOrNull { it.effect == PolicyEffect.ALLOW }
        val risk = RiskScorer.score(tool, signatures.primary)
        return if (allow != null) {
            PolicyDecision(
                PolicyEffect.ALLOW, allow.pattern,
                allow.description.ifBlank { "Allowed by policy: ${allow.pattern}" },
                risk,
            )
        } else {
            PolicyDecision(
                PolicyEffect.ASK, null,
                "No rule matched — defaulting to explicit approval",
                risk,
            )
        }
    }

    private fun matches(pattern: String, tool: String, signatures: ActionSignatures): Boolean {
        val (patternTool, patternArg) = splitPattern(pattern) ?: return false
        val toolClass = when (tool.lowercase()) {
            "read_file" -> "read"
            "write_file" -> "write"
            "edit_file" -> "edit"
            "delete_file" -> "delete"
            "run_command", "bash", "shell", "terminal" -> "bash"
            else -> tool.lowercase()
        }
        if (!patternTool.equals(toolClass, ignoreCase = true) &&
            patternTool != "*" && patternTool != "Any"
        ) return false
        if (patternArg == null || patternArg == "*") return true
        return signatures.matchAny(patternArg)
    }

    private fun splitPattern(pattern: String): Pair<String, String?>? {
        val open = pattern.indexOf('(')
        if (open < 0 || !pattern.endsWith(")")) return pattern to null
        return pattern.substring(0, open) to pattern.substring(open + 1, pattern.length - 1)
    }

    companion object {
        /** A call can be matched by several equivalent signatures. */
        data class ActionSignatures(
            val primary: String,
            val alternates: List<String>,
        ) {
            fun matchAny(pattern: String): Boolean =
                (listOf(primary) + alternates).any { Glob.matches(pattern, it) }
        }

        fun signaturesFor(tool: String, argument: String): ActionSignatures {
            val arg = argument.trim()
            return when (tool.lowercase()) {
                "run_command", "bash", "shell" -> ActionSignatures(
                    arg,
                    listOf("run_command $arg", "shell $arg", "terminal $arg"),
                )
                "read_file" -> ActionSignatures(arg, listOf("Read($arg)", "read $arg"))
                "write_file" -> ActionSignatures(arg, listOf("Write($arg)", "write $arg"))
                "edit_file" -> ActionSignatures(arg, listOf("Edit($arg)", "edit $arg"))
                "delete_file" -> ActionSignatures(arg, listOf("Delete($arg)", "delete $arg"))
                "git_status" -> ActionSignatures("git status", listOf(arg))
                "git_diff" -> ActionSignatures("git diff", listOf(arg))
                "git_log" -> ActionSignatures("git log", listOf(arg))
                "git_commit" -> ActionSignatures("git commit", listOf("git commit $arg"))
                "git_push" -> ActionSignatures("git push", listOf("git push $arg"))
                else -> ActionSignatures(arg, listOf("$tool $arg"))
            }
        }

        fun default(): CommandPolicy = CommandPolicy(builtinRules(), "built-in defaults")

        fun fromJson(json: String): CommandPolicy {
            // Minimal parser: avoids a kotlinx-serialization round trip so security code stays
            // dependency-free and unit-testable on the JVM.
            val rules = mutableListOf<PolicyRule>()
            val permissionBlock = Regex("\"permissions\"\\s*:\\s*\\{([^}]*)\\}", RegexOption.DOT_MATCHES_ALL)
                .find(json)?.groupValues?.get(1)
            if (permissionBlock != null) {
                for ((key, effect) in listOf(
                    "allow" to PolicyEffect.ALLOW,
                    "deny" to PolicyEffect.DENY,
                    "ask" to PolicyEffect.ASK,
                )) {
                    val array = Regex("\"$key\"\\s*:\\s*\\[([^]]*)\\]", RegexOption.DOT_MATCHES_ALL)
                        .find(permissionBlock)?.groupValues?.get(1) ?: continue
                    Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(array).forEach { m ->
                        rules += PolicyRule(m.groupValues[1].replace("\\\"", "\""), effect)
                    }
                }
            }
            return CommandPolicy(rules, ".opencode.json")
        }

        /** Built-in defaults. Deliberately conservative: unmatched actions ask. */
        fun builtinRules(): List<PolicyRule> = listOf(
            PolicyRule("Bash(rm -rf /*)", PolicyEffect.DENY, "Refuses to delete the whole filesystem"),
            PolicyRule("Bash(rm -rf ~*)", PolicyEffect.DENY, "Refuses to delete the home directory"),
            PolicyRule("Bash(rm -rf \$HOME*)", PolicyEffect.DENY, "Refuses to delete the home directory"),
            PolicyRule("Bash(sudo *)", PolicyEffect.DENY, "No privilege escalation"),
            PolicyRule("Bash(su *)", PolicyEffect.DENY, "No user switching"),
            PolicyRule("Bash(mkfs*)", PolicyEffect.DENY, "No filesystem formatting"),
            PolicyRule("Bash(dd if=*)", PolicyEffect.DENY, "No raw disk writes"),
            PolicyRule("Bash(:(){*)", PolicyEffect.DENY, "Fork bombs are denied"),
            PolicyRule("Bash(*> /dev/*)", PolicyEffect.DENY, "No writes to device nodes"),
            PolicyRule("Bash(chmod -R 777*)", PolicyEffect.DENY, "World-writable trees are denied"),
            PolicyRule("Bash(git push*)", PolicyEffect.ASK, "Publishing code needs approval"),
            PolicyRule("Bash(git push --force*)", PolicyEffect.DENY, "Force pushes are denied"),
            PolicyRule("Bash(git reset --hard*)", PolicyEffect.ASK, "Destructive reset needs approval"),
            PolicyRule("Bash(git clean*)", PolicyEffect.ASK, "Untracked file deletion needs approval"),
            PolicyRule("Bash(rm *)", PolicyEffect.ASK, "Deletions need approval"),
            PolicyRule("Bash(curl *)", PolicyEffect.ASK, "Network egress needs approval"),
            PolicyRule("Bash(wget *)", PolicyEffect.ASK, "Network egress needs approval"),
            PolicyRule("Bash(nc *)", PolicyEffect.ASK, "Raw network access needs approval"),
            PolicyRule("Bash(ssh *)", PolicyEffect.ASK, "Outbound SSH needs approval"),
            PolicyRule("Bash(scp *)", PolicyEffect.ASK, "Outbound copy needs approval"),
            PolicyRule("Read(**/.env)", PolicyEffect.DENY, "Credential files are off-limits"),
            PolicyRule("Read(**/.ssh/**)", PolicyEffect.DENY, "SSH material is off-limits"),
            PolicyRule("Read(**/.aws/**)", PolicyEffect.DENY, "Cloud credentials are off-limits"),
            PolicyRule("Read(**/.kube/**)", PolicyEffect.DENY, "Kubernetes credentials are off-limits"),
            PolicyRule("Read(**/*.pem)", PolicyEffect.DENY, "Private keys are off-limits"),
            PolicyRule("Read(**/*.key)", PolicyEffect.DENY, "Private keys are off-limits"),
            PolicyRule("Read(**/id_rsa*)", PolicyEffect.DENY, "SSH private keys are off-limits"),
            PolicyRule("Read(**/*.keystore)", PolicyEffect.DENY, "Keystores are off-limits"),
            PolicyRule("Read(**/*.jks)", PolicyEffect.DENY, "Keystores are off-limits"),
            PolicyRule("Read(workspace/**)", PolicyEffect.ALLOW, "Workspace files are readable"),
            PolicyRule("Write(workspace/**)", PolicyEffect.ALLOW, "Workspace files are writable"),
            PolicyRule("Edit(workspace/**)", PolicyEffect.ALLOW, "Workspace files are editable"),
            PolicyRule("Delete(workspace/**)", PolicyEffect.ASK, "Deleting workspace files needs approval"),
            PolicyRule("Bash(git status*)", PolicyEffect.ALLOW, "Read-only git"),
            PolicyRule("Bash(git diff*)", PolicyEffect.ALLOW, "Read-only git"),
            PolicyRule("Bash(git log*)", PolicyEffect.ALLOW, "Read-only git"),
            PolicyRule("Bash(git add*)", PolicyEffect.ALLOW, "Staging is reversible"),
            PolicyRule("Bash(git commit*)", PolicyEffect.ASK, "Commits are recorded history"),
            PolicyRule("Bash(ls*)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(cat *)", PolicyEffect.ALLOW, "Read-only inside the sandbox"),
            PolicyRule("Bash(pwd)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(grep *)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(find *)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(head *)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(tail *)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(wc *)", PolicyEffect.ALLOW, "Read-only"),
            PolicyRule("Bash(mkdir *)", PolicyEffect.ALLOW, "Creating directories is reversible"),
            PolicyRule("Bash(touch *)", PolicyEffect.ALLOW, "Creating empty files is reversible"),
        )
    }
}

/** Tiny glob matcher used by the policy layer. Supports `*`, `**`, `?` and character classes. */
object Glob {
    private val cache = HashMap<String, Regex>()

    fun matches(pattern: String, text: String): Boolean =
        regex(pattern).matches(text)

    private fun regex(pattern: String): Regex = synchronized(cache) {
        cache.getOrPut(pattern) {
            val sb = StringBuilder(pattern.length + 8)
            sb.append('^')
            var i = 0
            while (i < pattern.length) {
                val c = pattern[i]
                when {
                    c == '*' && i + 1 < pattern.length && pattern[i + 1] == '*' -> {
                        // `**` matches across path separators (and any length).
                        sb.append(".*"); i += 2
                        if (i < pattern.length && pattern[i] == '/') i++
                    }
                    c == '*' && i == pattern.length - 1 -> {
                        // A trailing `*` means "everything that follows": command globs like
                        // `Bash(sudo *)` must match `sudo rm -rf /data` (slashes included).
                        sb.append("[\\s\\S]*"); i++
                    }
                    c == '*' -> { sb.append("[^/]*"); i++ }
                    c == '?' -> { sb.append('.'); i++ }
                    c == '.' || c == '(' || c == ')' || c == '+' || c == '|' ||
                        c == '^' || c == '$' || c == '@' || c == '%' ||
                        c == '{' || c == '}' -> {
                        sb.append('\\').append(c); i++
                    }
                    c == '[' -> {
                        val end = pattern.indexOf(']', i)
                        if (end < 0) { sb.append("\\["); i++ } else {
                            sb.append(pattern, i, end + 1); i = end + 1
                        }
                    }
                    else -> { sb.append(c); i++ }
                }
            }
            sb.append('$')
            Regex(sb.toString())
        }
    }
}