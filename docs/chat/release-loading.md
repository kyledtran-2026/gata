# Loading releases

How a release package becomes the release a project's users search. The steps are `LoadPipeline` in `gata-chat-core` (`net.peaxy.gata.chat.core.load`); the folder, the upload and the log are in `gata-chat-onprem` (`net.peaxy.gata.chat.onprem.load`). The package format is [release-format.md](../release-format.md), and where a loaded release is kept is [chat-store.md](chat-store.md).

## How a release arrives

Both ways end in the same steps, and one load runs at a time.

| | Sideload folder | Upload |
|---|---|---|
| How | Copy the `.gata.zip` into `GATA_CHAT_RELEASE_FOLDER` | `POST /api/v1/release-loads` with the file as the body |
| Which packages | The newest of each project, when it is newer than the active release and was never active here | Any release that is not loaded |
| When | Once the file is unchanged between two looks, 30 seconds apart | At once, after the uploads before it |

- **The folder is never changed.** Packages can stay in it. Files are copied to the work directory and loaded from there, so what was verified is what is loaded.
- **File names** have to be the ones GATA-Intake gives. A renamed package is skipped with a warning in the log.
- **A rollback holds.** A package that was active before is not loaded from the folder again.
- **A refused package** is tried again when it was out of the folder for a minute and is put back, when it is uploaded, or after a restart. When the newest package of a project is refused, the next newer one is tried.
- **A server that did not answer** (embedding server, object store) is the only failure that is retried without anyone doing something, after `retry-interval`.

## Steps

| Step | What happens | Failure |
|---|---|---|
| `VERIFY` | Signature against the trusted keys | `SIGNATURE_INVALID`, `UNSIGNED` |
| `VALIDATE` | Format version, channel, every file hash and every count | `PACKAGE_INVALID`, `UNSUPPORTED`, `CHANNEL_REFUSED` |
| `CANARIES` | The local embedding server reproduces the release's canary vectors | `CANARY_FAILED`, `EMBEDDING_REJECTED` |
| `FILES` | Images, source files and page files go to the bucket | `UNAVAILABLE` |
| `STORE` | Records, vectors and indexes go into a Postgres schema of the release's own | `CONFLICT` |
| `EVALUATE` | The evaluation set runs on the new schema and is compared with the release's baseline | Only a warning |
| `ACTIVATE` | The project's row in `catalog.projects` points to the release | |

A load stops at the first failure and takes back what it wrote. The active release answers questions until the switch, and keeps answering when a load fails. A failed canary blocks that release and nothing else. `UNAVAILABLE` can occur at every step that calls a server, and `INTERNAL` is anything unexpected, with the cause in the server log.

**Files** are stored in the bucket as `files/<sha256>`, so releases with the same manual share one copy. `catalog.release_files` says which release uses which file.

**The evaluation** embeds each question once and ranks with gata-core's `Ranking`, as GATA-Intake does, so a lower score means that this install searches differently. A score more than `evaluation-margin` below the baseline is a warning in the log and in the load's `evaluation`.

## Previous releases

After a switch, the project keeps `keep-previous` releases besides the active one: the one a rollback returns to, then the newest. Older ones are removed with their schema and the files no other release uses. The smallest value is 1, and the application does not start with less. A release of 15,000 chunks takes about 0.9 GB.

## Endpoints

All are for administrators (`ADMIN`) and answer errors as RFC 9457 problem details.

| Endpoint | Does |
|---|---|
| `POST /api/v1/release-loads` | Receives a package, checks that it is one, and answers 202 with the load to follow in `Location` |
| `GET /api/v1/release-loads?limit=50` | Loads, newest first: step, failure, evaluation |
| `GET /api/v1/release-loads/{id}` | One load |
| `GET /api/v1/releases` | Loaded releases by project, with the active and the previous one |
| `POST /api/v1/projects/{projectId}/rollback` | Returns to the previous release; 409 when there is none |
| `POST /api/v1/releases/{releaseId}/activate` | Switches to any loaded release |
| `DELETE /api/v1/releases/{releaseId}` | Removes a release; 409 when it is active or a load is running |

GATA-CHAT has no source of identity, so these endpoints answer only with `GATA_CHAT_LOCAL_ADMIN=true`, a development setting. It opens them to calls from the same machine: the address is a loopback address, the host is `localhost`, no proxy passed the call on, and a browser's `Origin` is local too. In the container no call comes from the same machine, so the folder is the way in there. `compose.yaml` mounts `GATA_CHAT_RELEASE_FOLDER`, or `deploy/releases` when it is not set, read-only at `/opt/gata-chat/releases`.

```
curl -H "Content-Type: application/zip" --data-binary @acme-manuals-r2.gata.zip http://localhost:8918/api/v1/release-loads
```

## Log and restarts

`catalog.release_loads` has a row for each attempt, and keeps it when the release is removed. When the application stops during a load, the next start marks the load `INTERRUPTED`, removes the release it had stored but not activated, and empties the work directory of packages. A package in the folder is then loaded again; an upload has to be repeated.

## Settings

`gata.chat.loading.*` in `application.yaml`:

| Setting | Default | Meaning |
|---|---|---|
| `folder` (`GATA_CHAT_RELEASE_FOLDER`) | empty | Folder to search; empty turns the search off |
| `scan-interval` | 30s | Time between two looks |
| `retry-interval` | 5m | Wait after a server did not answer |
| `work-dir` (`GATA_CHAT_LOADING_WORK_DIR`) | `gata-chat-loading` in the temporary folder | Needs room for one package and the waiting uploads; never the release folder |
| `trusted-keys` (`GATA_CHAT_TRUSTED_KEYS`) | empty | Public key PEM files, separated by commas. Without one, every release is refused |
| `require-signature` (`GATA_CHAT_REQUIRE_SIGNATURE`) | true | `false` also loads unsigned releases; development only |
| `channels` (`GATA_CHAT_CHANNELS`) | PRODUCTION | Channels this install accepts |
| `evaluation-margin` | 0.05 | Drop below the baseline that is no warning |
| `keep-previous` (`GATA_CHAT_KEEP_PREVIOUS`) | 1 | Releases kept besides the active one, at least 1 |

## Tests

- `LoadPipelineTest` runs every step with gata-core's real checks, and stand-ins for the store, the bucket and the embedding server.
- `LoadingPropertiesTest` checks the defaults and that wrong settings stop the start.
- `ReleaseLoadingTest` (`integration` profile) runs the folder, the uploads, the endpoints and a restart on Postgres and MinIO, in the database and bucket `gata-chat-test`. Its embedding server is a stand-in.
