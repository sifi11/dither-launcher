# Notices

Dither Launcher is MIT-licensed (see LICENSE). It includes or downloads the following.

## Included in the app

- **Dither design system** (github.com/sifi11/dither-design), MIT. Includes **Geist** and **Geist Mono** by Vercel, SIL Open Font License 1.1.
- **Termux terminal-emulator and terminal-view** (github.com/termux/termux-app, tag v0.118.3), Apache License 2.0, derived from jackpal's Android-Terminal-Emulator (Apache 2.0). Vendored with changes in `terminal/`; see `terminal/README.md` and `terminal/LICENSE`.
- **PRoot** 5.1.107 as built by Termux (`libproot.so`, `libproot_loader.so`), GNU General Public License v2. Source: github.com/termux/proot and the termux-packages build recipe (github.com/termux/termux-packages/tree/master/packages/proot). The binaries are unmodified apart from renaming and pointing their library link at the renamed libtalloc; `tools/fetch-proot.sh` reproduces them from Termux's packages, checked by SHA-256.
- **talloc** 2.5.0 as built by Termux (`libtalloc.so`), GNU Lesser General Public License v3. Source: www.samba.org/ftp/talloc and termux-packages.
- **libandroid-shmem** 0.7 as built by Termux, BSD 3-Clause. Source: github.com/termux/libandroid-shmem.
- **AndroidX, Jetpack Compose, Kotlin and kotlinx.coroutines**, Apache License 2.0.

The GPL and LGPL components are separate programs the app runs; their complete corresponding source is at the links above, and on request from the author of this app.

## Downloaded on the phone at setup

- **Ubuntu 24.04 LTS base image** from cdimage.ubuntu.com, checked against Canonical's SHA-256 sums, and Ubuntu packages from Ubuntu's archive. Ubuntu is a trademark of Canonical Ltd; this app is not affiliated with or endorsed by Canonical.
- **Node.js 24** from nodejs.org, checked against its SHA256SUMS.
- **Coding agents** (Claude Code, Pi, Codex, Antigravity CLI, OpenCode, GitHub Copilot CLI, Cursor CLI, Muse Code, Grok CLI) are installed only when the user asks, from each vendor's own installer or npm package, under that vendor's own terms. Their names belong to their owners; the launcher uses its own marks, not their logos.
