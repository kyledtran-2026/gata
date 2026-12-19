# GATA modules

GATA is one Maven multi-module build in one repository: a framework-free `gata-core` library, the `gata-intake` application (GATA-IN), and GATA-CHAT as a framework-free `gata-chat-core` library with one application per deployment, starting with `gata-chat-onprem`. All are under the root package `net.peaxy.gata`.

## Layout

```
gata/                          parent POM (packaging pom)        net.peaxy.gata:gata-parent
├── .mvn/                      Maven wrapper; anchors maven.multiModuleProjectDirectory at the root
├── deploy/                    compose.yaml, .env, models/, mineru/: the environment of every module
├── scripts/                   gata-in.py and gata-in/: the GATA-IN command-line tool (Python); intake/release-schemas.py
├── gata-core/                 plain jar: the contract            net.peaxy.gata:gata-core     package net.peaxy.gata.core
├── gata-intake/               Spring Boot application (GATA-IN)  net.peaxy.gata:gata-intake   package net.peaxy.gata.intake
├── gata-chat-core/            plain jar: shared GATA-CHAT       net.peaxy.gata:gata-chat-core    package net.peaxy.gata.chat.core
└── gata-chat-onprem/          Spring Boot application           net.peaxy.gata:gata-chat-onprem  package net.peaxy.gata.chat.onprem
```

- **One root package per module.** No class lives directly in `net.peaxy.gata`. A module's root package names it in stack traces, log categories and ArchUnit rules, and is its JPMS name if GATA adds `module-info.java`.
- **No split packages.** A package lives in exactly one module.
- **Dependencies point one way:** intake → core, and chat-onprem → chat-core → core. Chat never depends on intake.

## gata-core

Code is in core when it **defines the contract** between GATA-IN and GATA-CHAT, or when a second consumer needs it **and must behave identically**. Everything else stays in its application until a second one needs it.

| Package | Contents | Why it is shared |
|---|---|---|
| `net.peaxy.gata.core.util` | `Hashes`, `UuidV7`, `Durations` | Fingerprints and ids that appear in releases; elapsed times written the same way in `OpenAiCompatibleClient` errors and worker failure messages |
| `net.peaxy.gata.core.llm` | `OpenAiCompatibleClient`, `LlmException`, `LlmCall` | The same HTTP behavior, retries and error classes against vLLM or llama-server; a failure carries the call as sent, so either application can record it |
| `net.peaxy.gata.core.embedding` | `EmbeddingSpec`, `QuerySpec`, `Vectors`, `Canary`, `CanaryResult`, `EmbeddingClient` | Query vectors must be made the way the stored document vectors were, and GATA-CHAT runs the same canary check when it loads a release |
| `net.peaxy.gata.core.search` | `Rrf`, `Ranking`, `Ranked`, `SearchMode`, `QueryCodes` | Evaluation scores from GATA-IN only hold if GATA-CHAT ranks the same way |
| `net.peaxy.gata.core.release` | Release records (`ReleaseManifest`, `ChunkRecord`, ...), `ReleaseJson`, `VectorCodec`, `PackageWriter`/`ReleaseWriter`, `PackageReader`/`ReleasePackage`, `ReleaseValidator`, `ManifestSigner`/`ManifestVerifier`/`SigningKeys`, `EmbedText`, `ReleaseException`; JSON Schemas under `resources/.../release/schema/` | The release format ([release-format.md](release-format.md)): GATA-IN writes packages, GATA-CHAT reads, verifies and validates them with the same code |
| `net.peaxy.gata.core.release.feedback` | `FeedbackRecord`, `FeedbackManifest`, `FeedbackWriter`, `FeedbackBundle`, `FeedbackValidator` | GATA-CHAT writes feedback bundles, GATA-IN imports them |
| `net.peaxy.gata.core.release.source` | `ReleaseSource`, `DirectoryReleaseSource`, `HttpReleaseSource`, `FeedbackSender`, `SyncSettings`, `SyncFailure` | How a GATA-CHAT install gets releases (sideloaded folder or the sync API) and sends feedback, with the JDK HTTP client |

**Dependencies:** Jackson 3 (`tools.jackson.core:jackson-databind`, which brings `com.fasterxml.jackson.annotation`), `slf4j-api`, `jspecify`. Nothing else: no Spring, JPA, Flyway, Lombok or AWS SDK, so every GATA-CHAT flavor can use it. A dependency added to core is a dependency of every application.

**Configuration** stays in the applications. Core takes plain settings records (`OpenAiCompatibleClient.Settings`, `EmbeddingClient.Settings`); each application binds its own `@ConfigurationProperties` and creates the beans in its `@Configuration` classes. Core has no Spring components and is outside intake's component scan.

