# AI apps: what was verified

Date: 2026-12-29. Catalog: `app/src/main/kotlin/dev/sifi11/ditherlauncher/apps/AiCatalog.kt`.

An AI app has an interface of its own and never takes tasks from the Agents page, which is what sets it apart from an agent in `agents.json`. Each has an official Android app, so **Install** on the Download page opens a sheet that recommends that first.

Checked in the launcher itself (Android 14 x86_64 emulator), under proot, without signing in to anything.

| App | Version | Android app | Install | Open | Remove |
|---|---|---|---|---|---|
| T3 Code | 0.1.18 | `com.t3tools.t3code` | about 30 s, 540 MB on disk | `t3 serve` in a terminal tab, then its page in the browser | `t3 uninstall --yes`; projects and threads stay |
| Hermes | 1.1.2 | `ai.nousresearch.hermes.mobile` | 29 min on a heavily loaded emulator (10 min by itself with everything included), 3.7 GB on disk | `hermes` in a terminal tab | `hermes uninstall --yes`, plus the tools and caches it leaves; settings, memory and chats stay |

## T3 Code

- `t3 serve` listens on `127.0.0.1:3773` only. The port is passed explicitly, so a clash shows up in the terminal rather than moving the page somewhere the launcher doesn't look.
- A browser has to be paired once. The launcher runs `t3 pair` (about a second) and opens the link it prints; from then on the browser's cookie lasts 30 days, so opening a T3 Code that's already running goes straight to the page.
- **Connect phone app** opens the `t3code://pair` link from the same command, and copies the pairing link in case the app doesn't take it. T3's source shows that its Android app allows plain HTTP and reads these links. The app itself wasn't tried: the emulator has no Google Play.
- Closing its terminal tab stops the server and everything it started.

## Hermes

- Installed without its browser (Chromium has no sandbox under proot), its computer-use driver and its background service (there is no service manager).
- Its Android app reaches a self-hosted Hermes only over HTTPS, through Tailscale or a Cloudflare Tunnel. That's more than a button can do, so the launcher links to [its instructions](https://hermesagent.com/docs/user-guide/mobile).
- `hermes uninstall --yes` leaves its downloaded tools behind, 2.8 GB with the full install, so the launcher removes those too.

## Pausing

Neither is paused with the screen off while it's open, as with an agent in a terminal. T3 Code is recognized by its command. Hermes runs on a Python of its own, so it's recognized by the folder that is in, `~/.hermes`.
