---
paths:
  - "desktop/**"
---

# `:desktop` — the Windows/Linux/macOS app

- **A plain `kotlin("jvm")` module, not multiplatform**, and it does not apply `kmp-library`. It
  declares `kotlin("test")` and the JVM toolchain itself (importing `Versions` from `build-logic`).
- **`compose.desktop.currentOs` is the one plugin-accessor dependency** — skiko's jar is classified
  by OS and arch. So everything built here, including `packageUberJarForCurrentOS`, runs on the
  **build host's OS only**; jpackage cannot cross-build.
- **`nativeDistributions { modules(...) }` is load-bearing and fails invisibly.** jpackage jlinks a
  trimmed JDK; the default set lacks `java.sql`/`jdk.unsupported` (sqlite-jdbc under the Apollo
  cache) and `java.naming`/`jdk.crypto.ec` (OkHttp TLS). `run` uses the full JDK, so a missing
  module shows up only in an *installed* build, as a crash on the first query. **Test packaging
  changes with `packageDistributionForCurrentOS`, never `run`.**
- **AOT startup is on the `release` build type only** — `packageReleaseDistributionForCurrentOS`.
  CMP 1.13's `aot { mode = AotMode.AotPrebuild }` exists only on a build type, so the plain
  `packageDistributionForCurrentOS` does not get it. The release package's first window appears in
  about 0.55 s against 1.25 s (measured 2026-12-03). Three things fail without warning:
  - **The training run waits for the app to exit.** The plugin launches the packaged app with
    `-Dcompose.aot.training-run=true` and records until it quits. `Main.kt` exits after
    `AOT_TRAINING_RUN_LENGTH` when it sees that property; remove that and the package task hangs.
  - **AotPrebuild needs JDK 25 at packaging time** (the daemon's Corretto 25 is what packages).
  - **ProGuard is off for release.** Release turns it on by default, and this project has no keep
    rules for Metro, Apollo or kotlinx-serialization.
- **The window is `androidx.compose.ui.window.v2`** (`@OptIn(ExperimentalComposeUiApi::class)`),
  which is what makes `minSize` (480×600) a `Window` parameter. If the API moves before
  stabilisation, only `Main.kt`'s imports change.
- **Keyboard back is `isBackShortcut()` in `BackShortcut.kt`**, pure and tested. The backstack is
  hoisted so `onKeyEvent` can reach it, which is why `Main.kt` passes
  `circuitSaver = graph.circuitSaver`. `onRootPop` stays a no-op — Esc on the root must not quit.
- **`Window(icon = …)` is a title-bar icon, not a dock icon.** macOS takes the dock icon from the
  bundle or `java.awt.Taskbar`; `applyTaskbarIcon()` in `AppIcon.kt` sets it before the first
  window (no-op elsewhere). No task can see a dock icon: check with `:desktop:run`, and check the
  bundle icon separately with `packageDistributionForCurrentOS` — either can regress alone.
- `desktop/icons/` is the app icon source for **every** platform — see `app-icons.md`.
  `build.gradle.kts` adds it as a resource root and excludes `*.icns`/`*.ico` from the jar.
- **The hot-reload plugin is applied by id with no version and has no catalog alias** — CMP already
  puts it on the classpath, and naming a version fails the build. Nothing it adds ships.
- The bundled flag font (`src/main/resources/font/`) — see the `compose-fonts` skill before
  touching it: it must be the CBDT build and must never be handed to macOS.

The SwiftUI app is also a process named `Countries`; when driving the window by process name, target
a pid or use the hot-reload MCP tools. Running under hot reload: the `desktop-app` skill.

## Commands

```
# Desktop app
./gradlew :desktop:run
./gradlew :desktop:packageUberJarForCurrentOS      # → desktop/build/compose/jars
./gradlew :desktop:packageDistributionForCurrentOS # → desktop/build/compose/binaries
./gradlew :desktop:packageReleaseDistributionForCurrentOS # the same, with the AOT cache

# Desktop app under Compose Hot Reload. Edits anywhere in `:ui` land in the running window in
# about a second, which is the fastest way to see a UI change on any platform here. The MCP server
# is what lets an agent look at that window — screenshots, the semantics tree, clicks and typing.
# It is wired up in `.mcp.json`, so an agent starts and stops it itself.
./gradlew :desktop:hotRun --autoReload
./gradlew :desktop:hotMcpServer
```

## Verify

`./gradlew :desktop:test`; for packaging, `./gradlew :desktop:packageDistributionForCurrentOS`.
