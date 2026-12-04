# Vault sync (Mac <-> Mail.ru Cloud)

Keeps `~/brain` on every Mac in sync through a Mail.ru Cloud folder (the hub) with `rclone bisync`.
The phone keeps using Remotely Save against the same folder. Runs on the host Mac, not in Docker.

| File | Purpose |
|:---|:---|
| `brain-sync.sh [--resync\|--dry-run]` | one sync run; writes `~/brain/.sync-status` after a successful run |
| `filters.txt` | what never syncs (machine-local files, Remotely Save metadata and settings, caches) |
| `install-launchd.sh` / `uninstall-launchd.sh` | LaunchAgent `com.brain.sync`, every 15 minutes |
| `probe-remote.sh <remote:path>` | checks what a remote can do (modtime, hashes) in a throwaway folder |
| `../test/sync-test.sh` | scenario tests; `BRAIN_TEST_HUB=remote:folder` runs them against a real remote |

Environment: `BRAIN_REMOTE` (required, `brainhub:<folder>`), `BRAIN_ROOT` (default `~/brain`),
`BRAIN_SYNC_COMPARE` (default `size,modtime`), `BRAIN_SYNC_EXTRA`, `BRAIN_SYNC_MAX_DELETE` (percent,
default 25), `BRAIN_SYNC_STATE` (default `~/.cache/brain-sync`), `RCLONE_PASSWORD_COMMAND` (optional).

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
