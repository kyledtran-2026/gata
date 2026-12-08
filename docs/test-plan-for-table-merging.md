# Test plan: MinerU table merging on vs off

What you need before starting:

A clean system: an empty database (only migrations and seed data) and an empty bucket.
An app build with three things in it: the table classification code, the dev API, and GATA_DEV_API_ENABLED=true.
compose.yaml taking the merge setting from .env: MINERU_TABLE_MERGE_ENABLE: ${MINERU_TABLE_MERGE_ENABLE:-true}.
The kit: unzip table-test-kit.zip, cd table-test-kit, and run everything from there.

Every command works in bash and PowerShell. On Windows, type curl.exe where it says curl. Replace <KEY> with an API key and each <...> with the id from an earlier response.

## 1. Turn merging ON

In deploy/.env, set MINERU_TABLE_MERGE_ENABLE=true, then:

```
docker compose --profile mineru up -d mineru-api-gata
docker exec mineru-api-gata printenv MINERU_TABLE_MERGE_ENABLE
```

It should print true. Wait until docker ps shows the container as healthy.

## 2. Create one customer and two projects
   ```
   curl -sS --fail-with-body -X POST -H "X-API-Key: <KEY>" -H "Content-Type: application/json" -d @customer.json "http://localhost:8908/api/v1/customers"
   curl -sS --fail-with-body -X POST -H "X-API-Key: <KEY>" -H "Content-Type: application/json" -d @project-merge-on.json "http://localhost:8908/api/v1/customers/<customer id>/projects"
   curl -sS --fail-with-body -X POST -H "X-API-Key: <KEY>" -H "Content-Type: application/json" -d @project-merge-off.json "http://localhost:8908/api/v1/customers/<customer id>/projects"
   ```   

Write down three ids: the customer, ON (first project) and OFF (second project).

## 3. Hold both projects after MinerU and pin the mil-std profile
```
   curl -sS --fail-with-body -H "X-API-Key: <KEY>" "http://localhost:8908/api/v1/extraction-profiles"
```   

Copy the id of the profile named mil-std into settings.json, replacing <mil-std profile id>. Then apply the settings to both projects:

```
curl -sS --fail-with-body -X PUT -H "X-API-Key: <KEY>" -H "Content-Type: application/json" -d @settings.json "http://localhost:8908/api/v1/projects/<ON id>/ingestion-settings"
curl -sS --fail-with-body -X PUT -H "X-API-Key: <KEY>" -H "Content-Type: application/json" -d @settings.json "http://localhost:8908/api/v1/projects/<OFF id>/ingestion-settings"
```

* Why the hold: runs stop right after parsing, so no vision calls are spent, and the safe switch in step 5 depends on it.
* Why pin mil-std: both projects then build their structure with the same rules, so merging is the only difference between them.

## 4. Upload both files to the ON project
   ```
   curl -sS --fail-with-body -X POST -H "X-API-Key: <KEY>" -F "file=@D:/path/SG818-SZ-MMM-040.pdf" "http://localhost:8908/api/v1/projects/<ON id>/documents"
   curl -sS --fail-with-body -X POST -H "X-API-Key: <KEY>" -F "file=@D:/path/SG818-SZ-MMM-010.pdf" "http://localhost:8908/api/v1/projects/<ON id>/documents"
   ```

On Ubuntu the paths look like @/home/you/docs/SG818-SZ-MMM-040.pdf. Forward slashes also work on Windows. Write down each documentId: ON-040 and ON-010.

Wait until both runs are held:

```
curl -sS --fail-with-body -H "X-API-Key: <KEY>" "http://localhost:8908/api/v1/projects/<ON id>/ingestion"
```

Continue only when runs.held is 2 and inProgress is 0. This is the rule from the top: if you restart MinerU while it's still parsing, the cut-off task is retried with merging off, and the comparison is spoiled.

## 5. Turn merging OFF

In deploy/.env, set MINERU_TABLE_MERGE_ENABLE=false, then:

