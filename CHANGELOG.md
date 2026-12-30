# Changelog

## 0.1.0 — 2026-12-26
- Initial public release of **GravityPilot for Antigravity** (`dev.gravitypilot.antigravity`) targeting JetBrains IDEs **2024.3+** (Java 21 bytecode, no `until-build` cap).
- Cross-platform support for **Windows, macOS, and Linux**: case-insensitive `PATH`/`Path` merging, `.cmd`/`.bat` launcher wrapping, `PATHEXT`/`where.exe`/login-shell auto-detection, UTF-8 stdio, and full process-tree cleanup.
- Pluggable `AgentBackend` interface with default `StreamJsonAgyBackend` streaming both interactive and one-shot prompts over stdin (avoiding Windows 8,191-character CLI limits).
- One-click inline onboarding banner with **Install Guide & Terminal**, **Sign In (`agy login`)**, **Configure Path…**, and **Re-check** actions via optional isolated Terminal integration.
- Optional embedded `agy --hub` Web UI tab via JCEF with external browser fallback.
- Automatic JetBrains Local History checkpoints, native Side-by-Side Diff Viewer, single-file revert, and whole-task rollback.
- Smart Jupyter (`.ipynb`) context extraction (active cell, cleaned tracebacks, omitted base64 media payloads), IDE diagnostics, and Git diff chips.
- `Alt+Enter` intentions (`Fix` / `Explain`), editor popup/tools actions (`Ctrl+Shift+G` / `Cmd+Shift+G` on macOS), Run/Debug/Test console crash fixer, and Git commit message generator.
- Pure-Kotlin RFC-8259 JSON parser/serializer (no bundled Gson/Jackson runtime conflicts) and zero `@ApiStatus.Internal` API usage.
