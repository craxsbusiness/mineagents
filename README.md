# Rajma — Agentic Coding on Android

A production-grade, native Android app that runs an agentic AI coding assistant completely on-device (or routed through cloud providers). Built from the ground up for performance, security, and a premium, non-clustered UX.

---

## What it does

- **On-device inference** — LiteRT-LM (Qwen2.5-Coder-1.5B, 1.1 GB int4) runs fully offline on arm64 devices. GPU-first with CPU fallback; weights are mmap'd, not loaded into RAM.
- **Multi-provider cloud routing** — OpenRouter (primary), Anthropic, DeepSeek, Kimi. Automatic failover on rate limits/downtime via OpenRouter's `models[]` array. Free-tier keys are last-resort and always announced.
- **Sandboxed execution** — Workspace-confined mini-shell by default; optional PRoot Ubuntu userspace for a real terminal. **Never** shells out unsandboxed.
- **Programmatic Git** — JGit (pure JVM) or optional libgit2. Structured `git status/diff/log/commit/push` without text parsing.
- **Layered security** — OS-level containment (workspace path guard), tool-enforced deny-lists, credential env scrubbing, explicit user approval for high-risk actions (`git push`, `rm`, `curl`, …), structured audit log.
- **Context engineering** — Rolling summaries, scratchpad (outside the LLM window), durable cross-session memory, keyword+recency selection, token-aware truncation.
- **Premium Compose UI** — Space Grotesk / JetBrains Mono / Playfair Display; anchored streaming replies, typewriter pacing, horizontal-scroll code blocks, keyboard-aware composer.

---

## Build (GitHub Actions)

```yaml
# .github/workflows/android.yml already included
# push to main → unit tests + assembleDebug + assembleRelease (unsigned)
# artifacts: app/build/outputs/apk/debug/*.apk, app/build/outputs/apk/release/*.apk
```

```bash
# local smoke build (requires JDK 17 + Android SDK 35 + NDK 27)
./gradlew assembleDebug
```

---

## Project structure

```
app/
 ├─ src/main/java/com/rajma/agent/
 │   ├─ core/             # data models (Session, ChatMessage, Usage, ApprovalRequest…)
 │   ├─ security/         # CommandPolicy, PathGuard, RiskScorer, EnvScrubber, AuditLog
 │   ├─ data/             # AppPaths, SessionStore, SettingsStore, AttachmentStore
 │   ├─ agent/            # ToolLayer, Scratchpad, MemoryStore, ApprovalGate, ContextManager, AgentEngine
 │   ├─ cloud/            # LlmApi, SseParser, HttpTransport, OpenAiCompatibleClient, AnthropicClient
 │   │                    # ProviderRegistry, FailoverRouter, KeyManager, TokenMeter
 │   ├─ offline/          # LiteRtLmEngine, OfflineRouter, ModelStore, ModelDownloadWorker
 │   ├─ git/              # GitEngine, JGitEngine, GitNative (optional libgit2 bridge)
 │   ├─ terminal/         # VtParser, ScreenBuffer, SandboxRunner, WorkspaceMiniShell
 │   │                    # ProotSandboxRunner, PtyBridge, TerminalSession, TerminalViewModel
 │   ├─ di/               # AppGraph, Factories (manual dependency graph, no reflection)
 │   ├─ service/          # AiWorkScope, AgentForegroundService
 │   └─ ui/
 │       ├─ chat/         # ChatScreen, MessageList, Composer, Markdown, CodeBlock
 │       ├─ settings/     # SettingsScreen, SettingsViewModel
 │       ├─ sessions/     # SessionsSheet
 │       ├─ terminal/     # TerminalScreen
 │       └─ theme/        # Color, Type, Theme
 └─ src/main/cpp/
     ├─ pty_jni.cpp       # PTY bridge (always built)
     └─ git_jni.cpp       # libgit2 bridge (with -DBUILD_LIBGIT2=ON)
```

---

## Running

1. Install the APK on an Android 9+ device (arm64-v8a or x86_64 only).
2. Open the app → **Settings → Providers** → add at least one paid API key.
3. **Optional:** *Settings → Offline* → **Download** the 1.1 GB model (requires ~2 GB free space; WorkManager handles resume/verify).
4. Create a session → start chatting. Use the terminal drawer for the integrated shell.

---

## Security posture

| Layer                    | Mechanism                                                              |
|--------------------------|------------------------------------------------------------------------|
| **OS sandbox**           | `PathGuard` — every path resolved against the session workspace; `.env`, `.ssh`, `*.pem` hard-denied. |
| **Tool policy**          | `.opencode.json` per session (allow/deny/ask globs). Built-in defaults deny `sudo`, `rm -rf /`, credential reads. |
| **Env scrubbing**        | All subprocesses launched without `*_TOKEN`, `*_SECRET`, `*_KEY`, AWS/GCP/Azure creds. |
| **Human approval**       | High-risk actions (`git push`, `rm`, outbound network) require an explicit tap; decision binds to exact arguments. |
| **Audit log**            | JSONL per session: every tool call, policy decision, model turn with risk score and outcome. |

---

## Credits

- LiteRT-LM (Google AI Edge) — on-device LLM runtime
- Qwen2.5-Coder — Apache 2.0 code model
- JGit / libgit2 — Git without shell-outs
- PRoot — userspace chroot for the optional Linux sandbox
- Kotlin, Jetpack Compose, OkHttp, WorkManager, DataStore, Security-Crypto

---

## License

Apache-2.0