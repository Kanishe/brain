# Vault sync (Mac <-> Mail.ru Cloud)

Keeps `~/brain` on every Mac in sync through a Mail.ru Cloud folder (the hub) with `rclone bisync`.
The phone keeps using Remotely Save against the same folder. Runs on the host Mac, not in Docker.

| File | Purpose |
|:---|:---|
| `brain-sync.sh [--resync\|--dry-run]` | one sync run; writes `~/brain/.sync-status` after a successful run |
| `filters.txt` | what never syncs (machine-local files, Remotely Save metadata and settings, caches) |
| `install-launchd.sh` / `uninstall-launchd.sh` | LaunchAgent `com.brain.sync`, every 15 minutes |
| `probe-remote.sh <remote:path>` | checks what a remote can do (modtime, hashes) in a throwaway folder |
| `install-cron.sh` / `uninstall-cron.sh` | the same on Linux: one marked crontab block, every 15 minutes at minutes 7, 22, 37, 52, `flock` against overlapping runs (tested by `../test/cron-install-test.sh`) |
| `../test/sync-test.sh` | scenario tests; `BRAIN_TEST_HUB=remote:folder` runs them against a real remote |

Environment: `BRAIN_REMOTE` (required, `brainhub:<folder>`), `BRAIN_ROOT` (default `~/brain`),
`BRAIN_SYNC_COMPARE` (default `size,modtime`), `BRAIN_SYNC_EXTRA`, `BRAIN_SYNC_MAX_DELETE` (percent,
default 25), `BRAIN_SYNC_STATE` (default `~/.cache/brain-sync`), `BRAIN_SYNC_CHOWN` (optional `uid:gid` the vault is chowned to after every real run), `RCLONE_PASSWORD_COMMAND` (optional).

## Why the `mailru` backend, not `webdav`

Mail.ru WebDAV keeps neither modtimes nor hashes (`probe-remote.sh`: `modtime: no`, `hashes: none`), so a
same-size edit (for example the `updated:` field of a worklog card) and conflicts are not detected
(`test/sync-test.sh` fails 2 of 13 there). The native `mailru` backend passes 13 of 13. It needs an app
password with the access "Full access to Mail, Cloud and Calendar" (all protocols); the WebDAV-only
password is rejected. Keep `speedup_enable = false`: with it on, rclone asks Mail.ru whether any user
already stores a file with the same hash, which leaks fingerprints of confidential files.

## Request throttling and the Mail.ru anti-bot block

The `mailru` backend talks to the `cloud.mail.ru` web interface, not to WebDAV. After about 2000 requests in
25 seconds Mail.ru switches on an anti-bot check: every request gets `HTTP 302` with `X-Challenge: required`,
and rclone reports `invalid character '<'` (it received an HTML page instead of JSON). The block lasts about an
hour and every new request while it lasts only extends it.

`brain-sync.sh` therefore always runs with `--checkers 2 --transfers 2 --tpslimit 2`. This is why one cycle
takes about a minute even when nothing changed, and why a first `--resync` of a 500 MB vault takes 5-10 minutes.
Do not remove these flags and do not raise them through `BRAIN_SYNC_EXTRA`.

If the block hits anyway (`invalid character '<'` in `~/.cache/brain-sync/sync.log`):

1. Stop every run: `sync/uninstall-launchd.sh`, close anything else that uses `brainhub:`.
2. Wait at least one hour without a single request.
3. Check with one request: `rclone lsd brainhub:`. A folder list means the block is over; `invalid character '<'`
   again means wait longer.
4. Start `sync/install-launchd.sh` again. A normal cycle needs no `--resync`: the bisync listings are kept.

If the block keeps coming back with the throttle on, the fallback is another hub (SFTP on your own server or
router, or WebDAV with `--download-hash`); see the design note `infra/portable-brain/2026-12-01_shared-agent-memory-design`.

## Cutover (same steps on each Mac, corporate first)

1. **Hub folder.** In Obsidian open Remotely Save settings and note "Remote Base Dir". That folder is the
   hub, so `BRAIN_REMOTE=brainhub:<that folder>`. Check it with `rclone lsd probe-mailru:` or after step 3.
