
## 1. Confirm what happened. List the run's attempts:

```powershell
$h   = @{ "X-API-Key" = $env:GATA_API_KEY }
$run = "01a26eb5-824d-7771-b583-70c08273a696"

irm -Headers $h "http://localhost:8908/api/v1/pipeline/runs/$run/attempts" |
```

Format-Table step, stepCode, attempt, status, durationSeconds, error -Wrap

You should see steps 20, 25 and 26 DONE, then step 27 attempts 1–3 FAILED with the connection error. To see the run's own summary: