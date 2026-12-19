# Agent catalog: what was verified

Date: 2026-12-17. Catalog: `app/src/main/assets/agents/agents.json`.
Environment: `ubuntu:24.04` in Docker, non-root user `dither` (uid 1000), base packages plus Node 24 from nodejs.org in `/usr/local`, installs in `~/.local`. amd64 native; arm64 under qemu-user. This is plain Docker, not proot: nothing here exercises proot itself.

Install, update and uninstall scripts in the JSON were run exactly as written (`bash script.sh`). No credentials were entered and nothing was signed in.

| Agent | Version | amd64 | arm64 (qemu) |
|---|---|---|---|
| Claude Code | 2.1.352 | install, update, uninstall, `--version`, `--help`, headless (clean "Not logged in"), TUI (theme picker) | install (ELF aarch64 checked), `--version`, headless, TUI |
| Pi | 1.10.0 | same; TUI shows "No models available" | same |
| Codex | 0.178.0 | same; TUI shows sign-in menu | same |
| Antigravity (`agy`) | 1.6.0 | same; headless prints Google URL then times out after 60s (rc 124 under my 20s limit) | same |
| OpenCode (`@opencode/cli`) | 2.6.3 | same; headless actually answers using the free built-in model (no login) | same; TUI needs about 100s to draw under qemu |
| GitHub Copilot CLI | 1.0.128 | same; TUI asks to trust folder | same; TUI needs about 100s under qemu |
| Cursor CLI | 2026.12.15-99da7c2 | same; TUI says "Press any key to log in" | same |
| Muse Code | 1.5.0 | same; TUI asks to trust workspace | same |
| Grok CLI | 1.0.112 | same; TUI shows a device code | same |

arm64 binaries confirmed with `file -L`: agy, muse-bin, grok, claude, opencode are ELF aarch64; Cursor is a script plus aarch64 node runtime; codex ships `codex-linux-arm64`. No arm64 crash was seen under qemu.

Every headless command (`oneshot`, `oneshotAuto`, `oneshotResume`, `oneshotAutoResume`, with a prompt starting with `-`) was run on both arches. All ended with a clean auth error, or a "no previous session" message for resume variants, except OpenCode, which answered. Interactive, interactivePrompt and resume commands were started in tmux on amd64 (resume for Cursor, Muse, Grok exits at once with "no session found", as expected on a fresh home); interactive only on arm64.

## OS sandboxes

| Agent | Own sandbox under proot | What the catalog does |
|---|---|---|
| Codex | Yes, bwrap/landlock. `bwrap: No permissions to create a new namespace` reproduced in Docker. `codex doctor` showed "restricted fs" by default and "unrestricted fs, approval OnRequest" after the change. | `--sandbox danger-full-access --ask-for-approval on-request` in every command, plus `setup` writes the same into `~/.codex/config.toml` if absent. Unattended: `--dangerously-bypass-approvals-and-sandbox`. |
| Grok | Yes, bwrap. `--sandbox enabled` failed: "install bubblewrap". The `GROK_SANDBOX` env var only accepts a profile name; `disabled` is rejected there. | Flag `--sandbox disabled` in every command (not env). Permission mode is separate. |
| Muse | Yes. | `--disable-sandbox` (keeps approvals); unattended uses `--yolo`. Not exercised without credentials. |
| Cursor | Config default was already `sandbox.mode: disabled`. | `--sandbox disabled` added anyway. |
| Claude, Pi, OpenCode, Antigravity, Copilot | Opt-in only (not enabled by default). | Nothing needed. |

## Sign-in notes

All sign-in flows below use a URL or code that can be opened in the phone browser; none were exercised (no credentials used).

- Claude: `claude auth login`, paste the code back. `ANTHROPIC_API_KEY` also works.
- Pi: type `/login` in the TUI (`pi auth login <provider> --no-browser` exists but needs a provider name).
- Codex: `codex login --device-auth`.
- Antigravity: `agy login --no-browser` prints a Google URL, paste the code back.
- OpenCode: works without sign-in on the free model; `opencode providers login` for others.
- Copilot: `copilot login --device-code`. There is no keychain in proot, so it will ask to store the token in plain text.
- Cursor: `cursor-agent login` (prints URL; `NO_OPEN_BROWSER=1` is set), or `CURSOR_API_KEY`.
- Muse: `muse login` (approve a code in the browser), or `META_API_KEY`.
- Grok: `grok login --device-code`, or `XAI_API_KEY`.

## Known gaps and quirks

- `authFiles` for Antigravity, Cursor, Grok, Copilot and Pi are not observed (no login performed); Pi and Muse paths come from the agents' own messages or docs.
- `muse exec` has no resume option, so Muse `oneshotResume` is null.
- Cursor has no file-based global instruction file that was found, so `instructionsFile` is null.
- `opencode-ai` on npm is stuck at 1.19.6; the current line is `@opencode/cli` (2.6.3, also what the official script installs). The catalog uses `@opencode/cli`. Its postinstall hard-links `bin/opencode.exe`, which breaks under proot's link2symlink; the install script repairs it by copying the real binary. Docker cannot reproduce this; the repair was tested by faking a dangling symlink.
- The vendor installers for Grok and Antigravity edit shell startup files; the scripts set `SHELL=/bin/sh` (Grok) and strip the added lines (Antigravity). Grok and Cursor both create `~/.local/bin/agent`; the scripts remove it, use `cursor-agent` and `grok`.
- Pi downloads `fd` on first start; Claude's first start shows a theme picker; Muse and Copilot ask to trust each new folder.
- Download and installed sizes in the JSON were measured on arm64.

## Under proot, in the app

Checked on 2026-12-17 in the launcher itself (Android 14 x86_64 emulator), with installs started from the Agents tab and from `dither agents install`:

- All nine installed through the app's one-tap queue and report a version in the Agents tab.
- Each agent's unattended task command (`oneshotAuto`) ran through `/usr/local/lib/dither/run.sh`. Claude Code, Pi, Codex, Antigravity, Copilot, Cursor, Muse and Grok stopped cleanly at their own "not signed in" check. OpenCode answered on its free model.
- A full task from the home screen with OpenCode wrote and ran a Python script, then put a card on the home screen with `dither card`.
- Claude Code's **Sign in** opened claude.ai in the phone's browser through `xdg-open` → `dither url`.
- OpenCode's npm postinstall hard-links its binary. Under proot's `--link2symlink` that link dangled, so the install script now checks the binary runs and copies a real one over if not.

Not checked: signed-in use of the eight agents that need an account.

## Live output and slash commands

Checked on 2026-12-19 with Claude Code 2.1.353, OpenCode 2.6.4 and Codex 0.179.0, from a shell in the launcher's Ubuntu.

`stream` names the parser in `Stream.kt`, and `streamArgs` are added before the `--` of each headless command. If an agent rejects those flags, the task runs again without them.

| Agent | Output | Checked |
|---|---|---|
| Claude Code | Words and thinking summaries as they are written, tool calls and results | Real runs; recorded in `app/src/test/resources/streams` |
| OpenCode | Each thought, tool call and paragraph once complete | Real runs; recorded too |
| Codex | Each item as it starts and ends | Flags only. Not signed in, so the events follow its documentation |
| Others | Plain text as printed | Unchanged |

`commands` lists slash commands and how each runs (`run`):

- `agent`: passed to the headless agent. Claude Code answers these itself.
- `terminal` (the default): opens the conversation in a terminal. `resumePrompt` types the command in; OpenCode then waits for Enter. Agents without it get the command on the clipboard.
- `side`: runs the `side` command on a fork of the session. Claude Code refuses `/btw` headless, so this stands in for it: no tools, nothing saved. OpenCode's fork stays in its session list.
- `option`: adds the flags in `options` to later turns. A headless `/model` only lasts until that process exits.
- `new`, `signin`, `signout`, `hidden`: handled by the launcher.

`listCommands` asks Claude Code for its current commands, with skills and project commands, without calling a model. Follow-ups resume the session by id (`sessionFlag`, `sessionArgs`), so a fork or another task in the folder can't take its place.

The Codex list comes from its binary and documentation, Copilot's and Grok's from their documentation, OpenCode's from its own menu. Pi, Antigravity, Cursor and Muse list only `/login` and `/new`; anything else typed goes to the agent as before.

## Usage

Checked on 2026-12-19 with Claude Code 2.1.353, Codex 0.179.0, OpenCode 2.6.4 and Copilot 1.0.129, from a shell in the launcher's Ubuntu.

`usage.script` asks the agent what its account has used, without calling a model, and `usage.format` names the reader in `Usage.kt`. `billingUrl` is where to see the real bill for an API key.

| Agent | On a plan | On an API key | Checked |
|---|---|---|---|
| Claude Code | `/usage`: 5-hour (Claude calls it the session) and weekly limits | Added up by the launcher from each finished task's cost | Real runs on a plan. With an API key, only `/usage` using a fake key |
| Codex | `account/rateLimits/read` on `codex app-server` | Codex doesn't say, so only the link to the bill is shown | Not signed in: the answers follow its generated JSON schema |
| Antigravity | `agy usage --json`: 5-hour and weekly limits for each group of models | Its command refuses a Gemini API key | Not signed in: the fields follow another reader's test data |
| Muse | `muse usage --json`: 5-hour and weekly limits | Nothing shown | Not signed in: the fields follow its binary and another reader |
| Copilot | `account.getQuota` in the server mode its SDK uses: the month's allowance | Not applicable | Real run of 1.0.129 |
| Grok | `_x.ai/billing` on `grok agent stdio`, or `grok usage --json` from versions with a background service | Nothing shown | Not signed in: the method answers, and the fields follow another reader's test data |
| Cursor | `GetCurrentPeriodUsage` on Cursor's server, which its own `/usage` calls: the month's or week's allowance | `CURSOR_API_KEY` alone shows nothing | Not signed in: the server answers, and the fields follow the CLI's message definitions |
| Pi | Doesn't know a subscription's limits | Added up from the costs in its sessions: today and this month | Made-up sessions, following its documented format |
| OpenCode | No limits reported | `opencode stats`: today and this month | Real runs, on the free model |

- Claude Code's `total_cost_usd` covers the whole conversation again on every resumed turn. `model_usage_since_last_result` is the turn alone, so that is what gets added up.
- Those costs are list-price estimates. Turns that are stopped, and Claude Code sessions in a terminal, aren't counted.
- `guest/lib/usage.mjs` does the asking for Copilot, Grok, Cursor and Pi, which take more than one command.
- Cursor has no command for this, so the script reads the access token Cursor saved at sign-in and sends it to Cursor's own server, nowhere else. The call isn't documented and may change.
- At most two agents are asked at a time.