2. **App password.** id.mail.ru -> Security -> app passwords -> add `rclone-brain`, access "Full access to
   Mail, Cloud and Calendar". It can be revoked there at any time. Never paste it anywhere except rclone's prompt.
3. **Remote.** `rclone config` -> `n` -> name `brainhub` -> storage `mailru` -> `client_id`/`client_secret`
   empty -> `user` = login -> `pass`: `y`, the app password -> `speedup_enable`: `2` (Disable) -> no advanced
   config. `rclone lsd brainhub:` must list the folders. Remove the probe remotes:
   `rclone config delete probe-mailru; rclone config delete probe-webdav`.
   **Second Mac without retyping.** Instead of `rclone config`, copy only the `[brainhub]` section from the
   first Mac (the file also holds unrelated remotes). On the first Mac:
   `(umask 077; awk '/^\[/{p=($0=="[brainhub]")} p' ~/.config/rclone/rclone.conf > ~/brainhub.conf)`.
   Move that file to the second Mac over AirDrop or `scp`, never through chat, mail or a messenger (the password
   is only obscured, so the file is the credential). On the second Mac:
   `mkdir -p ~/.config/rclone && test ! -e ~/.config/rclone/rclone.conf && mv brainhub.conf ~/.config/rclone/rclone.conf && chmod 600 ~/.config/rclone/rclone.conf`.
   Delete every temporary copy afterwards. If `rclone.conf` already exists on the second Mac, merge the section by hand.
4. **Encrypt the config (recommended).** The password in `rclone.conf` is only obscured, not encrypted.
   `rclone config` -> `s` (Set configuration password), choose a long random password, then store it in the
   Keychain (the command prompts for the value): `security add-generic-password -a "$USER" -s rclone-config -w`.
   Add to `~/.zshrc`: `export RCLONE_PASSWORD_COMMAND='security find-generic-password -s rclone-config -w'`
   (rclone runs this command without a shell, so no `$USER` or other variables inside it).
5. **Backup.** `cp -R ~/brain ~/brain-backup-$(date +%Y%m%d)`. Close Obsidian.
6. **Stop Remotely Save on the Mac.** Settings -> Remotely Save: turn off "Run sync automatically every" and
   "Sync on start". The phone keeps its settings.
7. **Dry run.** `export BRAIN_REMOTE=brainhub:<folder>` and `sync/brain-sync.sh --resync --dry-run`, then read
   `~/.cache/brain-sync/sync.log`: only the expected copies, no deletions. On a second Mac, first make sure
   nothing you deleted elsewhere is still on this Mac: `--resync` has no history, so a file that is missing
   from the hub is treated as new here and is uploaded back. Delete (or move out of the vault) such files on
   this Mac before the real `--resync`. List what would be copied with
   `grep -iE 'skipped (copy|delete)' ~/.cache/brain-sync/sync.log`. A dry run on 450 objects takes 3-5 minutes.
8. **Seed.** `sync/brain-sync.sh --resync` (corporate Mac first; on the second Mac the same command merges).
9. **Schedule.** `sync/install-launchd.sh` (it passes `RCLONE_PASSWORD_COMMAND` through when it is set).
10. **Phone.** Run Remotely Save once. Expect no `(2)` duplicates and no `*.conflict*` files. Edit a note on the
    phone and see it on a Mac after the next cycle.

Never run `--resync` on its own initiative: it is an explicit human step, and it is needed again only if
`filters.txt` changes (bisync stores its hash in `filters.txt.md5`, which is git-ignored).

## Linux server (the VPS with Hermes)

The same script runs on Linux; only the scheduler differs (`install-cron.sh` instead of launchd). The server is
one more client of the hub, so the throttling, filters and deletion rules above apply unchanged.

1. **rclone >= 1.66.** The `apt` package is too old for the bisync conflict flags. Install the official build:
   `curl -fsSL https://rclone.org/install.sh | sudo bash`, then `rclone version`.
