# Dev API
These APIs are only available on a dev environment and should not be turned on in production.

## Turning it on

The controller, service and repository only exist when gata.dev.api-enabled=true. When it's off, the /api/v1/dev/** 
paths aren't mapped at all and answer 404. When it's on, they still need the API key like everything else, and the 
app logs a warning at startup.

Set GATA_DEV_API_ENABLED=true in your environment.

## Endpoints
| Call | What it does |
| --- | --- |
| DELETE /api/v1/dev/customers/{id}	| Deletes the customer and everything under it in the database, then its MinIO folder and its export bundles |
| DELETE /api/v1/dev/projects/{id}	| Same for one project and its folder |
| GET /api/v1/dev/orphan-objects	| Lists MinIO folders that no customer or project owns |
| DELETE /api/v1/dev/orphan-objects	| Deletes those folders |

```powershell / bash
curl -sS --fail-with-body -X DELETE -H "X-API-Key: <your key>" "http://localhost:8908/api/v1/dev/projects/<project-id>"
```

The response looks like this:
```json
{ "kind": "Project", "id": "…", "name": "Tables merge on-off", "projects": 1, "documents": 2, "runs": 4,
"objectPrefix": "awe-table-test-0193…/tables-merge-on-off-0193…/", "objectsDeleted": 1873, "objectStoreError": null }
```

## How it works
* The database does the cascade. Deleting the customer or project row removes everything below it through your foreign 
  keys. That covers projects, documents, versions, runs, step logs, images, settings, extraction profiles and export 
  jobs. Soft-deleted customers and projects can be purged too.
* Database first, then files. If deleting files fails partway, the rows are already gone and you're left with files 
  nothing points to. The response shows the error in objectStoreError, and DELETE /orphan-objects cleans up later. The 
  reverse order would leave rows pointing at missing files, which would break the app.
* It won't delete while a worker is processing. The purge locks the target's runs before deciding. If a worker is 
  actively processing one of them, it refuses with 409, because deleting then would let the worker keep writing files 
  into a folder that was just cleaned. A run whose worker died (its lease ran out) gets deleted normally. An unknown id 
  gives 404.
* Export bundles are cleaned too. They live under _exports/, not in the customer folder, so their keys are read from the 
  export jobs before the rows are deleted.
* The orphan check leaves shared areas alone. It skips _staging/ and _exports/, files at the top of the bucket, and each 
  customer's _meta.json. It only lists folders the database doesn't know. The GET lets you review the list before 
  running the DELETE.
* No safety checks were removed. All deletes go through the existing deletePrefix, which still refuses an empty prefix.