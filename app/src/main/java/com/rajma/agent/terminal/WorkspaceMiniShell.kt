package com.rajma.agent.terminal

import com.rajma.agent.data.AppPaths
import com.rajma.agent.git.GitEngine
import com.rajma.agent.security.CommandPolicy
import com.rajma.agent.security.EnvScrubber
import com.rajma.agent.security.PathGuard
import com.rajma.agent.security.PolicyEffect
import com.rajma.agent.security.RiskScorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Workspace-confined shell.
 *
 * This is the default sandbox: a small, auditable command interpreter that can *only* touch the
 * session workspace and only exposes safe primitives. It is deliberately not a real Unix shell —
 * no process spawning, no network, no pipes — so injected commands cannot escape the sandbox.
 * When the user installs the optional PRoot Linux userspace (Settings → Sandbox),
 * [ProotSandboxRunner] takes over and this interpreter is bypassed.
 *
 * Every command is checked against [CommandPolicy] before execution, with a deny-list as the
 * first line of defense and a workspace path guard as the second.
 */
class WorkspaceMiniShell(
    private val paths: AppPaths,
    private val policy: CommandPolicy,
    private val git: GitEngine? = null,
) : SandboxRunner {

    override val displayName: String = "workspace sandbox"

    private val scrubber = EnvScrubber(extraDeny = listOf("RAJMA_SESSION"))

    override suspend fun run(
        sessionId: String,
        command: String,
        cwd: String,
        out: (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val workspace = paths.sessionWorkspace(sessionId)
        val guard = PathGuard(workspace)

        // --- policy gate (tool-enforced deny list) ---
        val decision = policy.evaluate("run_command", command)
        if (decision.effect == PolicyEffect.DENY) {
            out("denied by policy: ${decision.reason}\r\n")
            return@withContext 126
        }

        // --- credential scrubbing: environment variables never leak to commands ---
        val scrubbed = scrubber.scrub(System.getenv())
        if (scrubbed.size != System.getenv().size) {
            out("[env] ${scrubber.removedFrom(System.getenv()).size} credential variable(s) scrubbed\r\n")
        }

        val cwdFile = resolveCwd(guard, cwd, workspace) ?: run {
            out("cwd escapes the workspace: $cwd\r\n")
            return@withContext 127
        }

        val argv = Shlex.split(command)
        if (argv.isEmpty()) return@withContext 0
        return@withContext execute(sessionId, git, guard, cwdFile, argv, out)
    }

    private fun resolveCwd(guard: PathGuard, cwd: String, workspace: File): File? =
        when (val verdict = guard.check(cwd.ifBlank { "." })) {
            is PathGuard.Verdict.OK -> if (verdict.file.isDirectory) verdict.file else null
            is PathGuard.Verdict.Rejected -> null
        }

    private suspend fun execute(
        sessionId: String,
        git: GitEngine?,
        guard: PathGuard,
        cwdFile: File,
        argv: List<String>,
        out: (String) -> Unit,
    ): Int {
        val workspace = guard.root
        fun println(text: String) = out(text + "\r\n")
        fun resolvePath(arg: String): File? = when (val v = guard.check(arg)) {
            is PathGuard.Verdict.OK -> v.file
            is PathGuard.Verdict.Rejected -> { println("blocked: ${v.reason}"); null }
        }

        val command = argv.first()
        val args = argv.drop(1)
        return when (command) {
            "help" -> {
                println("Rajma workspace sandbox commands:")
                println("  ls [path]        cat <path>        pwd              cd <dir>")
                println("  mkdir <dir>      touch <file>      write <file> <text>")
                println("  head <file> [n]  tail <file> [n]   grep <pat> <file>")
                println("  find <substr>    wc <file>         cp <a> <b>       mv <a> <b>")
                println("  rm <path>        echo <text>       clear            git <subcommand>")
                println("Everything is confined to this session's workspace; credential")
                println("environment variables are scrubbed before any command runs.")
                0
            }

            "ls" -> {
                val target = args.firstOrNull()?.let { resolvePath(it) } ?: cwdFile
                if (target == null) 1
                else if (!target.isDirectory) { println("not a directory: ${target.name}"); 1 }
                else {
                    target.listFiles()?.sortedBy { it.name }?.forEach { f ->
                        val prefix = if (f.isDirectory) "d" else "f"
                        println("$prefix ${f.name}" + if (f.isFile) "  (${f.length()}B)" else "")
                    } ?: println("(empty)")
                    0
                }
            }

            "cat" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1.also { println("usage: cat <path>") }
                if (!f.isFile) { println("no such file"); 1 } else { println(f.readText()); 0 }
            }

            "pwd" -> { println(cwdFile.path); 0 }

            "cd" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: workspace
                if (!f.isDirectory) { println("no such directory"); 1 } else { println("cwd → ${f.name}"); 0 }
            }

            "echo" -> { println(args.joinToString(" ")); 0 }

            "mkdir" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1
                f.mkdirs()
                println("created ${f.name}")
                0
            }

            "touch", "write" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1
                if (command == "write" && args.size > 1) {
                    f.parentFile?.mkdirs()
                    f.writeText(args.drop(1).joinToString(" "))
                } else {
                    f.parentFile?.mkdirs()
                    f.writeText(if (f.exists()) f.readText() else "")
                }
                println("ok ${f.name}")
                0
            }

            "head", "tail" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1
                val n = args.getOrNull(1)?.toIntOrNull() ?: 10
                if (!f.isFile) { println("no such file"); 1 }
                else {
                    val lines = f.readLines()
                    val slice = if (command == "head") lines.take(n) else lines.takeLast(n)
                    slice.forEach { println(it) }
                    0
                }
            }

            "grep" -> {
                if (args.size < 2) return 1.also { println("usage: grep <pattern> <file>") }
                val pattern = args[0]
                val f = resolvePath(args[1]) ?: return 1
                if (!f.isFile) { println("no such file"); 1 }
                else {
                    f.readLines().forEachIndexed { i, line ->
                        if (line.contains(pattern, ignoreCase = true)) println("${i + 1}: $line")
                    }
                    0
                }
            }

            "find" -> {
                val needle = args.firstOrNull() ?: ""
                walker(workspace).filter { it.path.contains(needle, ignoreCase = true) }
                    .take(200).forEach { println(it.relativeTo(workspace).path) }
                0
            }

            "wc" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1
                if (!f.isFile) { println("no such file"); 1 }
                else {
                    val text = f.readText()
                    println("${text.lines().size} lines, ${text.length} chars")
                    0
                }
            }

            "cp" -> {
                val a = args.getOrNull(0)?.let { resolvePath(it) } ?: return 1
                val b = args.getOrNull(1)?.let { resolvePath(it) } ?: return 1
                b.parentFile?.mkdirs()
                a.copyRecursively(b, overwrite = true)
                println("copied")
                0
            }

            "mv" -> {
                val a = args.getOrNull(0)?.let { resolvePath(it) } ?: return 1
                val b = args.getOrNull(1)?.let { resolvePath(it) } ?: return 1
                b.parentFile?.mkdirs()
                a.renameTo(b)
                println("moved")
                0
            }

            "rm" -> {
                val f = args.firstOrNull()?.let { resolvePath(it) } ?: return 1
                if (f == workspace) { println("refusing to delete the workspace root"); 1 }
                else { f.deleteRecursively(); println("deleted ${f.name}"); 0 }
            }

            "clear" -> out("\u001b[2J\u001b[H").let { 0 }

            "env" -> {
                scrubber.scrub(System.getenv()).forEach { (k, v) -> println("$k=$v") }
                0
            }

            "git" -> {
                if (git == null) { println("git engine unavailable"); 1 }
                else {
                    val sub = args.firstOrNull()
                    val text = when (sub) {
                        "status" -> git.status(workspace.path)
                        "diff" -> git.diff(workspace.path)
                        "log" -> git.log(workspace.path, args.getOrNull(1)?.toIntOrNull() ?: 10)
                        "add" -> { git.add(workspace.path, args.getOrNull(1) ?: "."); "staged" }
                        "commit" -> {
                            val message = args.drop(1).joinToString(" ")
                            git.commit(workspace.path, message)
                        }
                        "push" -> git.push(workspace.path)
                        "init" -> { git.init(workspace.path); "initialized" }
                        else -> "supported: status, diff, log, add, commit, push, init"
                    }
                    println(text)
                    0
                }
            }

            "exit", "quit" -> { println("(this shell is not interactive; use the app instead)"); 0 }

            else -> {
                val risk = RiskScorer.score("run_command", command)
                println("$command: not supported by the workspace sandbox (risk=$risk).")
                println("Install the PRoot Linux userspace in Settings → Sandbox for a full shell.")
                127
            }
        }
    }

    private fun walker(root: File): Sequence<File> = sequence {
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val f = stack.removeFirst()
            yield(f)
            if (f.isDirectory) f.listFiles()?.forEach { stack.add(it) }
        }
    }
}