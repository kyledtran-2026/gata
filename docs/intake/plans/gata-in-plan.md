# gata-in: implementation plan

One Python command-line tool, `gata-in`, replaces the paired `.sh` and `.ps1` scripts in `scripts/intake/` and `gata_upload.py`. It runs the same way on Windows 11 and Ubuntu 24.04. Every action is a subcommand (`gata-in runs retrigger <id> --wait`). Running `gata-in` with no arguments opens a two-level menu: pick an area, then an action. The menu is built from the same command registry and prints the matching command line before it runs, so anything done in the menu can be scripted or pasted into the runbook.

Each stage works and passes its tests on its own. Stage 2 is the checkpoint against a live GATA-IN before the remaining scripts are ported.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Dependencies | Standard library only | Same rule as `gata_upload.py`: it runs on a fresh Python with nothing to install, including offline machines. The menu uses numbered prompts and tables use a small formatter, so there is no need for `rich` or `questionary` |
| Python | 3.11 or later | `tomllib` for the config file |
| HTTP | `http.client`, one connection per request | Already in `gata_upload.py`; it streams multipart uploads with a fixed Content-Length |
| Location | `scripts/gata-in/`, package `gata_in`, launcher `scripts/gata-in.py` | `python scripts/gata-in.py …` works with no install. `pipx install -e scripts/gata-in` puts `gata-in` on the PATH. The name leaves room for a GATA-CHAT tool beside it |
| Server URL | `GATA_BASE_URL` | One name for every command |
| API key | `GATA_API_KEY`; no built-in default | The `local` profile in the example config sets the development key, so a missing key is never silently `change-me` against another server |
| Config file | TOML profiles | See "Configuration" |
| Out of scope | `scripts/intake/release-schemas.py`, `claude/scripts/baseline-runs.sql`, `claude/phase3/build.*` | Build and SQL tools, not GATA-IN API clients |

## Commands

| Area | Action | Replaces | API |
|---|---|---|---|
| `documents` | `upload` | `gata_upload.py` and the upload wrapper scripts | customers, projects, `POST …/documents` |
| `runs` | `status` | (runbook curl) | `GET /runs/{id}` |
| | `retrigger` | `retrigger-run.ps1` | `POST /runs/{id}/retrigger` |
| | `refresh` | `refresh-runs.sh/.ps1` | `POST /runs/{id}/refresh` |
| `pipeline` | `watch` | `watch-pipeline.sh/.ps1` | `/pipeline/summary`, `/pipeline/active` |
| | `fill-gaps` | `fill-gaps.sh/.ps1` | `POST /projects/{id}/refresh?onlyGaps=true` |
| `questions` | `preview` | `preview-questions.sh/.ps1` | `/question-preview/sample`, `/chunks/{id}/question-preview` |
| | `sample` | none | `GET /projects/{id}/questions/sample` |
| | `export` | none | `GET /documents/{id}/questions/summary`, `GET /documents/{id}/questions` |
| `search` | `evaluate` | `evaluate-search.sh/.ps1` | `POST /search/evaluate` |
| `llm` | `replay` | `replay-llm-failures.ps1` | `/llm-failures`, target `/chat/completions` |
| `keys` | `new-api-key` | `new-api-key.sh/.ps1` | none |
| | `new-release-key` | `new-release-key.sh/.ps1` | none (openssl) |
| `config` | `show` | none | none |

Options keep the names the bash scripts use (`--project-id`, `--from-step`, `--mode`, `--wait`, `--timeout-minutes`, `--once`, `--interval-seconds`). `--project` also accepts `Customer/Project` by name, resolved through the customers API the way `upload` finds them.

## Configuration

Each setting is resolved in this order, highest first:

1. Command-line flag (`--base-url`, `--api-key`, `--profile`)
2. Environment variable (`GATA_BASE_URL`, `GATA_API_KEY`, `GATA_PROFILE`)
3. The selected profile in the config file
4. Built-in defaults (`http://localhost:8908`, profile `local`)

The config file is the first that exists of: the file `GATA_IN_CONFIG` names (an error if it is missing), `scripts/gata-in.toml` in the checkout, and `%APPDATA%\gata\gata-in.toml` on Windows or `~/.config/gata/gata-in.toml` elsewhere. `scripts/gata-in.toml` is found by the launcher and by an editable install alike; it is listed in `.gitignore`, and the committed example is `scripts/gata-in/gata-in.example.toml`:

