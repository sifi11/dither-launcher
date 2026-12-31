<h1 align="center">Dither Launcher</h1>

<p align="center">
  An agent-first Android home screen with a real Ubuntu inside it.<br>
  Ask an agent for anything, install agents in one tap, run Linux terminal and desktop apps.<br>
  Built on the <a href="https://github.com/sifi11/dither-design">Dither design system</a>.
</p>

<table>
<tr>
<td><img src="docs/images/agents.png" alt="Agents page with a card made by an agent"></td>
<td><img src="docs/images/download.png" alt="Agents on the Download page"></td>
<td><img src="docs/images/task.png" alt="A task an agent is working on"></td>
</tr>
<tr>
<td><img src="docs/images/terminal.png" alt="Ubuntu terminal"></td>
<td><img src="docs/images/display.png" alt="A Linux GUI app on the Linux display"></td>
<td><img src="docs/images/home.png" alt="Android and Linux apps in one drawer"></td>
</tr>
</table>

## What it is

Dither Launcher replaces your phone's home screen. It opens on Home, with your apps, and a swipe right is Agents, a prompt: type what you want, and an agent does it inside a full **Ubuntu 24.04** that lives in the app, then reports back as a task you can follow, reply to, or open in a terminal. Agents can reach back out to the phone through the `dither` command: post notifications, open apps and links, put live cards on the Agents page, and change the launcher's look.

