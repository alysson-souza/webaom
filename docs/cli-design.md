# CLI design

Status: draft, reviewed. This document describes where the `webaom` command line should go after
2.6.0, the first release that shipped it. It builds on the existing picocli tree in
`src/main/java/epox/webaom/cli/Cli.java` and marks every change that breaks 2.6.0 behaviour.

## What stays

- **One state shared with the desktop app.** Config, database, AniDB credentials, wanted extensions
  and rules are the same files the GUI uses. A file identified in either app is cached for both.
- **Preview before moving files.** `rename` and `process` show their plan before they rename or
  move anything. `mylist add` and `mylist remove` write to MyList directly, without a preview.
- **Results on stdout, everything else on stderr.** `--format table|json|jsonl` controls stdout.
  `NO_COLOR`, `--color` and `--hyperlinks` control styling.
- **Offline where possible.** Cache hits in `identify` and `rename` need no AniDB session.
  `mylist status` should too, and doesn't yet (F14).
- **AniDB flood safety.** A connection-level failure (ban, dead session, timeout) stops the batch
  during identification. The MyList write loop doesn't stop yet (F6).

## Fixes to 2.6.0 behaviour

Anything wrong in the shipped 2.6.0 CLI is fixed, not deferred. These ship first, before any new
command. The CLI package in this branch is unchanged from the `v2.6.0` tag. Every item was checked
against the source; F16 also depends on Windows path behaviour and has not been run on Windows.

IDs are stable labels, not a ranking. The groups are ordered by what is at stake.

| Group | Fixes |
| --- | --- |
| Changes MyList or files the user didn't ask to change | F1, F6, F7, F8, F9, F10, F11, F12 |
| Loses the user's login | F19 |
| Reports the wrong thing | F3, F13, F14, F15, F16, F20, F22 |
| Wastes time or hides progress | F2, F4 |
| Blocks automation, or the docs mislead | F5, F17, F18, F21 |

### Changes MyList or files the user didn't ask to change

#### F1. `mylist add` overwrites entries the user already curated

`mylist add` always calls `AniDBFileClient.addOrEditMylistEntry` and fills every field the user did
not pass from config defaults (`CliApplication.mylistDefaults`). The request sends state, viewed,
source, storage and other every time (`AniDBFileClient.mylistAddParameters`). Running
`webaom mylist add ep07.mkv` on an episode marked watched last year can reset it to unwatched.

The GUI never does this. Its pipeline uses `addFileToMylist`, whose javadoc says a bulk run must
never rewrite entries the user curated.

A user who types `mylist add` means "make sure I own this episode". New behaviour:

- New entry: create it from config defaults plus any field flags given.
- Existing entry, no field flags: leave it untouched. Report `already listed (kept)` as success.
- Existing entry with field flags (`--watched`, `--state`, `--source`, `--storage`, `--other`):
  send `edit=1` with only those fields. AniDB keeps every optional field that is not supplied
  (`docs/udp-api-definition.md`, MYLISTADD), so `--storage NAS` changes storage alone.

This is a behaviour change for scripts that relied on `mylist add` to reapply config defaults.
The changelog says so.

#### F6. A ban during MyList writes doesn't stop the batch

During identification, a connection-level failure (ban, exhausted retries) stops the batch. In the
`mylist add` and `mylist remove` write loop, the same exception is caught as an ordinary file
failure (`CliApplication.java`, the `catch (Exception)` around the MyList switch) and the loop moves
on. After a 555 ban, a NAS job keeps sending requests, which can extend the ban. After a timeout,
every remaining file goes through its own retries.