```toml
default-profile = "local"

[profiles.local]
base-url = "http://localhost:8908"
api-key = "change-me"

[profiles.govcloud]
base-url = "https://gata-in.example.gov"
# api-key left out: set GATA_API_KEY in the shell instead

# Named upload sets for `gata-in documents upload --set peterbilt`
[uploads.peterbilt]
customer = "Peterbilt Trucks"
customer-descr = "Peterbilt Motors Company"
project = "Service Manuals"
files = ["D:/Peaxy/Peterbilt/manuals/*.pdf"]

[uploads.peterbilt-test]
customer = "Peterbilt Trucks"
project = "Service Manuals"
files = ["D:/Peaxy/Peterbilt/manuals/model-579-service-manual.pdf", "D:/Peaxy/Peterbilt/manuals/model-389-service-manual.pdf"]
```

`deploy/.env` is not read: it holds key hashes (`GATA_API_KEYS=sha256:…`), not keys. `gata-in config show` prints each resolved value and where it came from, with the key masked.

## Package layout

```
scripts/gata-in.py                   launcher: adds gata-in to sys.path, calls gata_in.main
scripts/gata-in/
  pyproject.toml                     console script gata-in = gata_in.main:main
  gata-in.example.toml
  gata_in/
    main.py                          argparse from the registry; no arguments opens the menu
    registry.py                      Area, Arg, Command, Context; the one list both entry points read
    config.py                        Settings record, resolution order above, profile and upload-set lookup
    client.py                        GataClient, ApiError (ProblemDetail), streamed upload
    poll.py                          wait_for_runs: deadline, interval, finished/failed rule, per-run callback
    output.py                        table(), paint(), durations, Windows VT mode and UTF-8 stdout
    menu.py                          two-level menu, argument prompts, project and run pickers
    commands/
      documents.py  runs.py  pipeline.py  questions.py  search.py  llm.py  keys.py  config.py
  tests/                             unittest, a fake GATA-IN on http.server in a thread
```

## Stage 1: base (done)

- `config.py`, `client.py`, `output.py`, `registry.py` (with `Context`, which makes the client on first use so `keys` and `config` need no API key), `main.py`, `commands/config.py`.
- `gata-in config show --check` calls `GET /api/v1/customers` with the resolved URL and key, to confirm both before running anything else.
- `client.py` brings `GataClient` and `ApiError` over from `gata_upload.py`. Every error prints `<status> <title>: <detail>` from the ProblemDetail, and the raw body when it is not JSON.
- `output.py`: column widths from content, numbers right-aligned (as in `watch-pipeline.sh`); color only on a terminal; on Windows, enable VT processing and switch stdout to UTF-8 so document names print correctly.
- Exit codes: 0 success, 1 a failed operation, 2 a usage or configuration error, 130 interrupted.
- Tests (37, `python -m unittest` in `scripts/gata-in`, passing on 3.11 and 3.13): resolution order (flag beats environment beats profile beats default), config file lookup order, unknown profile and misspelled keys refused, missing key message, ProblemDetail and non-JSON error text, refused connection, streamed upload, the table formatter, `config show` and `--check` against the fake server.
- Done when `python scripts/gata-in.py config show` and `gata-in --help` work on Windows and Ubuntu.

## Stage 2: polling and runs (built; checkpoint pending)

- `poll.py`: `wait_for_runs(client, runs, interval, timeout_minutes, on_finished, show_steps)`. A run is finished when `stepStatus` is `FAILED`, or it completed (`completeness` set to `COMPLETE` or `COMPLETE_WITH_GAPS`, or step 1000 DONE). Refresh and retrigger clear `completed_at` in the statement that requeues the run, so a run never looks finished from before the request. Prints a line only when a run's step or status changes.
  - An unreachable server (a restart during a long refresh) is reported once and the wait goes on until the deadline; an API error for one run (404) ends that run as failed and the others continue. The deadline raises `WaitTimedOut`, naming the runs still going on the server.
