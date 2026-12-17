# GATA-CHAT release store

Where GATA-CHAT keeps loaded releases and how a question searches them. The interface is `ReleaseStore` in `gata-chat-core` (`net.peaxy.gata.chat.core.store`); the Postgres implementation is `PostgresReleaseStore` in `gata-chat-onprem`.

## Layout

Everything is in one database, `gata-chat`.

| Schema | Holds | Managed by |
|---|---|---|
| `catalog` | `projects` (with the active and previous release), `releases`, `release_files` (which release uses which file in the bucket) and `release_loads` (the log of loads) | Flyway, `db/migration/` |
| `rel_<project>_r<sequence>`, one per loaded release | Documents, sections, chunks, questions, vectors, images and their indexes | The store, from the template in `db/release/` |

- **A search reads one release.** Its tables and indexes hold nothing else, so there is no release filter, which an HNSW index could not use.
- **Switching** updates the project's row in `catalog.projects`. A question takes the active release once and uses it to the end, so it never mixes two releases.
- **Rollback** points the project back to its previous release. A second rollback is refused; activating a release by id is always possible.
- **Removing** a release drops its schema. The active release cannot be removed.
- **Schema names** go into SQL as text, so `SchemaName` accepts only `rel_` with lowercase letters, digits and underscores, and the catalog checks the same form.

## Loading

`ReleaseStore.load` takes a package that has been verified, validated and canary-checked, as [release-loading.md](release-loading.md) describes. It writes the catalog row, the tables and the indexes in one transaction, so a failed or interrupted load leaves nothing to clean up, and the active release keeps serving. A second load of the same project is refused while one runs.

Tables are filled with binary COPY and indexed afterwards. A release schema is never migrated: `ReleaseLayout.VERSION` is recorded with each release, and a release of another layout has to be loaded again from its package.

## Search

The three candidate lists use GATA-Intake's queries, index types and settings, because the evaluation scores in a release only hold for the same search.

| List | Index |
|---|---|
| Content vectors | HNSW on `halfvec`, cosine, m 16, ef_construction 64 |
| Question vectors, each chunk once | The same, in its own table |
| Keywords | GIN on the English full text of header and text; trigram GIN on the text for part numbers and codes |

Vectors are stored as `halfvec`, the float16 the package holds, so nothing is lost.

Measured on a development machine with generated data (15,000 chunks, 150,000 questions, 1024 dimensions), one search at a time:

| | Median | 95th percentile |
|---|---|---|
| Content vectors, 30 chunks | 2.8 ms | 3.2 ms |
| Question vectors, 30 chunks | 7.9 ms | 8.9 ms |
| Keywords | 3.4 ms | 5.3 ms |
| Part number | 1.2 ms | 1.7 ms |
| One word that is in most chunks | 77 ms | 80 ms |

The last row is slow because every matching chunk is ranked. Loading took 74 s, 70 of them for the indexes; the release takes about 0.9 GB.

## Settings

`gata.chat.store.*` in `application.yaml`:

| Setting | Default | Meaning |
|---|---|---|
| `ef-search` | 100 | HNSW candidates per vector search: higher finds more, takes longer |
| `question-overfetch` | 5 | Question rows read per chunk asked for |
| `index-build-memory` (`GATA_CHAT_INDEX_BUILD_MEMORY`) | 512MB | Memory for building one index |
| `index-build-workers` (`GATA_CHAT_INDEX_BUILD_WORKERS`) | 0 | Extra processes per index build. In a container, Postgres then needs `shm_size` above `index-build-memory` |

## Tests

`ReleaseStoreContract` in `gata-chat-core`'s tests states what every store does, with the packages of `SampleRelease`, which gata-core's validator accepts. A store implementation extends it. `PostgresReleaseStoreTest` runs it with the `integration` profile in a database of its own, `gata-chat-test`, which it creates.