Fix: treat connection-level failures as fatal in every phase that talks to AniDB. Keep the
outcomes already completed, write them to stdout as [Structured output](#structured-output)
describes, and report how many files were never tried. Exit with 5 for a ban and 3 otherwise.

#### F7. `rename --apply` without `--move` can still move files

Without `--move`, the CLI replaces the move script with a comment, but the rename script can still
produce a path. `Rules.finalizeFilename` keeps path separators, so `DO SET 'Season 1/%enr'` in the
rename section makes `rename --apply ep07.mkv` create `Season 1/` and move the episode and its
companion files there. A collector who leaves out `--move` to keep files in place gets them moved.

Fix: when moves are off, a destination whose parent differs from the source's parent is an error
for that file. The preview names the rule output, and nothing is applied for it.

#### F8. A failed refresh leaves the old identification in place

`identify --refresh` on a file whose new lookup gets "no such file" sets the job to unknown but
keeps the previous AniDB data and MyList ID on it. The JSON writer still emits `.anidb` for that
row, so `jq '.anidb.file.id'` returns a stale ID next to `"status": "unknown"`. The cache-hit test
(`job.anidbFile != null && !job.incompl()`) doesn't look at the status either. The next run without
`--refresh` reports the file as `identified` from that stale data.

Fix: a definitive "no such file" clears the AniDB association and stores the cleared state. Output
includes `.anidb` only when the identification is valid for this file.

#### F9. A same-size replacement can act on the wrong MyList entry

A cached job is reused when its stored size matches the file on disk. The source comment above
`identify` says so and names `--refresh` as the escape hatch. `mylist add` and `mylist remove`
re-query by the cached AniDB file ID, not by hash. If a downloader replaced `current.mkv` (episode
A) with an equally large episode B, `mylist remove current.mkv` removes episode A's entry.

Size and modification time together are a good cache check, but not proof: a sync tool can keep
the old time on a new file. Fix:

- Store the modification time with the size. Treat the cache as stale when either changes. This
  needs a new schema version (see the migration rules in `AGENTS.md`).
- A job stored before that schema version has no time. The first command that needs to know what
  the file contains (`identify`, `rename`, `process`, `mylist add`) re-hashes it once and stores
  the time. `mylist status` reads only the database (F14) and doesn't re-hash.
- `mylist remove` always hashes the file in the same run and looks up the MyList entry from that
  ED2K hash, never from a cached file ID. Size and time can match after a replacement, and
  removing the wrong entry can't be undone, so this command pays the cost of hashing every time.

#### F10. The CLI sends requests faster than AniDB allows

AniDB allows at most one request every 2 seconds in the short term and one every 4 seconds "over
an extended amount of time", which it leaves undefined (`docs/udp-api-definition.md`, flood
protection). The CLI takes the configured delay as-is if it is positive (`CliApplication.connection`,
`positiveOr`), so an edited or old config with a 1-second delay is used. The GUI slider stops at 3
seconds, and the README says the minimum is 2. The three disagree, and none of them meets the
long-term rule for a 500-file batch.

Fix:

- Both apps wait at least 4 seconds between requests, from the first request. A longer configured
  delay is kept. Since the long-term limit is undefined, the only safe floor is the long-term
  one. A 12-file batch takes a few seconds longer than it would at 2.
- Only one WebAOM process talks to AniDB at a time, per OS user. Two processes pacing themselves
  separately would double the rate. The lock:
  - lives in one place per OS user, in the user's cache directory, whatever `--config` says, so
    two configs can't run two sessions;
  - is taken before the first AniDB packet and held until logout;
  - records when the next request may be sent. The next holder waits until then, so a handoff
    from one process to another keeps the 4-second gap.

  A second process that needs AniDB while the lock is held exits with 3 and names the holder:
  `Another WebAOM process is using AniDB (desktop app, pid 4121). Close it or try again later.`
- The GUI slider, `config set anidb.delay` and the README all use the 4-second floor.

#### F11. Saving the config can undo another process's changes

`rules edit` loads the whole config, waits for the editor, then writes the whole config back
(`Options.saveToFile`). Running `webaom login` in another terminal while the editor is open, then
saving the rules, restores the old credentials. Both commands report success. The same happens
with the GUI open, or with any two CLI commands that save.

Fix: at save time, re-read the config and write only the keys this command changed, under a file
lock. If a key this command changed was also changed by someone else, keep the user's edited rules
file and report the conflict.

#### F12. A symlink makes `rename` act on the file it points to

`FileDiscovery` resolves an explicitly given symlink with `toRealPath` before planning. With
`incoming/ep07.mkv -> library/original.mkv`, `rename --apply incoming/ep07.mkv` renames
`library/original.mkv` and its companions such as `library/original.en.srt`, and the link in
`incoming` ends up pointing at nothing.

Moving a link has its own traps. A relative link moved to another directory points somewhere else,
and the cross-filesystem copy path (`CliApplication.copyPreservingAttributes`) can copy the target
as a regular file.

Fix, for `rename` and `process` alike:

- Hashing follows links, so a linked file can still be identified.
- A file symlink can be renamed in its own directory. The link is renamed and its target is not
  touched.
- A file symlink whose destination is in another directory is skipped with
  `skipped: symlink can't be moved`.
- Directory symlinks, given on the command line or found while scanning, are not followed.
- A file symlink found while scanning a folder is skipped. Every skipped symlink is named on stderr,
  never dropped silently.
- `--follow-links` acts on link targets instead, including their companions and linked directory
  trees. The preview header says `following symlinks` when it is on.

### Loses the user's login