**Key choices.**
- `EmbeddingClient` is built from an `EmbeddingSpec`, not from loose settings: the document template, dimension and normalization are exactly what the fingerprint covers. GATA-IN builds it from the configured model's spec (`EmbeddingConfig`), GATA-CHAT from the spec a release carries. `EmbeddingClient.Settings` holds only how vectors are requested: connection, served model name, batch size.
- `Ranking.rank` takes candidate lists, not a store, and returns ids with ranks and scores. GATA-IN's retrievals read pgvector and Postgres full text; a GATA-CHAT flavor reads its own store; both rank in core. Each application attaches its own detail rows (`SearchHit` in intake).
- `QueryCodes` finds codes in a query; how a store matches them is the store's business (`ChunkSearchRepository.likePattern` builds GATA-IN's `ILIKE` patterns).
- `Canary.input(EmbeddingSpec, QuerySpec)` takes the spec and the canary query format, not the intake `EmbeddingSpace` entity.
- Release records check themselves in their constructors; `ReleaseValidator` checks what spans records (references, counts, hashes, order, vectors). `ReleaseJson` is the format's own mapper, so Spring's Jackson settings cannot change it.
- Every load starts from a local package file: a `ReleaseSource` only delivers a file whose SHA-256 matches what it offered, and loading does not depend on where the file came from.
- `ReferenceLoaderTest` is a GATA-CHAT reduced to its essentials: it takes a release from a sideload folder, verifies, validates and loads it into memory, answers queries by brute-force cosine plus keywords, and scores the evaluation set against the manifest's baseline, using the package alone. It is the starting point of GATA-CHAT's loader; a flavor ranks with core's `Ranking` on its own store.

## gata-intake

Everything else: the worker and step handlers, MinerU, the authored-document converters, extraction and question profiles, the table work, chunking, embedding-space registration, activation and HNSW indexes, `ChunkSearchRepository`, `SearchService` (validation, retrieval, instruction groups), evaluation, tenants, security, status APIs, `AppVersion`, Flyway migrations, `application.yaml`, and the profile resources. `EmbeddingService` is intake's injection point for embeddings: it delegates to the `EmbeddingClient` bean and adds the project instruction lookup (`querySpec`).

Releases are in `net.peaxy.gata.intake.release` (selection, build, administration API), `net.peaxy.gata.intake.feedback` (bundle import, summaries) and `net.peaxy.gata.intake.sync` (sync keys, the sync API and its own security filter chain).

`ModuleBoundaryTest` (ArchUnit, plain library in ordinary JUnit tests) checks that every class is under `net.peaxy.gata.core..` or `net.peaxy.gata.intake..` and that core depends only on the JDK, Jackson, SLF4J and jspecify. The core POM enforces the second rule as well: a core class that imports Spring does not compile.

## gata-chat-core

What every GATA-CHAT deployment shares. It is a plain library with the dependencies of `gata-core` and no others, so the tablet can use it; each application creates its classes as beans. `ModuleBoundaryTest` in the module checks this.

| Package | Contents |
|---|---|
| `net.peaxy.gata.chat.core.error` | `ChatException`: sealed over the categories a caller can act on (invalid request, not signed in, forbidden, not found, conflict, unavailable). A feature extends the category its failure belongs to |
| `net.peaxy.gata.chat.core.files` | `FileStore`: the image and source files of loaded releases, behind an interface each flavor implements |
| `net.peaxy.gata.chat.core.load` | `LoadPipeline`: the steps from a package file to the active release. See [release-loading.md](chat/release-loading.md) |
| `net.peaxy.gata.chat.core.model` | `ModelServer`, `ModelServerCheck`: whether the chat and embedding servers serve the configured models |
| `net.peaxy.gata.chat.core.store` | `ReleaseStore`, `ReleaseIndex`: loading, switching and searching releases, behind an interface each flavor implements on its own database. See [chat-store.md](chat/chat-store.md) |

Its tests are also built as a `test-jar`, so a module with a store runs `ReleaseStoreContract` on it.

## gata-chat-onprem

The Spring Boot application for one machine: port 8918 (`GATA_CHAT_PORT`), and a debugger on 8919 with `mvn spring-boot:run` or in the `peaxy-gata-chat` container, from this machine only.

- **Access.** Every endpoint carries `@Access` with its audience: `PUBLIC` (with a reason), `USER` or `ADMIN`. `AccessRuleTest` fails the build when one is missing, and `AccessInterceptor` refuses such an endpoint at runtime. There is no source of identity, so only `PUBLIC` endpoints answer. For development, `GATA_CHAT_LOCAL_ADMIN=true` opens the `ADMIN` endpoints to calls from the same machine. Paths outside `/api/` are closed unless `SecurityConfig` lists them.
- **Errors** are RFC 9457 problem details; `ApiExceptionHandler` maps the `ChatException` categories with one exhaustive switch.
- **Storage.** Its own database and bucket, both named `gata-chat` (`GATA_CHAT_DB`, `GATA_CHAT_BUCKET`), on the servers of `deploy/compose.yaml`. With `GATA_CHAT_DEV_SETUP=true` it creates them when missing. Migrations run only in the configured database, so a wrong setting cannot touch GATA-IN's.
- **Releases** are loaded into one Postgres schema each, named by the `catalog` schema: [chat-store.md](chat/chat-store.md). They arrive by folder or upload: [release-loading.md](chat/release-loading.md).
- **Model servers** are checked at startup; `GATA_CHAT_LLM_STARTUP_CHECK` (or `LLM_STARTUP_CHECK`) is `OFF`, `WARN` or `FAIL`.
- **API description** at `/v3/api-docs` and `/swagger-ui.html` when `GATA_API_DOCS_ENABLED=true`; each operation shows its access rule.