- `runs status <id…> [--json]`: file, version and run number, current step and status, error, completeness, and a table of step results (items ok/total, failed, skipped, coverage, error).
- `runs retrigger <id…> [--wait]` and `runs refresh <id…> --from-step N [--mode FAILED|STALE|ALL] [--wait]` (`--timeout-minutes` 120, `--interval-seconds` 10). `--from-step` is required; `--mode` defaults to FAILED, which makes the fewest model calls. A refused run (409, 404, 400) is reported with the server's detail and the others go on. Each finished run prints one line: FAILED with step and error, or its completeness with the steps that have gaps.
- `pipeline fill-gaps --project ID|Customer/Project --step N [--wait]` (`--project-id` is an alias; `--timeout-minutes` 240, `--interval-seconds` 15). Lists the refreshed documents, and skipped documents except the expected "no gap to fill" and "no result for step" reasons. With `--wait`, prints each run's completeness and its new result and coverage for the step, then a count of filled, still with a gap, and failed. Step changes are printed for up to 10 runs.
- Run and project ids are checked as UUIDs by argparse, so a typo is a usage error before any request.
- Exit code 1 when any run was refused or failed, or the wait timed out.
- Tests (54 in all, under a second): the wait loop on a scripted client (finish order, step-change-only output, timeout, unreachable server waited out, 404 ends one run), and each command against the fake server (status table, retrigger with wait, a 409 among several ids, refresh query and a failed run, fill-gaps skip filtering, per-run results and summary, project by name, unknown names). The tests ignore `scripts/gata-in.toml` and the user's config file.
- Done when, on a real project, `gata-in runs retrigger … --wait` and `gata-in pipeline fill-gaps … --wait` print the same outcomes as `retrigger-run.ps1` and `fill-gaps.ps1`. Kyle runs this on Windows before stage 3 starts.

## Stage 3: remaining ports (built; comparison pending)

