# How to determine the best extraction profile for a project

Files in a project usually follow a consistent style, so a project names the extraction profiles its documents may use:
its **candidate profiles**. With one candidate, every document uses that profile. With several, GATA picks the
best-scoring candidate for each document. With none, it picks the best-scoring of every profile the customer can see. A
single document can also be given its own profile when it doesn't fit the project's choice.

To choose the candidates, you need representative sample documents that cover the range of the project. This is the
outline of the process:

1. Configure the project's ingestion settings to hold runs after parsing.
2. Upload representative sample documents.
3. Get the ranking of the profiles already in the system.
4. Preview the top-ranked profiles.
5. Decide which profiles fit best, or create a new one.
6. Set the project's candidate profiles and release the held runs.
7. Override the profile for individual documents, if any need it.

You choose profiles from evidence: run sample documents up to parsing, let GATA score every profile it can see against
them, then look at the outlines before committing.

### 1. Hold the project after parsing

```bash
curl -X PUT -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"holdAfterStep": 20, "candidateProfileIds": []}' \
  http://localhost:8908/api/v1/projects/{projectId}/ingestion-settings
```

New uploads will stop after step 20 (MinerU), so nothing gets chunked or embedded with the wrong profile. Set this
before you upload, because a run takes its hold when it's created.

The PUT replaces both settings. If the project already has candidates you want to keep, include them in
`candidateProfileIds`; `GET .../ingestion-settings` shows the current values.

### 2. Upload a representative sample

Upload 10–20 documents that cover the range you expect: different authors, different eras, and every kind of document
(manuals, appendices, contracts, and so on). The recommendation reflects only what's in the sample. For example, the
AWE appendix volumes score differently from the main volumes, and you'd miss that if the sample only had main volumes.

Wait until they're parsed. `GET /api/v1/projects/{projectId}/ingestion` shows how many are held, still in progress or
failed. When the held count matches what you uploaded, you're ready.

### 3. Ask for a ranking

```bash
curl -H "X-API-Key: $KEY" \
  "http://localhost:8908/api/v1/projects/{projectId}/extraction-profiles/recommendations?sample=20"
```