#### F19. An OS update makes saved credentials unreadable

`UserPass` encrypts the stored password and API key with a key derived from system properties,
including `os.version` and `user.language` (`UserPass.generateEnvironmentKey`). `os.version`
changes with macOS point releases, and on Linux it is the kernel release, which changes with
every kernel update. Afterwards decryption fails, `UserPass.set` quietly sets the password to null,
and the CLI says "AniDB credentials are missing. Run `webaom login`" to someone who did log in. A
NAS job stops working after every kernel update. The GUI asks for the password again with no
reason given. Copying a config to a new machine has the same effect.

Fix:

- Derive the key only from values that stay put for one user on one machine: `os.name`,
  `os.arch`, `user.name`, `user.home`.
- On load, try the new key first, then the old one. If the old key works, re-save with the new
  key.
- If neither works, nothing fails at load time. Commands that don't need AniDB (`hash`,
  `config show`, `rules`, cache hits) run as usual, and `WEBAOM_USERNAME`/`WEBAOM_PASSWORD` still
  work. A command that needs the stored password says what happened and exits with 4:
  "Saved AniDB credentials can't be read on this machine (they were saved under a different
  system or OS version). Run `webaom login` to save them again." `login` replaces them.
- The key comes from public facts about the machine, so this hides the password from casual
  reading and nothing more. `login` says so before it saves (see [First run](#first-run)).

Credentials last saved before the most recent OS change can't be recovered, because the old key
included the OS version that changed. Credentials saved since then still decrypt with the old key
and are moved to the new one on first load.

### Reports the wrong thing

#### F3. Exit code 2 means three different things

2.6.0 returns 2 for usage errors, for missing credentials, and for AniDB connection, ban and
authentication failures. A script can't tell "fix the command" from "try again later" from "stop
retrying". The fix is the exit code table under [Contracts](#exit-codes). A ban needs its own
exception type in the transport: today reply 555 and an access-denied reply share the
`CLIENT_USER` category, so the category alone would misclassify them. The changelog lists the new
codes.

#### F13. Server errors and malformed replies are reported as unknown files

`retrieveFileData` returns null for "no such file", for an internal server error and for any
unexpected reply. Unparseable metadata ends up in the same branch. All of them become
`status: unknown`, which tells a collector the release isn't in AniDB when the real problem was the
server.

Fix: `unknown` means only a definitive "no such file". Server and protocol errors are a failed
lookup with the reason, and they don't touch a previously valid cache entry.

#### F14. `mylist status` contacts AniDB

The help says `mylist status` reports MyList membership "as last seen by WebAOM". For a file that
isn't cached, it hashes the file and opens an AniDB session. On a fresh NAS it asks for
credentials. A batch of 99 cached files and one new one can abort on the new one.

Fix: `mylist status` reads only the database. A file WebAOM has never seen is reported as
`not_cached`, which is a different answer from "not in MyList".

#### F15. A lost report still exits 0

stdout is a `PrintWriter`, which records write errors instead of throwing them, and nothing calls
`checkError`. `hash --format json ep07.mkv > /dev/full` exits 0. A nightly `rename --apply` whose
report goes to a full disk exits 0 with no report.

Fix: check the writer after the final flush. On failure, say so on stderr and exit non-zero, and
make clear that changes already applied did take effect.

#### F16. Windows case-only renames are reported as unchanged

The planner compares source and destination with `Path.equals` before it reaches its case-only
rename logic. On Windows that comparison ignores case, so a rule that turns `episode.mkv` into
`Episode.mkv` is reported as `unchanged` and skipped. This comes from Windows path behaviour and
hasn't been run on Windows.

Fix: compare the spelled names when deciding whether there is work to do, then check the directory
entry after the rename before reporting success.

#### F20. Starting without arguments on a headless machine "succeeds"

With no arguments, `WebAOM.main` starts the desktop app. On a NAS, `java -jar webaom-lite.jar`
can't start Swing, prints `Exception: <message>` and a stack trace to stderr, and exits 0
(`WebAOM.java`, the catch around `launch()`).

Fix: with no arguments and no display, print the CLI help and exit 0. A real failure to start the
desktop app on a machine with a display exits non-zero with a one-line message and no stack trace,
and shows the same reason in a dialog, since a desktop user who double-clicked the app has no
terminal to read. Each launcher's no-argument behaviour is in [First run](#first-run).

#### F22. An empty inbox is reported as a failure

When a directory holds no supported files, `discover` throws `No supported files found.` with exit
1 (`CliApplication.discover`). A nightly job on an empty inbox, the normal case on a quiet night,
looks like a failed run and prints no JSON at all.

Fix: a readable directory with nothing to do, or an empty `--files-from` list, is zero work. The
command exits 0 and writes `[]` for `json` and nothing for `jsonl`. stderr says
`No supported files in /srv/incoming.` A named path that doesn't exist or can't be read is still a
usage error.

### Wastes time or hides progress

#### F2. Missing credentials are reported after the first file is hashed

`identify` and `rename` hash a file before opening the AniDB connection, and the credential check
happens when the connection opens. With no credentials, the user waits for the first file to hash,
which can take minutes for a large file, and then the batch aborts.

Fix: before hashing, work out whether the requested operations need AniDB, and check credentials
then if they do. A run needs AniDB when any file is not a complete cache hit, when `--refresh` is
given, or when it will write to MyList. A run that needs none of those still works offline.

```text
Error: AniDB login required to identify these files. Run `webaom login`, then repeat this command.
```

#### F4. Results appear only after the whole batch

`printResults` runs once, after every file is done, in all three formats. A 500-file `identify`
prints nothing on stdout for 30 minutes, and a run killed at minute 29 loses every result line,
even with `--format jsonl`. The fix is in [Long batches](#long-batches): rows stream as each file
finishes.

### Blocks automation, or the docs mislead

#### F5. Saved rules and credentials need a person at a terminal

`rules edit` is the only way to save rules, so a NAS setup script can't install a rules file. A job
can already pass `--rules FILE` for a single run, but the saved rules stay unchanged. Credentials
for a job already work through `WEBAOM_USERNAME` and `WEBAOM_PASSWORD`, but storing them still needs
a terminal.

Fix: `rules set FILE|-`, and `login --username U --password-file FILE [--api-key-file FILE]` as
[First run](#login) describes.

#### F17. The README's first rule example doesn't work

The README's rename example starts with `IF A(Naruto) DO FAIL // Skip Naruto files`. The engine
compares the whole operation to `FAIL`, so the trailing comment makes it an unrecognised operation
and the engine skips the line. Naruto files are not skipped, in the GUI or the CLI. `rules check`
rejects the line with "unsupported operation", which is the only sign anything is wrong.

Fix: support trailing `//` comments after every operation in both `Rules` and `RuleDocument`,
which keeps the grammar the two must share in step. Then check every rule example in the README
with `rules check` as part of the build.

#### F18. Usage hints name the wrong command

On a bad argument, the hint uses the leaf command name: `webaom mylist add --state typo ep07.mkv`
prints `Try 'add --help'`. Other hints and rerun lines say `webaom ...`, which is wrong for a
Windows user, who types `webaom-cli`, and for anyone running the JAR or AppImage.

Fix: every hint and rerun line uses the full command path, starting with the command as the user
launched it: `webaom-cli` from the Windows console launcher, `java -jar webaom-<version>-lite.jar` from
the JAR, the AppImage's path from the AppImage. The launcher is known from jpackage's
`jpackage.app-path` property or the JAR's location. When neither is available, hints say `webaom`.

#### F21. The README doesn't say how to run the CLI from an installed package

The README's command-line section shows only `java -jar webaom-2.6.0-lite.jar --help`. Someone who
installed a native package can't find the CLI:

- The Windows installer adds a console launcher, `webaom-cli.exe`, in the install directory, not on
  `PATH`. The GUI's `WebAOM.exe` has no console.
- macOS has only the app. The CLI works as `/Applications/WebAOM.app/Contents/MacOS/WebAOM`, but
  nothing says so.
- The `.deb` installs under `/opt` and puts nothing on `PATH`.
- The AppImage passes arguments through, so `./WebAOM-….AppImage --help` works, undocumented.

Fix, in two steps. With the other fixes, the README documents how to run the CLI from each package
as it ships today, using full paths. Later, the packages put the command on `PATH`, as
[First run](#reaching-the-cli) describes.

## Command tree

```text
webaom [--config FILE] [-q | -v] [--color WHEN] [--hyperlinks WHEN] [--no-color]

  process PATH...           NEW  what the GUI's Start does: identify, MyList add, rename and move
  identify PATH...               [--refresh]
  rename PATH...                 [--apply] [--move] [--rules FILE] [--refresh] [--follow-links]
  hash PATH...                   [--all --crc32 --md5 --sha1 --tth]
  mylist add|remove|status PATH...   add changes per F1

  jobs list                 NEW  stored files [--status S] [--anime REGEX] [--missing]
  jobs show PATH|ID         NEW  full metadata for one file, as the GUI's Show Info does
  jobs forget PATH|ID...    NEW  the GUI's "Remove from Jobs"; files and MyList untouched

  rules show | check [FILE] | edit
  rules set FILE|-          NEW  validate and save without opening an editor

  config show | path
  config get KEY            NEW
  config set KEY VALUE      NEW
  config keys               NEW  settable keys with types and current values

  login [--username U] [--password-file FILE|-] [--api-key-file FILE|-] [--no-verify]
  logout                    NEW  clears stored credentials
  doctor
  db upgrade [--yes]
```

Every file command also takes `--files-from FILE|-` and `-0`/`--null` (see [Input](#input)).

## `process`

`process` is the command most people want. It does what dropping files into the GUI and pressing
Start does, in one pass over the files.

### Actions and their defaults

| Action | Default | Override |
| --- | --- | --- |
| Identify | always | `--refresh` |
| MyList add | config "add to MyList" | `--mylist`, `--no-mylist` |
| Rename | config "auto rename" | `--rename`, `--no-rename` |
| Move rules | on whenever rename is on | `--move`, `--no-move` |
| Symlinks | not followed (F12) | `--follow-links` |

Move rules are on by default because Start applies them: `Rules.apply` runs both the rename and
move scripts whenever auto-rename is on. A collector who files episodes into a library with move
rules expects them filed. `rename --move` stays opt-in because that is the 2.6.0 contract. Each
command's help states the difference.

MyList behaves as F1 describes. Existing entries are kept unless a field flag is given. The field
flags and `--rules FILE` are shared with `mylist add` and `rename` through picocli mixins.

Flags are validated before any hashing or network access. Contradictions are usage errors, for
example `--no-rename --move`, `--no-mylist --watched` and `--apply --dry-run`. Rules files are
parsed and credentials checked (F2) at the same point.

### Modes

| Invocation | Behaviour |
| --- | --- |
| `process PATH` with stdin, stdout and stderr all terminals, `--format table` | Preview, then ask on stderr, e.g. `Apply this plan to 12 videos and 3 companions? [y/N]` |
| `process PATH` otherwise (pipe, `\| tee`, `2>log`, cron, `--format json`/`jsonl`) | Preview only, never waits for input |
| `process PATH --dry-run` | Preview only, never prompts |
| `process PATH --apply` | Apply without prompting |

The prompt needs all three streams on a terminal. With `2>run.log`, the question would go to the
log and the user would see a preview followed by a silent wait, so that case previews only.

Enter, EOF and Ctrl-C at the prompt leave everything unapplied. Approval covers the inputs and
destinations shown. A file that changed after the preview, or whose destination or a companion's
destination became occupied, is left in place and counts as a failure. A new file that appeared
in the folder is not included; it needs a new run.

Invalid or empty input leaves the database alone. A preview with files can upgrade the shared
database to schema 9, which older builds cannot open. The preview stores each
identification in the database, and a complete cache hit skips hashing and the AniDB file lookup.
Only the MyList writes and the local moves remain.

### What the user sees

A header goes to stderr before the first file is hashed, naming each action and where its setting
came from:

```text
Preview with confirmation | 12 files | MyList on (config) | rename: no active rename rules (config) | move: none
```

Each preview row shows the source, the identification, the MyList action and the full destination.
MyList membership in a preview comes from the last time WebAOM saw the file, which can be out of
date, so the action says what will happen in each case:

- `add if absent`
- `listed at last check, add if now absent`, when the last lookup found an entry
- `add if absent, otherwise set storage="NAS"`, when a field flag was given

The summary counts a file that changes both name and directory once:

```text
12 files will move to /library/Anime; 9 will also change name. Up to 12 MyList adds.
```

If the rules leave files where they are, the preview says so directly:
`12 files would stay in ~/Downloads/AnimeBatch`.

After applying, the summary counts what actually happened: added, edited, kept, failed.

With `--apply --format jsonl`, one object per file is written as each file completes:

```json
{"file":"07.mkv","identify":"matched","mylist":"added","rename":"failed","reason":"destination exists"}
```

Each result carries one status per step. The current single `CliFileResult.Status` cannot express
"identified, added, rename failed", so the result model grows per-step fields.

### Unattended use

Nightly jobs pass every action explicitly so a settings change in the GUI does not change the job:

```fish
webaom --config /srv/webaom/config process /srv/incoming --apply --mylist --rename --move --format jsonl
```

`--apply` never prompts. An empty inbox exits 0 with no rows (F22). A retry the next night checks
MyList before writing: an entry added last night shows as `already listed (kept)`, and an entry
whose write had no reply is looked up before anything is sent again. Only the failed filing step is
retried. A file whose MyList step failed stays in the inbox, so the next scan picks it up.

## Long batches

A 500-file batch runs for 30 minutes or more at AniDB's rate limit. At any minute the user needs
to know two things: what WebAOM is doing right now, and what stopping would leave behind.

### Plan, then apply

Every command that changes something runs in two visible phases.

1. **Plan.** Identify every file and check every destination together: collisions between files
   in the batch, case-only renames, occupied paths. If two episodes target the same path, both
   sources are named and the run stops before any MyList write or move, while the rule can still
   be fixed.
2. **Apply.** The switch is announced (`Plan validated. Applying 12 files.`). Files are then
   applied one at a time, each in this order:
   1. Check that what the plan assumed still holds. The source and every companion source are
      unchanged (size and time). For each planned move, the destination is still empty. For a
      case-only rename, the destination is still the same directory entry as the source. A file
      the plan leaves where it is needs no destination check. If anything differs, skip the file
      and report why. Nothing has been sent to AniDB for it yet.
   2. Write to MyList, or find it already satisfied.
   3. Recheck the file, companions and destinations after any MyList request, then move them.
      A change during the wait leaves the files in place. The row preserves the MyList result
      and reports the failed move. The move itself still refuses to overwrite.
   4. Write the result row.

Applying one file at a time means a stopped run leaves a consistent library: finished files are
filed, the rest are untouched in the inbox. A file whose MyList step failed stays in the inbox for
the next run.

### Progress on stderr

On a terminal, stderr has one line that updates in place. It names the phase, the position and
what the current file is waiting on, so a slow disk and a deliberate AniDB pause look different:

```text
Planning 7/12 | ep07.mkv | hashing 64% (2.6/4.0 GB)
Planning 7/12 | ep07.mkv | waiting 3s before next AniDB request
Planning 7/12 | ep07.mkv | querying AniDB
```

Long runs add elapsed time and, once there is enough history, an ETA for the current phase. The
planning ETA excludes MyList writes. When the line is too wide, the path shortens first.

When stderr is not a terminal (a systemd journal, a log file), there are no carriage returns or
countdowns. WebAOM writes plain lines for phase changes, errors and the final summary, plus a count
once a minute: `Planning 187/500, elapsed 12m`.

The run summary always goes to stderr, in every format.

### Results on stdout

Rows stream as soon as each file's outcome is known.

- `jsonl` writes one object per file. Nothing else goes in the stream.
- `table` writes each row when it completes. Short status columns have fixed widths; long source
  and destination paths wrap instead of being cut, because two destinations can differ only in
  their last characters. With stdout redirected, rows are not sized to a terminal width.
- An interactive preview shows every validated destination in full before the prompt.
- `json` stays one array, printed when the run ends, including a run that stops early (see
  [Structured output](#structured-output)).

### Ctrl-C

The first Ctrl-C stops now. Hashing and waits between AniDB requests are interrupted and no new
work starts. A file move in progress finishes so the file is never left half-copied. If a MyList
request was sent and no reply came, that file is reported as `outcome unknown`, and the next run
looks it up before writing again. WebAOM prints `Stopping…`, then what was finished, what is
uncertain and what was not started, with the exact command to run again:

```text
186 identifications cached. No MyList changes or moves started.
Rerun: webaom process ./incoming --apply
```

A new scan can pick up files that arrived since. The rerun command keeps the launcher and
configuration, and omits explicit paths already moved. For list or pipeline input, regenerate
the list of remaining files first.

A second Ctrl-C exits at once. Logging out of AniDB is then best effort; the session expires on
AniDB's side if the logout doesn't get through. stdout can be cut off mid-row, so a `json` array
may be incomplete. The guarantee of valid output covers the first Ctrl-C only. Either way the exit
code is 130.

### AniDB ban

A ban (AniDB reply 555) stops the run with its own exit code, 5. The message says where the run
stopped and what to do next:

```text
AniDB reported a temporary ban. Stopped after 186/500 identifications.
No MyList changes or moves started. Completed identifications are cached.
AniDB gives no expiry; bans last from 15 minutes to several hours.
Pause scheduled runs and wait before running the same command again.
```

During the apply phase the counts are the real step totals.

Exit code 5 lets a scheduler react without parsing text. With systemd, `RestartPreventExitStatus=5`
stops the service from being restarted after a ban. A timer still starts it at the next scheduled
time, which is fine for a nightly job.

A timeout or lost connection gets a different message and exit code 3, because retrying later is
safe. Reply 504 means this version of WebAOM is banned. Its message tells the user to update, and
it exits 4, because waiting won't fix it. Reply 505 (illegal input or access denied) also exits 4:
AniDB gives the same answer to the same request later.

## First run

The path from "I installed it" to a first preview should be three commands: find the CLI, `login`,
`process DIR`. There is no `init` or setup wizard. The preview shows real destinations, and that
tells a new user what the default rules do. It also tells a returning collector whether their own
rules came with them.

### Reaching the CLI

| Package | Command | Change needed |
| --- | --- | --- |
| Windows installer | `webaom-cli` | Add the install directory to `PATH` (jpackage WiX override) |
| macOS app | `/Applications/WebAOM.app/Contents/MacOS/WebAOM` | Document a link: `ln -s /Applications/WebAOM.app/Contents/MacOS/WebAOM /usr/local/bin/webaom` |
| `.deb` | `webaom` | Install `/usr/bin/webaom` pointing at the launcher under `/opt` |
| AppImage | `./WebAOM-<version>-x86_64.AppImage` | None; document it |
| JAR | `java -jar webaom-<version>-lite.jar` | None |

The command is `webaom` wherever possible. On Windows it stays `webaom-cli`, because Windows file
names ignore case and `WebAOM.exe`, the desktop app, sits in the same directory. Hints and rerun
lines use whichever command the user launched (F18).

The README's command-line section opens with this table, using the real release file names, and
then a quick start: `login`, then `process` on a folder with one file in it.

### Running with no arguments

| Launcher | Display available | No display |
| --- | --- | --- |
| Desktop icon, `WebAOM.exe`, the app bundle | Desktop app | n/a |
| `webaom-cli.exe` | CLI help, exit 0 | CLI help, exit 0 |
| JAR, AppImage, `/usr/bin/webaom` | Desktop app | CLI help, exit 0 (F20) |

### `login`

`login` explains what it will do before it asks anything, checks the credentials with AniDB, and
only then saves them:

```text
WebAOM saves your AniDB login in <config path>, shared with the desktop app.
This also turns on "store password" in the desktop app.
The password is obscured, not securely encrypted: anyone who can read that file as you can recover it.
AniDB username [alex]:
AniDB password (hidden):
AniDB UDP API key (optional: encrypts the connection and must match the UDP API Key in your AniDB profile settings; Enter to skip):
Authenticated as alex. Credentials saved.
```

- `login` checks the username, password and key it is about to save, even when
  `WEBAOM_USERNAME` or `WEBAOM_PASSWORD` are set for other commands.
- If AniDB rejects the login, the saved login stays as it was, and the command exits 4.
- If AniDB can't be reached or the user is banned, `login` says `Verification unavailable` and
  keeps the saved login as it was. It exits 3 or 5. `--no-verify` saves without checking, for
  setting up a machine while AniDB is down.
- Scripts store a login without prompts. Each secret comes from its own file, and `-` means stdin,
  which only one of them can use:

  ```fish
  webaom login --username alex --password-file /run/secrets/anidb-password --api-key-file /run/secrets/anidb-key
  printf '%s\n' $password | webaom login --username alex --password-file -
  ```

  Secrets never appear in argv.

### Seeing the rules before the first rename

A fresh config has auto-rename on, a commented example template, and no active rename or move rules. The first
`process` on a terminal stops at the preview, so nobody's files are renamed before they've seen the
destinations. `process --apply` never prompts, on the first run or any other.

Two places name the active rules without making the user read them:

- The `process` header shows `rename: no active rename rules` or `rename: custom (5 lines)`.
- `config show`, next to the config path, with the same wording.

Use `rules edit` to enable the example or restore custom rules before the first `process --apply`.

## Contracts

### Exit codes

| Code | Meaning | 2.6.0 |
| --- | --- | --- |
| 0 | Every file succeeded; also a preview with no failed files, and a run with nothing to do | same, except an empty input was 1 |
| 1 | At least one file failed or is unknown to AniDB, in a preview or an applied run; the rest were processed | same |
| 2 | Usage error: bad flags or values, a named path that doesn't exist, or a prompt was needed with no terminal | same, but also covered 3, 4 and 5 |
| 3 | AniDB unavailable for now: timeout, lost connection, or another WebAOM process holds the AniDB session; try again later | was 2 |
| 4 | Needs the user to fix something: login rejected, credentials missing or unreadable, this WebAOM version banned (504), a request refused as illegal input or access denied (505), config unreadable, database won't open, schema too new, upgrade declined | was 1 or 2 |
| 5 | AniDB ban (555); do not retry soon | was 2 |
| 130 | Cancelled at a prompt or by Ctrl-C | same |

When a run stops early, the code for the reason it stopped (3, 4, 5 or 130) takes precedence over
1. This is the F3 fix. Scripts can tell "fix the command" (2), "try again later" (3), "a person
needs to act" (4) and "stop retrying" (5) apart. The change is breaking and the changelog lists it.

### Structured output

- Every command that prints data takes `--format table|json|jsonl`, including `doctor`,
  `config show`, `config get`, `config keys`, `jobs` and `rules check`.
- `jsonl` writes one object per logical result and nothing else: one per file for file commands,
  one per check for `doctor`, one per key for `config keys`, one per problem for `rules check`
  (`{line, message}`).
- `json` prints one array when the command ends. A run that stops early (ban, lost connection,
  the first Ctrl-C) still prints one valid array, with every completed and `outcome unknown`
  result, before exiting with the code for why it stopped. The reason goes to stderr. A second
  Ctrl-C can cut the output off.
- An empty run prints `[]` for `json` and nothing for `jsonl`.
- Progress and the run summary go to stderr.
- JSON field names are documented. New fields may be added; existing ones are not renamed or
  removed.

### Input

`--files-from FILE` reads one path per line, with `-` meaning stdin. `-0`/`--null` switches to
NUL-separated input. It combines with positional paths on every file command:

```fish
fd -e mkv -0 . ~/anime | webaom process --files-from - -0 --apply
```

An empty list is zero work (F22).

### Credentials

Environment variables `WEBAOM_USERNAME`, `WEBAOM_PASSWORD` and `WEBAOM_API_KEY` override stored
credentials for every command except `login`, which checks and saves the credentials it was given.
`login --password-file` and `--api-key-file` store credentials without a terminal (see
[`login`](#login)).

## `config` keys

`Options` stores values by position, so `config get` and `config set` use one table that maps
names to the option index, type and validation. Only settings that matter without the GUI get
names:

| Key | Option |
| --- | --- |
| `anidb.host`, `anidb.port`, `anidb.local-port`, `anidb.timeout`, `anidb.delay`, `anidb.keep-alive` | connection |
| `hash.crc32`, `hash.md5`, `hash.sha1`, `hash.tth` | hash functions |
| `files.extensions` | wanted extensions |
| `mylist.add`, `mylist.state`, `mylist.watched`, `mylist.source`, `mylist.storage`, `mylist.other` | file options |
| `rename.auto` | auto rename |
| `database.url` | database URL, redacted on `get` |

Credentials are not settable through `config`; they go through `login` and `logout`. GUI-only
settings (font, theme, columns, HTML colours) are left out, and unknown keys are rejected.
`anidb.delay` rejects values under 4 seconds (F10).

## `jobs`

`jobs` reads the shared database. It needs no network and touches no files.

- `jobs list --missing` lists stored jobs whose file no longer exists.
- `jobs show` prints what the GUI's info pane shows: anime, episode, group, hashes, AniDB IDs,
  MyList entry and state, AniDB links. `--format json` gives scripts the full record offline.
- Arguments are job IDs or paths. Paths are matched against the paths stored in the database, not
  the disk, so `jobs show` and `jobs forget` work on a file that `jobs list --missing` reported.

## Plan

1. **Fix 2.6.0.** F1 to F22, each with a test that fails on 2.6.0 and a changelog entry where
   users see a difference. This includes `rules set`, `login --password-file` and
   `--api-key-file` (F5), and the README section on running the CLI from each package as it ships
   today (F21). The order is the group order in [Fixes](#fixes-to-260-behaviour). F1 and F6 to F12
   come first because they change MyList or files the user didn't ask to change. F4 brings the
   plan and apply phases, the progress line, Ctrl-C and ban handling with it.
2. **Contracts.** `--format` on the remaining commands and `--files-from`.
3. **`process`.** Shared mixins pulled out of `rename` and `mylist add`, per-step result status,
   terminal confirmation, the header and summary above. The README quick start that uses
   `process` ships with it.
4. **First run and settings without the GUI.** `webaom` on `PATH` for each package, `login`
   verification and its notice, the rules line in `config show`, `config get/set/keys` and
   `logout`.
5. **`jobs list/show/forget`.**
6. **Later, if wanted.** `identify --fid N` for files AniDB can't match by hash (the GUI's "Set
   fid (force)"), `jobs restore-name`, and a long-running `--watch DIR`. A timer that calls
   `process` covers most of what `--watch` would do, without making the CLI a daemon.

## Open decisions

None. The design was reviewed from the users' side in four rounds: `process`, long batches, a
2.6.0 defect audit, and the first run, followed by a full read of this document.