2. **Scripts.** Only `sync/` is needed: `git clone <the brain repository> ~/brain-tools`.
3. **The hub remote, with its own app password.** Create a separate app password for the server (Cutover step 2,
   name it `rclone-brain-vps`), so it can be revoked without touching the Macs. Then on the server run
   `rclone config` and answer as in Cutover step 3 (name `brainhub`, storage `mailru`, your login, the new app
   password, `speedup_enable` = 2). `chmod 600 ~/.config/rclone/rclone.conf`, check `rclone lsd brainhub:`. Do not
   copy the Mac's section: the `mailru` token inside it must not be shared between machines. Never move a remote
   with `rclone config show`: it prints the password masked as `*** ENCRYPTED ***`, and rclone then fails with
   `Reveal failed ... illegal base64`. If the password has to be replaced in an existing remote, set it without
   echo and without shell history: `unset HISTFILE; read -rs P; rclone config password brainhub pass "$P"; unset P`.
4. **Where the vault lives.** If Hermes runs in Docker, put the vault inside a folder the container already
   mounts, for example `/root/.hermes/brain` (the container sees it as `/opt/data/brain`), so no compose change
   is needed. Keep `rclone.conf` out of that folder: the agent can read everything the container mounts, so the
   app password stays in `/root/.config/rclone/` (mode 600), readable by root only.
   The agent inside the container runs as another uid (`ls -ldn /root/.hermes` shows it, here `10000`), while
   rclone runs as root and would create root-owned files the agent cannot write. Set
   `BRAIN_SYNC_CHOWN=10000:10000` (the uid:gid from that `ls`) for the next two steps.
5. **Seed.** The vault folder must exist and is empty, so the first run downloads the hub:
   `export BRAIN_REMOTE=brainhub:<folder> BRAIN_ROOT=/root/.hermes/brain BRAIN_SYNC_CHOWN=10000:10000`,
   `mkdir -p "$BRAIN_ROOT"`, then
   `~/brain-tools/sync/brain-sync.sh --resync --dry-run`, read `~/.cache/brain-sync/sync.log`, then `--resync`
   (5-10 minutes).
6. **Schedule.** `~/brain-tools/sync/install-cron.sh` (same environment variables). It runs at minutes
   7, 22, 37, 52 so the server does not run in step with the Macs, and `flock` stops overlapping runs.
   Remove it with `sync/uninstall-cron.sh`.
7. **Check.** `cat /root/.hermes/brain/.sync-status` (time and `ok`), `crontab -l` (block `brain-sync`),
   `tail ~/.cache/brain-sync/cron.log` (empty means success), `ls -ln /root/.hermes/brain | head -3` (owner is
   the agent's uid).

Hermes reads the shared rules from `agent/AGENTS.md` of the vault. Link it with a **relative** symlink, so it
resolves both on the host and inside the container: `ln -s brain/agent/AGENTS.md /root/.hermes/AGENTS.md`
(inside the container it is `/opt/data/AGENTS.md -> brain/agent/AGENTS.md`). An absolute target such as
`/root/.hermes/brain/...` would be dangling inside the container.

Hermes loads `AGENTS.md` from its **working directory**. Chat sessions of the gateway use `terminal.cwd` from
`config.yaml` (`/opt/data`), so they pick the file up as is. The CLI started with `docker exec` inherits the
container's working directory (`/opt/hermes`) and does not: start it with `docker exec -it -w /opt/data hermes hermes`
(put that in the shell function `hermes`). Check in a new session: "which rules did you load? list the sections".

A Hermes skill that explains how to work with the vault without the CLI lives in `hermes/skills/brain-vault/`.
Install it on the server (Hermes scans skills at the start of a session):
`mkdir -p /root/.hermes/skills/note-taking/brain-vault`, copy `SKILL.md` there (for example with `scp` from a Mac),
then `chown -R 10000:10000 /root/.hermes/skills/note-taking/brain-vault` so the agent can maintain it.

The agent has no `brain` CLI inside that container: it writes worklog cards, but the index (`MOC.md`) is rebuilt
later on a Mac with `brain index`. To give the agent a machine name for the `machine` field of cards, add a
`docker-compose.override.yml` next to Hermes's compose file with `BRAIN_MACHINE: vps` (an override survives
`git pull`; editing the tracked compose file does not).

## Checking that it works

```sh
launchctl print gui/$(id -u)/com.brain.sync | grep -E 'state =|last exit'   # last exit code = 0
cat ~/brain/.sync-status                                                    # <time> ok, newer than 15 minutes
rclone size brainhub:<folder>; du -sh ~/brain                               # close to each other
```