This runs every profile the customer can use (the built-ins plus the customer's own) on each sampled document, whether
or not it's already a candidate. The sample is the project's most recently parsed documents, so set `sample` high enough
to cover the whole held batch. It takes about half a second per document per profile, so 20 documents and 3 profiles take
around 30 seconds. Read the response in this order:

* `notes` comes first. There are three warnings to look for:
  * "No profile fits these documents well" means the best score is under 0.5.
  * "X and Y score within 0.05" means it's a close call.
  * "X scores best but is not one of the project's candidates" means extraction won't use the top profile until you add
    it.
* `ranked[].score` is the average over the sample. A score around 0.9 means a good fit; 0.4–0.5 is roughly what generic
  gets on documents it doesn't understand. `ranked[].projectCandidate` says whether the profile is already a candidate.
* `ranked[].documents[]` shows the score for each document. A high average can hide a group of documents that scored
  badly. If a few files score much lower than the rest, they probably belong to a different family.
* The component means explain why a profile scored low:

| Measure | Bad sign | What it usually means |
|---|---|---|
| `numberedShare` low | Little text inside numbered sections | The profile doesn't recognise the document's numbering style |
| `sequenceShare` low | Numbers don't go 4.1 → 4.2 | Ordinary lines ("6 Click OK") are being taken for headings |
| `largestShare` high | One section holds most of the text | Headings are being missed |
| `emptyShare` high | Many headings have nothing under them | Body lines are being taken for headings |

### 4. Preview the top-ranked profiles on real documents

The score ranks the profiles, but you choose by reading outlines, because the score can't catch every structural
mistake. Pick two or three documents, including the lowest-scoring one, and compare the top two profiles:

```bash
curl -H "X-API-Key: $KEY" \
  "http://localhost:8908/api/v1/documents/{documentId}/extraction-preview?profileId={profileId}"
```

Without `profileId`, the preview uses the profile the document would get with the current settings, and `source` says
which rule chose it (`DOCUMENT`, `PROJECT`, `CANDIDATES` or `AUTO`).

In `outline`, check that:

* the section numbers and titles match the document's table of contents;
* the nesting depth is right (chapter → 4.2 → 4.2.1);
* there are no headings that are really body text, and no huge sections with no children;
* few sections are marked `from page labels`. Those were inferred from page labels, which works, but it means the
  profile missed the real headings.

In `diagnostics`, a few `NUMBERING_OUT_OF_SEQUENCE` entries are normal, but dozens mean the profile is wrong.
`TABLE_NOT_EXTRACTED` comes from MinerU and doesn't depend on the profile.

### 5. Decide, and create a new profile if necessary

* **There's a clear winner and the outlines look right:** make it the only candidate. Pinning one profile keeps every
  document in the project on the same structure.
* **It's a close call:** go with whichever outline reads better. On a true tie, prefer generic, since it makes fewer
  assumptions.
* **The project mixes document families** (for example, main volumes and appendix volumes): make each family's profile
  a candidate, and GATA picks the best one per document. Keep the list short; every candidate costs a structure build
  per document, and the limit is 10. If the families have little in common, separate projects may still be cleaner.
* **Everything scores low, or one group of documents always fails:** write a profile.
  1. Download the closest one from `GET /api/v1/extraction-profiles/{id}/source`.
  2. Edit the heading patterns.
  3. Check it with `POST /api/v1/extraction-profiles/validate`.
  4. Save it with `POST /api/v1/customers/{customerId}/extraction-profiles`.
  5. Go back to step 3 (Ask for a ranking). The new profile will now be ranked too.

### 6. Set the candidates and release the held runs

```bash
# Set the candidate profiles and stop holding new uploads
curl -X PUT -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"holdAfterStep": null, "candidateProfileIds": ["{chosenProfileId}"]}' \
  http://localhost:8908/api/v1/projects/{projectId}/ingestion-settings

# Let the held sample continue
curl -X POST -H "X-API-Key: $KEY" \
  http://localhost:8908/api/v1/projects/{projectId}/ingestion/release
```

One id pins the project to that profile; several ids let GATA choose among them per document. The response's
`profileSelection` confirms which: `PINNED`, `BEST_OF_CANDIDATES`, or `ANY_VISIBLE` (no candidates).

Set the candidates before you release. The held runs pick up their profile when they reach extraction, and with no
candidates they fall back to the best-scoring profile visible to the customer for each document. That could give
documents in the same project different structures.

Each id is one specific version of a profile. Saving a changed YAML creates a new version with a new id, and the project
doesn't switch to it automatically; run the PUT again with the new id.

If you want to keep holding new uploads while the sample continues (for example, while you check the first finished
results), keep `holdAfterStep: 20` in the PUT and call release with `?clearHold=false`.

### 7. Override the profile for individual documents

When one document needs a different profile than the project's candidates would give it, set its own profile:

```bash
curl -X PUT -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"profileId": "{profileId}"}' \
  http://localhost:8908/api/v1/documents/{documentId}/extraction-profile
```

The override can be any profile the customer can see, including one that isn't a candidate. `GET` on the same path shows
the document's override, and `DELETE` removes it so the project's candidates decide again.

Set an override before the document reaches extraction (step 30). A run records its profile when extraction starts, and
a recorded profile always wins, so a retried step keeps the same rules. To re-extract a document that has already been
extracted with a different profile, ingest it again.

### How GATA picks a profile for each document

When extraction starts, the first rule that applies wins:

1. The profile already recorded on the run.
2. The document's override.
3. The project's only candidate.
4. The best-scoring of the project's candidates.
5. The best-scoring profile visible to the customer, when the project has no candidates.

Ties between scored profiles go to generic.

On Windows, use `curl.exe` in PowerShell, because `curl` there is an alias for a different command. Inline JSON also
needs its double quotes escaped, or send the body from a file with `-d "@settings.json"`.
