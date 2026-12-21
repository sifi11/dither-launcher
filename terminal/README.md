# :terminal

Android library module vendoring the terminal emulator and view from Termux.

- Origin: https://github.com/termux/termux-app, tag **v0.118.3** (commit 5b657c6), directories `terminal-emulator` and `terminal-view` only.
- License: Apache-2.0 (`LICENSE` in this directory). The rest of termux-app (app, termux-shared) is GPLv3 and was NOT copied. Both libraries derive from jackpal's Android-Terminal-Emulator (Apache-2.0).
- v0.119.0-beta.3 was compared and not taken: it only adds a `setTerminalShellPid` client callback, an auto-scroll toggle, modified PageUp/PageDown, a `KEY_EVENT_SOURCE` argument and a popup-window compat class. None of this matters for modern TUIs, and it would change the client interfaces.

Packages are unchanged: `com.termux.terminal`, `com.termux.view`. JNI library is `libtermux` (loaded in `JNI.java` as upstream).

## Changes from upstream

Build / packaging
- The two upstream modules are merged into one Android library module (namespace `com.termux.terminal`). `R` references in `com.termux.view` sources now import `com.termux.terminal.R`.
- `Android.mk` / ndk-build replaced by `src/main/cpp/CMakeLists.txt` (CMake 3.22.1), same `termux.c` (unchanged), ABIs `arm64-v8a` and `x86_64`, linked with `-z max-page-size=16384` (16 KB pages; LOAD align 0x4000 verified).
- Gradle `.kts`, no maven-publish, Java 17, only dependency `androidx.annotation:annotation` (+ junit for tests). Manifest is empty, consumer ProGuard keeps `JNI`.

Emulator (`TerminalEmulator`, `TerminalSession`, `TerminalColors`)
- DECSET 2026 synchronized output: tracked, answered by DECRQM, and `TerminalSession` defers `onTextChanged` while active, with a 150 ms safety timeout (`SYNCHRONIZED_OUTPUT_TIMEOUT_MILLIS`) that forcibly ends the block.
- DECRQM: ANSI modes (`CSI Ps $ p`, IRM/LNM), more private modes answered (ignored ones as "permanently reset"), unknown ones 0.
- Focus events (DECSET 1004): `TerminalEmulator.sendFocusEvent(boolean)`; `TerminalView` sends them on view/window focus changes.
- OSC 52: now uses `java.util.Base64` (works in unit tests, lenient), limit for OSC strings raised from 8 KB to 128 KB, clipboard read requests (`?`) are ignored and never answered.
- OSC 8 hyperlinks: explicitly parsed and ignored. OSC 4 `?` palette queries are answered (OSC 10/11/12 queries already were; multi query replies now carry the right code).
- SGR: `38/48/58:2::R:G:B` (empty colour space id) is handled; `4:3` style, `58:` underline colour (already parsed upstream) are covered by tests. Kitty keyboard protocol sequences (`CSI ? u`, `> u`, `< u`, `= u`) are ignored silently (tested).
- `TerminalColors.setDefaultColors(fg, bg, cursor, ansi16)` and `TerminalSession.refreshColors()`: runtime theme change.

View (`TerminalView`)
- Usable from Compose / code: new `TerminalView(Context)` constructor, default 14sp monospace renderer, no-op `TerminalViewClient` until set (no NPE without session or client), focusable by default, background colour from the scheme when no session is attached.
- `setColors(fg, bg, cursor, ansi16)` helper; `onFocusChanged` / `onWindowFocusChanged` focus reporting.
- Scrolling up or down and pinching keep the touch from the parent (`requestDisallowInterceptTouchEvent`); a sideways swipe is left to it, for the launcher's tabs.

Tests: upstream `terminal-emulator` unit tests (all of them, unmodified except `OperatingSystemControlTest.disabledTestSetClipboard` enabled as `testSetClipboard`) plus `ModernTuiTest`.