No root, no Termux, no second app. Ubuntu runs under [PRoot](https://proot-me.github.io/) from inside the launcher.

| | |
|---|---|
| **Agents** | Claude Code, Pi, Codex, Antigravity, OpenCode, GitHub Copilot CLI, Cursor CLI, Muse Code and Grok CLI, each one tap to install, update, sign in or remove. Pick a default, or tap the agent mark in the prompt bar to choose another. |
| **AI apps** | T3 Code and Hermes, from *Download → AI*. Both have an Android app that suits a phone better, so the launcher recommends that first, and can install them in Ubuntu too. T3 Code opens in the phone's browser, and one tap links its Android app to the copy in Ubuntu; Hermes opens in a terminal. They don't take tasks from the prompt. See [docs/ai-apps.md](docs/ai-apps.md). |
| **Skills** | Teach every agent how to do something: write a skill in *Download → Skills*, add one from GitHub or a file, or search [skills.sh](https://skills.sh). You see its instructions in full before it's installed, and again before an update. Type `/` and its name to use it, or leave it to the agent. They live in `~/.agents/skills`. See [docs/skills.md](docs/skills.md). |
| **Tasks** | Every prompt becomes a task with its own folder in `~/tasks/`. One you haven't sent yet stays in its field while you do something else. Answers stream in, follow-up replies continue the same session, and a notification tells you when work finishes while you are elsewhere. Swipe a finished task to the right to delete it (either way in the full list), with a few seconds to undo. |
| **Terminal** | Tabs running `bash` as user `dither` (passwordless `sudo`), with two rows of extra keys (Esc, Tab, Ctrl, Alt, arrows that repeat while held, Home/End, PgUp/PgDn), Dither colour themes, and one-tap terminals for every installed agent. TUI apps (htop, vim, btop, mc…) open in their own tab. Terminals and Linux apps aren't paused when the screen goes off, unless Android's Battery Saver is on or you turn on *Settings → Linux → Pause while the screen is off*. Agent tasks, and agents running in a terminal, keep working while the rest is paused. |
| **Linux apps** | GUI apps (Firefox, VS Code, GIMP, LibreOffice, Mousepad…) open like Android apps: each window gets its own task with the app's name and icon and its own card in Recents. Back leaves it open, swiping it away closes it, and it fills whatever space it's given. Tap to click, drag to scroll, hold to right-click, hold and drag to select or move things; or turn on *Settings → Linux → Trackpad mode*. The keyboard icon floats over the app, and can be dragged out of the way; it brings up the keyboard together with the extra keys (Esc, Tab, Ctrl, Alt, arrows…), where Ctrl and Alt stay on until the next key. The app makes room for the on-screen keyboard in one step, without stuttering. Prefer one shared desktop? *Settings → Linux → Linux apps in their own windows* turns that off. |
| **Clipboard** | Text copied on Android can be pasted in Linux, and the other way round: in GUI apps, terminals, and through `xclip`, `xsel`, `wl-copy` and `wl-paste`, even while the Linux display is off. Android lets the launcher read the clipboard only while it, or a Linux app, is in front, so a copy made elsewhere arrives when you come back. Text that's only selected isn't synced, nor are pictures, nor passwords that their app marks as sensitive. *Settings → Linux → Sync clipboard* turns it off. |
| **Battery Saver** | Follows Android's own Battery Saver; there's nothing to set in the launcher. While it's on, indicators hold still, apart from the marker on a working agent, which moves in slow steps; the launcher asks for a 60 Hz screen, streamed answers and terminals redraw less often, and Linux apps are asked not to animate. A Linux display started meanwhile runs at 30 fps. Linux pauses 15 seconds after the screen goes off and stays paused on the lock screen. Linux apps, downloads in them included, also pause a minute after you leave the launcher, unless an agent is working; terminals keep running. Battery Saver or not, a Linux display left empty for two minutes turns itself off. |
| **Updates** | The launcher checks GitHub Releases, then downloads, verifies and installs a new version with one tap in *Settings → Updates and about*. It does the same for [Dither Island](https://github.com/sifi11/dither-island) and for Dither Keyboard, which has no internet access of its own. When you pick a language in the keyboard's settings, the launcher downloads that too. *Settings → Linux → Update Linux packages* runs `sudo apt full-upgrade` as you in a terminal. |
| **Usage** | The Agents page shows your agent's 5-hour and weekly limits with when they reset, or what you've spent on an API key. The Download page shows the same for every agent you've installed and signed in to. Agents that count differently show what they have: GitHub Copilot by the month, Antigravity by model group, OpenCode and Pi in dollars. |
| **Apps your way** | The Home page starts empty and fills the screen without scrolling. Add apps with +, by holding an empty spot, or from an app's menu in the drawer. Hold an app to drag it to any cell, drop it on another to make a group, or take it to the side of the screen for another page. Pick 3 to 6 columns and 4 to 7 rows. Android widgets go on the same grid: add one from the same sheet, then hold it to move, resize or remove it. The phone's wallpaper can show behind the page, with as much of the theme's colour over it as you like. |
| **Swipe between tabs** | The launcher opens on Home, and the phone's Home button and Back return there. Swipe right for Agents, with the prompt and cards, or left for Download and the terminal, or tap the bar at the bottom, which is on all four and makes way for the keyboard. Scrolling, pinching and selecting text in the terminal still work as they did. |
| **One drawer** | Swipe up from Home or Agents for every Android and Linux app from A to Z, also searchable from the prompt. *Download → Linux apps* installs curated apps, anything from apt, or snaps from the Snap Store, and opens what it installed. |
| **Dither** | Fifteen palettes, quiet and bright, × five modes (light, soft, white, dark, black) and the 8×8 Bayer pixel layer, from the Compose build of the design system. |
| **Dither Keyboard** | [Dither Keyboard](https://github.com/sifi11/dither-keyboard) wears the launcher's look and can change it. Select text in any app and tap *Ask Dither* on the keyboard to start a task here, then insert the answer without leaving the app. Only the keyboard you've chosen in Android's settings can do that. |
| **Dither Island** | [Dither Island](https://github.com/sifi11/dither-island) wears the launcher's look and can change it, too. Its quick launch card can open the Linux apps in the drawer. Only Dither Island can see and open them this way. |

## Install

Download the APK from [Releases](../../releases), install it, and press Home → **Dither Launcher** → *Always*.

On first start the launcher downloads Ubuntu Base (about 30 MB, checked against its SHA-256), unpacks it, and installs the essentials plus Node.js 24 and the display packages. That is about 700 MB to download and 3 GB on disk, and a few minutes on Wi-Fi. You pick the agents to install on the same screen, and can use the launcher while it works.

Requires Android 10 or newer, arm64 or x86_64.

### Agents

| Agent | By | Install | Sign in |
|---|---|---|---|
| Claude Code | Anthropic | native installer | `claude` (browser) or `ANTHROPIC_API_KEY` |
| Pi | Earendil | npm `@earendil-works/pi-coding-agent` | `/login` in pi, or a provider API key |
| Codex | OpenAI | npm `@openai/codex` | `codex login --device-auth` or `OPENAI_API_KEY` |
| Antigravity CLI | Google | native installer (`agy`) | Google account in the browser |
| OpenCode | Anomaly | npm `@opencode/cli` (free models built in) | `opencode auth login` or a provider API key |
| GitHub Copilot CLI | GitHub | npm `@github/copilot` | `/login` (device code) or `GH_TOKEN` |
| Cursor CLI | Cursor | native installer (`cursor-agent`) | `cursor-agent login` or `CURSOR_API_KEY` |
| Muse Code | Meta | native installer (`muse`) | Meta account in the browser |
| Grok CLI | xAI | native installer | `grok login` or `XAI_API_KEY` |

Open **Download**, tap **Install**, then **Sign in**, or type `/login` (or `/login codex`) in the prompt: the agent's login runs in a terminal and any browser step opens on the phone. A task that fails because its agent isn't signed in offers a **Sign in** button. API keys can instead go in *Settings → Agents → Keys and environment*, which every agent and shell sees. The catalogue, with the exact commands, lives in [`agents.json`](app/src/main/assets/agents/agents.json) and is documented in [docs/agents.md](docs/agents.md).

A task shows the agent's words, thoughts and tool use as they happen: token by token for Claude Code, step by step for Codex and OpenCode, and as plain text for the others. Tap a thought or a tool to open it.

Type `/` in a task or the Agents page's prompt for the agent's slash commands, including your skills and Claude Code's project commands. `/btw` asks Claude Code or OpenCode something on the side, even while it works, without adding to the conversation. `/model` sets the model for the rest of the task. Commands that need the agent's own screen, marked with a terminal, open the conversation there.

With *Act without asking* on (the default), tasks run each agent in its own no-prompts mode: the agent can edit files and run commands in Ubuntu without asking. Ubuntu cannot see the phone's own files. Turn it off to have agents answer without acting.

## The `dither` command

Inside Ubuntu, `dither` talks to the launcher over a Unix socket. Agents are told about it in `~/.agents/AGENTS.md` (linked to where each agent looks, such as `~/.claude/CLAUDE.md`).

```
dither status                         battery, network, storage, tasks
dither notify "Done" "Built the site"  an Android notification
dither card weather --title "12°" --body "Rain at 4" --button Radar --url https://…
dither card news --title News --link "https://… A headline" --refresh ./news.sh
dither open firefox                   any Android or Linux app
dither url http://localhost:8000      a link on the phone (also xdg-open, $BROWSER)
dither gui gimp photo.png             a Linux GUI app, in its own window
dither term htop                      a terminal tab
dither copy < notes.txt               the phone's clipboard
dither paste                          the text last copied, on Android or in Linux
dither share report.pdf               Android's share sheet
dither theme --palette moss --mode dark
dither ask codex "review this diff" --wait
dither agents install grok
```

*Settings → Agents → Let agents control the launcher* turns the controlling commands off.

## How it works

```
app/        the launcher (Kotlin, Jetpack Compose, Dither)
  linux/      Ubuntu rootfs: download, verify, unpack, provision; proot launch
  agents/     the agent catalogue, installs, and headless task runs
  bridge/     the `dither` socket server (HTTP over a Unix socket)
  clipboard/  keeps the text copied on Android and in Ubuntu the same
  display/    Xvnc session, framebuffer view with touch and IME input, and a task per Linux window
  update/     in-app updates from GitHub Releases
  terminal/   terminal tabs on the Termux emulator
  assets/guest/ scripts and config copied into Ubuntu
terminal/   terminal emulator and view, from Termux (Apache-2.0)
rfb/        a small RFB (VNC) client in plain Kotlin
tools/      fetch-proot.sh: the pinned Termux proot binaries in jniLibs
```

- **PRoot** is shipped as `libproot.so` in the native library directory, the one place Android 10+ lets an app execute its own files. Guest programs are loaded by proot itself, so they need no exec permission.
- **The display** is TigerVNC's `Xvnc` with openbox, listening only on a Unix socket in the app's private storage, so nothing on the network can reach it. The launcher's RFB client draws it into a view and sends touch, mouse, scroll and keys. Xvnc paints the pointer into the picture whenever it isn't where the client last put it, so the client follows every move of the pointer it didn't make (also through the VMware cursor-position encoding), and the pointer shows only in trackpad mode, where the launcher draws it.
- **The clipboard** goes over the same connection. While no display runs to hold it, `xclip` and its like in `/usr/local/bin` ask the launcher instead, through `dither copy` and `dither paste`; otherwise they run the real `xclip`. The launcher remembers the last text for programs that ask while another Android app is in front, in memory only.
- **Browsers** can't use their sandboxes under proot, which has no user namespaces. The launcher keeps `/etc/chromium.d/dither` (`--no-sandbox`, plus a policy that hides Chromium's warning about it) and sets Firefox's `MOZ_DISABLE_*_SANDBOX` and `MOZ_SHM_NO_SEALS` for every guest process, so both open from the drawer, `dither gui` or a shell with no extra flags.
- **Linux app windows**: `windows.sh` watches the display's window list (`_NET_CLIENT_LIST`) and reports each window's class, type and parent. Every new top-level window becomes a `LinuxWindowActivity` started as its own document task, and dialogs stay in their parent's task. The task that comes forward raises its window and resizes the display to fit itself. Apps still run as the `dither` user, as everything else does: nothing runs as root unless you ask with `sudo`.
- **Updates** come from this repository's latest release. The APK is checked to be newer and signed with the same key as the installed app before Android's package installer gets it. Debug builds can't update from releases.
- **Tasks** call each agent's non-interactive mode (`claude -p`, `codex exec`, `opencode run`, …) through a small runner, and resume the agent's own session for follow-ups.
- A **foreground service** holds Ubuntu while something runs in it, because Android freezes cached apps.

## Build

```sh
./tools/fetch-proot.sh     # once: proot for arm64 and x86_64 into app/src/main/jniLibs
./gradlew :app:assembleDebug
```

JDK 17 and the Android SDK (platform 36). The Dither library comes from JitPack.

Release builds are signed when `DITHER_KEYSTORE` (a PKCS#12 file) and `DITHER_KEYSTORE_PASSWORD` are set, and otherwise with the debug key. Pushing a `v*` tag builds and publishes a release.

## Limits

- No systemd, Docker, Flatpak, FUSE or kernel modules: proot is not a VM.
- Snaps work without snapd: Ubuntu's `snap` is the launcher's own, which unpacks each snap (and its base and content snaps) under `/snap` and runs it unconfined. Services don't start on their own, and interfaces aren't enforced. Snaps run on Ubuntu 24.04's own libraries, so ones built on a newer base (like Chromium's, on core26) can't run, and `snap install` says so. Chromium comes from the store as a deb instead.
- Programs run more slowly than natively, most of all ones that start many processes (`apt`, `npm install`).
- `xterm` cannot get a terminal under proot; use the launcher's terminal (TUI apps open there) instead.
- No GPU acceleration on the Linux display.
- File ownership isn't enforced: proot shows every file as owned by whoever is running, so `dither` can write system files without `sudo`. Programs that check for root, like `dpkg`, still need `sudo`.

## Licence

MIT, see [LICENSE](LICENSE). Bundled and downloaded components keep their own licences, listed in [NOTICE.md](NOTICE.md) and in *Settings → Updates and about*.
