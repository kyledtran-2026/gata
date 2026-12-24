# Releases: operating GATA-IN

How to build, publish and ship releases to GATA-CHAT installs, and how feedback comes back. The format itself is `release-format.md`; the code is described in `claude/modules.md`.

## Setup

`application.yaml`, under `gata:`:

```yaml
  release:
    prefix: releases/
    max-edge: 1600
    image-quality: 0.85
    signing-key: ${RELEASE_SIGNING_KEY:}
    signing-public-key: ${RELEASE_SIGNING_PUBLIC_KEY:}
    work-dir: ${RELEASE_WORK_DIR:}
  feedback:
    max-size: 52428800
    trusted-keys: ${FEEDBACK_TRUSTED_KEYS:}
    require-signature: false
  sync:
    allow-insecure: ${SYNC_ALLOW_INSECURE:false}
    last-used-resolution: 1m
```

and, at the top level when HTTPS ends at a proxy, `server.forward-headers-strategy: framework`, so the sync API sees the request as secure.

**Signing key.** `gata-in keys new-release-key` creates `deploy/keys/release-signing.key` and `.pub` (Ed25519), restricts the private key to the current user, and prints the key id and the two `deploy/.env` lines. Without them, releases are unsigned. Give the `.pub` file to every GATA-CHAT install that should trust the releases. `deploy/keys/` is not in git.

**Migrations.** `V1_31__releases.sql` (releases, the run pin, evaluation sets, sync keys, feedback) and `V1_32__release-manifest-bytes.sql` (the manifest and signature as written, for the sync API).

## Building a release

Everything below takes an `X-API-Key` that reaches the project: a platform key, or a customer or project key of the project's customer (`claude/key-management-plan.md`). Building, publishing, retiring and deleting need a `WRITE` key; reading releases and manifests, a `READ` key. A project key reaches only its own project.

1. **Optional documents.** A document that is not ready blocks a release unless it is marked not required:
   `PUT /api/v1/documents/{id}/release-required` with `{"required": false}`. A QA or VALIDATION release may then leave it out and is marked incomplete; a PRODUCTION release never is.
2. **Evaluation set.** `PUT /api/v1/projects/{id}/evaluation-set` with the question set in YAML or JSON, as `POST /api/v1/search/evaluate` takes it. Every release of the project then carries it, with GATA-IN's scores as the baseline.
3. **Build.** `POST /api/v1/projects/{id}/releases` with `{"channel": "QA"}`. The answer is 202 with the BUILDING release; 409 names the documents that block it. The package is written in the background in the ACTIVE embedding space; one build per project runs at a time.
4. **Check.** `GET /api/v1/releases/{id}` until its status is BUILT (or FAILED, with the error). `GET /api/v1/releases/{id}/manifest` shows counts, exclusions and the evaluation baseline.
5. **Publish.** `POST /api/v1/releases/{id}/publish`. Only now do sync clients see it.

`GET /api/v1/projects/{id}/releases` lists a project's releases, newest first. `POST /api/v1/releases/{id}/retire` withdraws one: it is no longer listed or downloadable, and its runs are no longer pinned. `DELETE /api/v1/releases/{id}` removes a release that was never published, with its package.

While a release is BUILDING, BUILT or PUBLISHED, the runs it holds cannot be deleted (the database refuses), so every chunk key in feedback about it resolves.

## Shipping it

**Sideload.** `GET /api/v1/releases/{id}/package` downloads the package; copy it into the install's release folder (`DirectoryReleaseSource`).

**Sync.** Each install gets a sync key for its project. Creating and revoking one mints or ends a credential, so it needs a customer `WRITE` key of the project's customer or a platform key; a project key may list them.

- `POST /api/v1/projects/{id}/sync-keys` with `{"label": "Site 7 on-prem"}`: 201 with the key `gsk_...`, shown only here. Put it in the install's secret store.
- `GET /api/v1/projects/{id}/sync-keys`: labels, prefixes, last use; never the keys.
- `DELETE /api/v1/projects/{id}/sync-keys/{keyId}`: revokes it at once.

A project has at most two active keys. To rotate: create the new key, move the installs to it, revoke the old one.

**Disabled projects.** While a project or its customer is disabled, its sync keys get 401, so installs find no releases and send no feedback; a release an install has already loaded keeps working there. The same keys work again after enabling. Building, publishing and sideloaded feedback get 409; retiring a release still works. Deleting the project or customer revokes its sync keys for good.

The install then polls `/api/v1/sync/projects/{id}/releases` with `Authorization: Bearer gsk_...` (`HttpReleaseSource`), checks a release's manifest and signature before downloading, downloads with resume, and loads the file it verified. The sync API takes only that project's key, answers 401 to a missing or revoked key, or a key of a disabled project, and 404 to another project, and refuses plain HTTP unless `SYNC_ALLOW_INSECURE=true` (development only).

## Feedback

Installs send bundles through sync (`FeedbackSender`), or an operator sideloads one with `POST /api/v1/feedback` (body: the bundle, `application/zip`). A bundle or record sent twice is stored once. A bundle about a release GATA-IN did not build, or, through sync, of another project than the sync key's, is refused whole (422). A sideload needs a `WRITE` key that reaches the bundle's project; for another customer's or a sibling project the answer is 404 and nothing is stored.

`GET /api/v1/releases/{id}/feedback/summary` shows how many answers were asked and rated, the rating distribution, and the passages users most often marked not relevant, by their stable key (document, version, ordinal).

To accept only signed bundles, list the installs' public keys in `FEEDBACK_TRUSTED_KEYS` and set `require-signature: true`.
