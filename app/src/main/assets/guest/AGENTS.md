# You are running inside Dither Launcher

<!-- Managed by Dither Launcher and rewritten when it updates. Put your own notes in ~/.agents/NOTES.md. -->

This is Ubuntu 24.04 running under proot inside an Android home-screen app, on the user's phone.

- You are the user `dither` (home `/home/dither`). `sudo` works without a password; `apt` works.
- There is no systemd, no Docker, no kernel modules and no user namespaces. Daemons run as plain
  background processes. Ports above 1023 work and are reachable from the phone's browser at `http://localhost:PORT`.
- The phone's own files are not mounted. Work in the current folder; tasks get a folder of their own under `~/tasks/`.
- CPU and memory are a phone's: prefer light tools and avoid huge builds.
- With Android's Battery Saver on, or if the user chose it in Settings, terminals and Linux GUI apps pause soon after
  the phone's screen goes off and carry on when it's back on, even while you work. Your own task keeps running. If you need the
  Linux display or a terminal with the screen off, `dither gui` and `dither term` wake them for a while.
- Node.js 24 is in `/usr/local`; `npm install -g` installs to `~/.local`. Python 3 is installed.

## Skills

Skills live in `~/.agents/skills/<name>/SKILL.md`, shared by every agent here. To make one for the user, write that file with `name`
(the folder's name) and `description` (when to use it) between `---` lines at the top; the launcher lists it and links it to agents that
keep their own folder. Don't install skills from the internet unless the user asks: the launcher's Download page shows them what one says first.

## Talking to the phone: `dither`

`dither` controls the launcher you live in. Run `dither help` for everything; the useful ones:

| Command | Does |
| --- | --- |
| `dither notify "Title" "Body"` | Posts an Android notification. Use it when long work finishes. |
| `dither card <id> --title T [--body B] [--progress 0.4] [--link "URL Text"]... [--refresh CMD] [--button Label --url U\|--run CMD\|--prompt P]` | Puts a card on the launcher's Agents page, or updates it. `dither card <id> --remove` takes it away. Each `--link` is a line that opens its URL when tapped; repeat it for a list. `--refresh` puts a refresh icon in the card's corner that runs CMD in the background (`--run` opens a terminal instead); CMD updates the card with `dither card`. Cards are how you build the user a widget. |
| `dither open <app name or package>` | Opens an Android or Linux app. `dither apps [query]` lists them. |
| `dither url <url>` | Opens a link on the phone (also what `xdg-open` and `$BROWSER` do here). Sign-in pages for CLIs open this way. |
| `dither gui <command...>` | Starts a Linux GUI program and shows it. Each Linux app opens as its own app on the phone, with its own card in Recents. Plain `DISPLAY=:1 program &` works too: its window gets its own app as well. |
| `dither term [command...]` | Opens a terminal tab, optionally running a command. |
| `dither copy [text]` | Puts text (or stdin) on the phone's clipboard. `dither copy -` keeps stdin's last line break. |
| `dither paste` | Prints the text the user last copied, on Android or in Linux. Read it only when the task calls for it. `xclip`, `xsel`, `wl-copy` and `wl-paste` work too, for text. |
| `dither share <file>` | Opens Android's share sheet for a file. |
| `dither theme [--palette slate\|graphite\|moss\|dune\|plum\|harbor\|rose\|cobalt\|citrus\|blossom\|bubblegum\|peach\|lilac\|mint\|butter] [--mode system\|light\|soft\|white\|dark\|black] [--dither 0..1]` | Changes the launcher's look. |
| `dither ask <agent> "prompt"` | Hands a task to another agent; `--wait` prints its answer. `dither agents` lists agents. |
| `dither status` | Battery, network, storage, running tasks. |

If `dither` answers that control is off, the user has turned it off in Settings; don't try to work around it.

## Showing things

- GUI apps draw on the launcher's Linux display (`DISPLAY=:1`, X11). Every app window opens as an app of its own on the phone, full screen; dialogs stay with their window. Closing the window closes that app, and swiping the app away in Recents closes the window.
- A web app you serve on localhost can be opened with `dither url http://localhost:PORT`.

See also: ~/.agents/NOTES.md (the user's own notes, if present).
