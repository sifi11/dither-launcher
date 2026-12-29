# Skills: how they work and what was verified

Date: 2026-12-29, in the launcher's Ubuntu (Android 14 x86_64 emulator).

Every skill is a folder in `~/.agents/skills` with a `SKILL.md` in it. That folder is the truth: the launcher lists what is there, whoever put it there, and keeps where a skill came from in `.dither-skill.json` beside it.

## Which agents see them

| Agent | How | Checked with |
|---|---|---|
| Codex, Copilot, Muse, Grok | Read `~/.agents/skills` | A test skill showed up in `codex debug prompt-input`, `copilot skill list`, `muse skills list` and `grok inspect` |
| OpenCode | Reads it | Asked on its free model, it named the test skill, and a `/name` task from the launcher read and followed it |
| Pi | Reads it | Its own `docs/skills.md` |
| Cursor | Reads it | The folder is in its code. Not signed in, so not seen working |
| Claude Code | Links in `~/.claude/skills` | With the links in place, `claude -p` listed the test skill as a skill and a command |
| Antigravity | Links in `~/.gemini/config/skills` | [Its documentation](https://antigravity.google/docs/skills.md). Not signed in, so not seen working |

An agent that needs links has `skillsLink` in `agents.json`. Links are made for installed agents when a skill or an agent changes and when the launcher comes forward. A skill the agent already has by the same name is left alone, and only links into `~/.agents/skills` are ever taken away.

`/name` in a prompt goes as typed to Claude Code, which runs its skills that way without a screen. Every other agent is told to read that skill's `SKILL.md` and follow it. An agent's own command by the same name wins.

## Where they come from

- **skills.sh**: `GET /api/search?q=` to search and `GET /api/download/<owner>/<repo>/<skill>` for the files. These are what its own site and `npx skills` use. The documented API, `/api/v1/`, needs a Vercel account. If they change, the tab says skills.sh can't be reached and the rest keeps working. Results from places other than GitHub are left out, because they can't be downloaded this way.
- **A GitHub link**: the repository's zip from `codeload.github.com`, and every folder in it with a `SKILL.md`. A branch with a slash in its name isn't understood.
- **A file**: a `SKILL.md`, or a zip with one or more skills.

Files are limited to 20 MB and 1000 per skill, 100 MB per download, and can't have a path that leads out of the skill's folder.

## Recommended skills

Each was read before it was added: it works by itself, on any agent, and doesn't install anything. Left out on purpose:

- `vercel-labs/skills/find-skills` has the agent install skills with `npx skills add`, which skips reading them first.
- `mattpocock/skills/grill-me` only calls `grilling`, so that is the one recommended.
