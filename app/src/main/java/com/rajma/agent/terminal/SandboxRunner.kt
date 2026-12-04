package com.rajma.agent.terminal

/** Minimal shell-style tokenizer: handles single/double quotes and backslash escapes. */
object Shlex {
    fun split(text: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char = '\u0000'
        var escaped = false
        var hasToken = false
        for (c in text) {
            when {
                escaped -> { current.append(c); escaped = false }
                c == '\\' && quote != '\'' -> escaped = true
                quote != '\u0000' -> {
                    if (c == quote) quote = '\u0000' else current.append(c)
                    hasToken = true
                }
                c == '"' || c == '\'' -> { quote = c; hasToken = true }
                c.isWhitespace() -> {
                    if (hasToken || current.isNotEmpty()) { out += current.toString(); current.clear(); hasToken = false }
                }
                else -> { current.append(c); hasToken = true }
            }
        }
        if (hasToken || current.isNotEmpty()) out += current.toString()
        return out
    }
}

/** Command execution surface used by the agent's `run_command` tool and the terminal. */
interface SandboxRunner {
    val displayName: String
    /** Run [command] with [cwd] as the working directory; stream output to [out]. */
    suspend fun run(sessionId: String, command: String, cwd: String, out: (String) -> Unit): Int
}