- `pipeline watch [--project] [--once] [--interval-seconds 5]`: summary line, per-step table, active attempts table, expired leases in red, and a "completed with gaps" line pointing at `fill-gaps`. The screen is cleared with ANSI codes, and only on a terminal, so `--once` or redirected output stays a plain log. `render_watch` is a pure function of the two responses.
- `documents upload`: `--set NAME`, `--customer`, `--customer-descr`, `--project`, `--project-descr`, `--files PATH…` (repeatable, and several values after one flag, since bash expands `*.pdf`), `--list`, `--recursive`, `--increment-run`, `--dry-run`. A set gives defaults for every option except `--dry-run`; options on the command line override it, and unknown keys in a set are refused. Globs are expanded in Python. Files are resolved before any customer or project is created, and a path that matches nothing stops the command before the first request. Directory expansion takes every type in `gata_doctypes` (pdf, images, Office and OpenDocument, rtf, epub, html, md, txt, csv, tsv, xlsx, xls).
- `questions preview --project … [--per-kind 6] [--profile-id] [--per-chunk] [--out question-review.md]`: the same Markdown review file as `preview-questions.sh`, from `render_review`; a failed chunk is reported in the file and the others continue. 900 s per preview.
- `search evaluate --set FILE [--out-dir evaluations] [--name]`: posts the YAML as is and writes `<date>-<name>.json` and `.md`; `render_report` is the renderer from `evaluate-search.sh`, moved line for line. 3600 s timeout.
- `llm replay --run ID | --project …  --server URL [--model] [--target-api-key] [--step] [--kind] [--limit 50] [--timeout-seconds 600] [--save-to DIR]`: fetches each recorded request as bytes and sends them to `<server>/chat/completions` unchanged (only `model` is replaced, by GATA). The target gets no `X-API-Key`, only `Authorization: Bearer` from `--target-api-key` or `GATA_TARGET_API_KEY`. Results `OK`, `TRUNCATED`, `INVALID_JSON`, `MISSING_FIELDS`, `EMPTY`, `HTTP <status>`, `TIMEOUT`, `ERROR <reason>`; an unreachable target is a result, not a crash.
- `keys new-api-key`: `gpk_` + 32 random bytes, base64url without padding; prints the key and `sha256:<hex>`.
- `keys new-release-key [--name release-signing] [--dir deploy/keys]`: openssl (on the PATH, else Git for Windows' copy) makes the Ed25519 pair; the key id is the first 16 hex characters of the SHA-256 of the DER public key, read from openssl's stdout as bytes. The private key file is created and restricted (`icacls` on Windows, mode 600 elsewhere) before openssl writes it, existing files are never overwritten, and a failure removes half-made files.
- Tests (82 in all): watch, review and evaluation renderers on fixture JSON; each command against the fake server (upload create/dry-run/missing files, watch with a project filter, preview file, evaluate posting YAML and writing both files, replay forwarding bytes unchanged without the GATA key and saving request and response); upload file collection and set merging; replay classification; the key hash against `printf '%s' gpk_test | sha256sum`; a release key pair and the refusal to overwrite.
- Done when each command produces the same output as the script it replaces on the same server state.

## Stage 4: menu (built; Windows check pending)

- `gata-in` with no arguments opens the menu; `gata-in <area>` opens it at that area. Both need a terminal on stdin and stdout; without one (a pipe, a scheduled task) the help is printed instead, so nothing waits on a prompt nobody can answer. Connection options given at start (`--profile`, `--base-url`, `--no-color`) apply to every command run from the menu.
- Areas, then the area's actions, by number or name; then one prompt per argument, built from its `Arg`:
  - required values are asked until given; optional ones show their default or `[skip]` and take Enter, which leaves the option off the command line;
  - choices (`--mode`) are listed by number; flags are y/N; several values (`--files`, run ids) are one per line, ending with an empty line;
  - each value goes through the argument's own type check as it is typed, so a bad UUID or number is asked again on the spot.
- Pickers, each falling back to typing when the server cannot be reached or lists nothing:
  - `project`: the customers (skipped when there is one), then that customer's projects; the result is `Customer/Project` by name, or the id when the customer name has a `/`. An optional project (`pipeline watch`) first asks whether to limit to one.
  - `run`: the newest run of each document from `GET /pipeline/runs?latest=true&limit=30`; `runs retrigger` lists only FAILED runs. Several can be picked as `1,3` or `2-5`; `t` types ids instead.
- Before a command runs, the menu prints its command line (`$ gata-in --profile local runs retrigger 0193… --wait`), with values quoted so PowerShell and bash read them the same. The API key is never printed. The command runs with the same argparse parse the command line uses, and the menu shows its exit code and waits for Enter.
- `q` goes back a level and leaves at the top; Ctrl-C or end of input in a prompt cancels the command and returns to the area's actions; Ctrl-C while a command runs (watch, `--wait`) stops it and returns to the menu, saying that requested runs keep going on the server.
- Tests (97 in all): scripted answers give the expected argv for refresh (typed ids with a bad one re-asked, a choice, defaults left off), retrigger (failed runs picked by range), fill-gaps (project picked by name), watch (optional project skipped), upload (several files, a quoted path); the server being down falls back to typing; a full pass prints the command line with the start options and runs the command; Ctrl-C cancels; end of input leaves; starting in an area; a real 409 shows exit 1; a command added to the registry appears and runs with its typed value; every argument has help text for its prompt.
- Done when every action can be reached and run from the menu on Windows Terminal and an Ubuntu shell.

## Stage 5: cut-over and docs (done)

- `questions sample` and `questions export` read stored questions as evaluation sets or JSON; `claude/question-export-plan.md` (its stage 5) has their options and behavior. They brought `Response.headers` and `GataClient.get_as` (a non-JSON answer and its headers, for the `Gata-Next-Cursor` of a YAML page), `int_between`, `whole_number` and `slug` in `commands/common.py`, replies with headers in `tests/fake_gata.py`, and menu choices typed in any case. The suite is 116 tests.
- The `.sh`/`.ps1` scripts and `gata_upload.py` are removed from `scripts/intake/`; `release-schemas.py` stays there. The tool's sources are in the project under `scripts/gata-in.py` and `scripts/gata-in/`.
- `claude/dev-runbook.md` section 15 covers installing, settings, the menu, one command per action, exit codes and the tests. The curl examples stay: they document the API itself. Sections 2, 6, 7, 10 and 14 point to the matching `gata-in` commands, and the runbook's example customer and project are Peterbilt Trucks / Service Manuals.
- Docs that named a removed script name the command instead: `claude/questions.md`, `claude/step-outcomes.md`, `claude/step-outcomes-plan.md`, `claude/metrics.md`, `claude/chunk-quality.md`, `claude/chunking.md`, `claude/modules.md`, `claude/release-operations.md`, `claude/key-management-plan.md`, and the usage comment of `claude/scripts/baseline-runs.sql`.
- `.gitignore` gets `/scripts/gata-in.toml`.