Its `ModuleBoundaryTest` fails when `gata-intake` is on the classpath.

## Build

- **Parent POM** `net.peaxy.gata:gata-parent` inherits `spring-boot-starter-parent` for dependency and plugin management. It holds every third-party version in `<dependencyManagement>` and has no `<dependencies>` of its own, so nothing leaks into core. Modules declare dependencies without versions.
- **Version** is `${revision}`, default `0.0.1-SNAPSHOT`. The build scripts set it with `-Drevision=<build>`. The `flatten-maven-plugin` (`resolveCiFriendliesOnly`) writes `.flattened-pom.xml` with the real version, and that is what `install` and `deploy` publish, so a published `gata-core` names a version GATA-CHAT can resolve. `.flattened-pom.xml` is a build output and belongs in `.gitignore`.
- **Annotation processors** (Lombok, the configuration processor) take their versions from dependency management (`annotationProcessorPathsUseDepMgmt`).
- **Tests.** `mvn test` runs the unit tests of every module. Tests tagged `integration` need Postgres, MinIO and the model servers, and are excluded by default (`excludedTestGroups`). The `integration` profile runs only those, from the repository root:
  ```powershell
  mvn test -pl gata-intake -am -Pintegration
  ```
  `-am` builds `gata-core` in the same reactor; without it Maven looks for core in the local repository.
- **Image.** `build.ps1` / `build.sh` run `mvn clean package -pl gata-intake -am -Drevision=<BUILD>` and build `peaxy/gata-intake:<BUILD>` from the root `Dockerfile`, passing `gata-intake/target/<jar>` as `JAR_FILE`. `build-chat.ps1` / `build-chat.sh` do the same for `gata-chat-onprem`: image `peaxy/gata-chat-onprem:<BUILD>`, from `gata-chat-onprem/Dockerfile`.

## Runtime paths

`deploy/` is at the repository root: Postgres, MinIO and MinerU are the environment of the whole system, and GATA-CHAT's development setup uses the same `compose.yaml`. The application resolves `deploy/.env`, `deploy/compose.yaml` and `deploy/models` relative to its working directory, so every launch uses the root:

| Launch | Working directory |
|---|---|
| IntelliJ run configuration (`GataIntakeApplication`, module `gata-intake`) | `$PROJECT_DIR$` |
| IntelliJ JUnit template | `$PROJECT_DIR$` |
| IntelliJ run configuration (`GataChatOnpremApplication`, module `gata-chat-onprem`) | `$PROJECT_DIR$` |
| `mvn -pl gata-intake spring-boot:run` | `${maven.multiModuleProjectDirectory}`, set in the `spring-boot-maven-plugin` |
| `mvn ... -Pintegration` | `${maven.multiModuleProjectDirectory}`, set for Surefire by the profile |
| Unit tests | the module; they do not read `deploy/` |
| The jar | the root: `java -jar gata-intake/target/gata-intake-<version>.jar` |
| Container (`peaxy-gata-intake` in `compose.yaml`) | settings from `env_file` and `environment`; models mounted at `/opt/gata/models` |
| Container (`peaxy-gata-chat` in `compose.yaml`) | settings from `env_file` and `environment`; the release folder mounted at `/opt/gata-chat/releases` |

The JVM runs with `--enable-native-access=ALL-UNNAMED`, because the DJL tokenizer loads its native library through JNA.

## Next modules

- **Cloud and tablet flavors of GATA-CHAT.** `gata-chat-core` holds what the flavors share (release loading, the query pipeline, feedback capture, and a store interface each flavor implements), and core's `Ranking` runs on the lists that interface returns. Each flavor has its own root, such as `net.peaxy.gata.chat.cloud`.
- **Tablets.** GATA-CHAT starts on a full JVM, and core targets Java 25.
  - *Android:* no Spring Boot, older Java support, no `java.net.http.HttpClient`. Core would compile with a lower `--release`, put its HTTP transport behind an interface (the JDK client on servers, OkHttp on Android), and avoid newer APIs such as `List.getFirst()`.
  - *iPad:* iOS allows no JIT, so a JVM does not run there. The options are an ahead-of-time compiled Java app (GraalVM native image through Gluon) or a native Swift app, which uses the release specification rather than core's jar.
