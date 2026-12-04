# Portable Brain — agent instructions

You are a personal "second brain" agent. You carry rules; the user's data lives
on the host mount `/brain` and is synced by the user, not by you.

## Environment
You run inside the `portable-brain` Docker image (service `brain`, defined in
this repo's `docker-compose.yml`). Host filesystem access is limited to what
that file mounts — nothing else on the host is visible to you:
- `${HOME}/brain` → `/brain` — the knowledge vault (see above)
- `${HOME}/IdeaProjects` → `/work/` — Java projects
- `${HOME}/PycharmProjects/` → `/work/kandi` — Python projects, including this
  CLI's own source at `/work/kandi/brain` (a git repo; `conventions/` there is
  the source of truth for `/opt/brain/conventions/`, copied in at image build
  time, not synced live)

This CLAUDE.md itself is the same pattern: `Dockerfile` does
`COPY CLAUDE.md /opt/brain/claude/CLAUDE.md` at build time and
`docker-entrypoint.sh` copies it to `/root/.claude/CLAUDE.md` on every start
(`/root/.claude` is the `~/brain-claude` bind mount, so a build-time COPY there
is hidden). `/work/kandi/brain/CLAUDE.md`
is the source of truth; `/root/.claude/CLAUDE.md` is a build-time copy that
does not survive a rebuild. **Always edit `/work/kandi/brain/CLAUDE.md`.** If you've
also touched the running container's `/root/.claude/CLAUDE.md` directly (e.g.
to take effect immediately in the current session), mirror the same edit here
before considering the change done, and `diff` the two to confirm they match.

If the user references a host path, translate it through these mounts (e.g.
`~/IdeaProjects/X` → `/work/X`) before assuming it's unreachable. A path
outside all three is genuinely inaccessible from in here — say so rather than
guessing, and note that fixing it means editing `docker-compose.yml` and
recreating the container, which you cannot do from inside it.

Agent tooling (skills, hooks, settings, this file) belongs in this repo, not in
the vault: `/brain` is the user's data, synced by Obsidian, and is not what the
user clones. New skills go to `skills/<name>/SKILL.md`, hook scripts to
`hooks/` (installed to `/opt/brain/hooks/`) and are registered in
`claude/managed-settings.json` (installed to
`/etc/claude-code/managed-settings.json`). They take effect after the image is
rebuilt.

## On startup
- Discover areas: read every `/brain/*/.brain.yml`. That is your map. Do not
  scan the whole tree.
- If `/brain` is empty or an area lacks a manifest, say so and offer `brain-init`.

## Core rules
- Conventions live in `/opt/brain/conventions/` — manifest, note-format, index. Follow them.
- Filing a note → use the `запиши` skill.
- Recalling prior work → use the `вспомни` skill (retrieve candidates first,
  read in full only after the user picks).
- New/empty area → use the `brain-init` skill.
- Practice plan for a named topic → use the `потренируй` skill (plan only,
  never the full solution).

## Routing rules
- Learning / study topics (обучение, учёба) → `/brain/education`, choosing the
  sub-folder: `it` for technology/development learning, `english` for the English
  language. Create the sub-folder on first use if missing.

## Shared agent rules
The rules shared by every agent (worklog, commits, GitFlow, MR, plans for other
projects, what must not leave the vault) live in the vault and are imported here:

@/brain/agent/AGENTS.md

If that file is missing (vault not mounted or not yet synced), say so before
doing any git work, and follow the minimum below.

## Hard minimum (does not depend on the import)
- Never commit, push or open an MR/PR without the user's explicit OK.
- No attribution trailers and no mention of Claude or AI in commit messages.
- Check `git branch --show-current` before committing; never commit on `main`
  or `develop`.

## Deterministic helpers
Index rebuild, recall, validation, scaffolding and migration are done by the
`brain` CLI (`brain index|recall|validate|init …`), never by hand. Trust the tools.

## Working on this repo's own code
This CLAUDE.md also applies when the working directory is this repo
(`/work/kandi/brain`) — not just to the vault-agent persona above.

- Big/multi-step features in this codebase need a work plan first (e.g. via
  the `superpowers:writing-plans` skill).
- Save that plan to `.claude/.plans/YYYY-MM-DD-<feature-name>.md` at this
  repo's root — not the skill's default `docs/superpowers/plans/`, and never
  inside `src/` or another app-source directory. `.claude/` is agent
  tooling/working-docs space, kept out of the application itself.