- `state = running` right after install is the first cycle (about a minute); wait and ask again.
- `du` counts disk blocks and the hub does not hold files excluded by `filters.txt`, so a few percent of
  difference is normal; a difference of tens of percent is not.
- Two logs: `~/.cache/brain-sync/sync.log` is the full rclone output (appended on every run);
  `~/Library/Logs/brain-sync.log` gets only the tail of a failed run, so an empty file means success.
- Stale `.sync-status` (older than a day) means this Mac is not syncing; agents warn about it before trusting notes.

## Deleting and moving files between machines

`bisync` passes a deletion on only when it has a listing from the previous run, which every Mac gets after its
own `--resync`. To delete something on purpose:

1. Delete it in one place (a Mac or the hub) and let one cycle carry the deletion to the hub
   (`sync/brain-sync.sh`, or wait up to 15 minutes).
2. Only then let the other machines sync. A machine that has no listing yet (before its first `--resync`) treats
   the leftover copy as a new file and uploads it back.
3. A deleted file is not lost: the hub keeps it in `<folder>-trash/<timestamp>/` and the Mac that applied the deletion
   keeps it in `~/.cache/brain-sync/backup/<timestamp>/`. To restore:
   `rclone lsf -R brainhub:<folder>-trash | grep <name>`, then `rclone copy brainhub:<folder>-trash/<timestamp>/<path> <target dir>`.

Deleting large files in the Mail.ru web interface works the same way, but `--max-delete` does not stop it
(see Known limits).

## Changing `filters.txt`

bisync stores a hash of the filters (`filters.txt.md5` in its work directory) and refuses to run when the file
changed (`test/sync-test.sh`: `filters-changed`). This is deliberate: files that newly fall inside or outside the
filters would otherwise be read as deletions or new files. Order:

1. `sync/uninstall-launchd.sh` on every Mac.
2. Edit and commit `filters.txt`, pull it on every Mac.
3. `sync/brain-sync.sh --resync` on the first Mac, then the same on the second one, one at a time (the second
   run merges); look at `--resync --dry-run` first on each.
4. `sync/install-launchd.sh` on every Mac.

Candidates that sync today but are machine state and probably should not: `.idea/` (IDE state such as
`workspace.xml`) and other editor folders inside areas. Nothing is filtered for them yet.

## Cleaning up

Nothing is removed automatically; check these now and then:

- `~/brain-backup-<date>` made at cutover: keep a week after the last `--resync`, then remove.
- `~/.cache/brain-sync/backup/<timestamp>/`: copies of files that a cycle overwrote or deleted on this Mac.
  Remove old ones: `find ~/.cache/brain-sync/backup -mindepth 1 -maxdepth 1 -mtime +30 -exec rm -rf {} +`.
- `<folder>-trash/<timestamp>/` on the hub: same for the cloud. List with `rclone lsf brainhub:<folder>-trash --dirs-only`,
  remove a stamp with `rclone purge brainhub:<folder>-trash/<timestamp>`. Check `rclone size brainhub:<folder>-trash` first:
  it counts against the cloud quota.
- Leftovers of tests and probes in the cloud root (`rclone lsd brainhub:`): remove with `rclone purge brainhub:<name>`.
- Temporary copies of `rclone.conf` (`~/brainhub.conf`, in `Downloads`): delete after the transfer.

## Rollback

`sync/uninstall-launchd.sh`, restore `~/brain-backup-<date>`, turn Remotely Save auto-run back on. The hub keeps
overwritten and deleted files in `<folder>-trash/<timestamp>/`; each Mac keeps its own in
`~/.cache/brain-sync/backup/`.

## Known limits

- Mail.ru rejects some file names (`invalid characters in object name`) and one such name aborts the whole run.
  Decomposed Cyrillic (macOS screenshots) is handled by `--local-unicode-normalization`; characters
  `< > : " | ? *` in names are not, and `brain doctor` (stage 3) is meant to detect them.
- `--max-delete` (default 25) is a percentage of the file count, not of the size. Deleting two large files out
  of 440 is not stopped by it. Delete large files on purpose and let the deletion reach the hub (one cycle)
  before the next machine syncs; the hub keeps them in `<folder>-trash/<timestamp>/`.
- Latency is up to one interval (15 minutes) plus the time a Mac is asleep. Check `~/brain/.sync-status`.