```
docker compose --profile mineru up -d mineru-api-gata
docker exec mineru-api-gata printenv MINERU_TABLE_MERGE_ENABLE
```

It should print false. Wait for healthy again.

## 6. Upload both files to the OFF project

The same two uploads as step 4, with <OFF id> in the URL. Write down OFF-040 and OFF-010. Wait until /projects/<OFF id>/ingestion shows runs.held at 2.

## 7. Capture the classification results

Run this once for each of the four document ids, changing the output name each time (ON-040, ON-010, OFF-040, OFF-010):

```
curl -sS --fail-with-body -H "X-API-Key: <KEY>" -o ON-040-classification.json "http://localhost:8908/api/v1/documents/<ON-040 id>/table-classification?probe=true"
```

Then one summary per project:

```
curl -sS --fail-with-body -H "X-API-Key: <KEY>" -o ON-summary.json  "http://localhost:8908/api/v1/projects/<ON id>/table-classification"
curl -sS --fail-with-body -H "X-API-Key: <KEY>" -o OFF-summary.json "http://localhost:8908/api/v1/projects/<OFF id>/table-classification"
```

`-o` writes the file directly, so there's no shell redirection to worry about.

## 8. Extract the tables from MinerU's output

Find each run's folder:
```
sql
SELECT project_name, original_filename, object_prefix, is_held
FROM v_gata_ingestion_details
ORDER BY project_name, original_filename;
```

You can run it with docker exec -it pgvector-gata psql -U postgres -d gata.

Set up the MinIO client once (keys from deploy/.env), then list the content-list files:

```
docker exec minio-gata mc alias set local http://localhost:9000 <OBJECTSTORE_ACCESS_KEY> <OBJECTSTORE_SECRET_KEY>
docker exec minio-gata mc find local/gata --name "*_content_list_v2.json"
```

Process each of the four files. Match each key to its project and file using the prefixes from the SQL. Shown for ON-040; repeat with the other three names:

```
docker exec minio-gata mc cp "local/gata/<ON-040 content list key>" /tmp/ON-040.json
docker cp minio-gata:/tmp/ON-040.json ON-040-content_list_v2.json
docker cp ON-040-content_list_v2.json mineru-api-gata:/tmp/ON-040.json
docker cp tables.py mineru-api-gata:/tmp/tables.py
docker exec mineru-api-gata python3 /tmp/tables.py /tmp/ON-040.json /tmp/ON-040-tables.json
docker cp mineru-api-gata:/tmp/ON-040-tables.json ON-040-tables.json
```

`tables.py` runs inside the MinerU container because it already has Python, so neither machine needs anything installed. Each run prints a summary line, for example: … 299 table blocks, 153 with empty html, 4812 rows.

## 9. What to send me
   The four summary lines from step 8. They already answer the main question: with merging off, the "empty html" count should fall to about the number of pages MinerU really couldn't read.
   ON-summary.json and OFF-summary.json.
   OFF-040-tables.json, or if it's too large, its entries for Table 7-1, Table 7-8, and one table with a two-row header. I'll build the normalizer's test cases from this.
   The four *-classification.json files, if they're not too large.
   What a good result looks like
   Check	Expected with merging OFF
   Table blocks with empty HTML	About 217 or fewer in -040 (genuinely unread pages), instead of merged continuation pages too
   MERGED_INTO_FIRST parts in the classification	Almost none
   REAL_INCOMPLETE pages to extract	About the same as ON. A big drop means the old merged-or-failed guess was wrong on some pages
   Rows in Table 7-1 and Table 7-8	The same totals in both projects. A difference means StructureBuilder didn't join a page

## 10. Clean up

Delete the whole test with one call:

```
curl -sS --fail-with-body -X DELETE -H "X-API-Key: <KEY>" "http://localhost:8908/api/v1/dev/customers/<customer id>"
```

Or delete just one project with .../dev/projects/<id>. Leave MINERU_TABLE_MERGE_ENABLE=false if the results come out as expected.