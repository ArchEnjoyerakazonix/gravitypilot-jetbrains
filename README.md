# GravityPilot for Antigravity

A native, universal JetBrains IDE companion for the **Antigravity CLI (`agy`)** — works across **PyCharm, IntelliJ IDEA, WebStorm, GoLand, CLion, Rider, RustRover, and DataGrip (2024.3+)** on **Windows, macOS, and Linux**, without requiring a JetBrains AI subscription.

> *Independent open-source community plugin; not affiliated with, sponsored, or endorsed by Google LLC.*

## Features

- **Native Bidirectional `stream-json` Agent Chat:** Persistent warm `agy` process decoupled behind a pluggable `AgentBackend` interface, with live tool badges, streaming responses, Mode (`Default`, `Accept Edits`, `Plan`) and Effort controls.
- **One-Click Onboarding:** Automatically detects `agy` across Windows (`%LOCALAPPDATA%\agy\bin`, `PATHEXT`, `where.exe`), macOS (Homebrew, `~/.local/bin`, login shell), and Linux (`~/.local/bin`, Snap, login shell). Shows an inline banner with **Install Guide & Terminal**, **Sign In (`agy login`)**, **Configure Path…**, and **Re-check** actions when setup is needed.
- **Cross-Platform Process Handling:** Case-insensitive `Path`/`PATH` merging on Windows, `.cmd`/`.bat` launcher wrapping via `cmd.exe /d /c`, UTF-8 stdio everywhere, stdin streaming for one-shot prompts (no Windows 8,191-character CLI limit), and full process-tree cleanup (`descendants()`).
- **Embedded Web Hub (`--hub`):** Optional JCEF tab launching Antigravity's visual Web UI inside the IDE via IntelliJ's bundled `PtyProcessBuilder` (works cross-platform with external browser fallback).
- **Automatic Local History Checkpoints:** Captures a JetBrains Local History label and file snapshots before every agent turn, exposing a Changed Files bar with native **Side-by-Side Diff**, per-file **Revert**, and one-click **Undo Whole Task**.
- **Smart Context Chips:** Toggleable context for active selection/file, IDE diagnostics (`PsiErrorElement` + `MarkupModel` tooltips, zero internal APIs), Git diff, and compact **Jupyter (`.ipynb`)** cell + ANSI-cleaned traceback extraction (omits base64 image payloads).
- **`Alt+Enter` Intentions & Editor Actions:** Fix/explain errors, refactor/optimize, or generate unit tests directly from any editor (`Ctrl+Shift+G` / `Cmd+Shift+G` on macOS).
- **Console Crash Fixer:** Lightning button on every Run/Debug/Test console toolbar to diagnose failures in one click.
- **AI Git Commit Messages:** Optional Commit panel toolbar button powered by `stream-json` over stdin.

## Build & Verify

```bash
GRADLE_USER_HOME="$HOME/.gradle" gradle clean test buildPlugin --no-daemon
```

Output archive: `build/distributions/gravitypilot-0.1.0.zip` (Java 21 bytecode, `since-build="243"`, no upper version cap).

Install in your JetBrains IDE via **Settings → Plugins → ⚙️ → Install Plugin from Disk...**.

## Publishing to JetBrains Marketplace

1. Create a plugin entry on `plugins.jetbrains.com` using ID `dev.gravitypilot.antigravity`.
2. Add your JetBrains Marketplace permanent token as the GitHub repository secret `PUBLISH_TOKEN`.
3. Push a tag matching `v*` (e.g., `v0.1.0`) to trigger `.github/workflows/release.yml`.

## Privacy & Data Handling

GravityPilot runs no cloud backend and collects no telemetry. All prompts and optional IDE context (selection, diagnostics, Git diff, or compact notebook extracts) are sent exclusively to your locally installed `agy` CLI process on your machine.

## Source & Releases

- Repository: https://github.com/ArchEnjoyerakazonix/gravitypilot-jetbrains
- Latest Release (`v0.1.0`): https://github.com/ArchEnjoyerakazonix/gravitypilot-jetbrains/releases/tag/v0.1.0
- Verified `Compatible` by IntelliJ Plugin Verifier 1.384 (`IC-243.26574.91`, 0 problems).

## License

MIT — see [LICENSE](LICENSE).
