# Recovering from a failed vLLM.
This failure occurred because the vLLM server crashed and the run ultimately failed.

## 1. Confirm what happened. List the run's attempts:

```powershell
$h   = @{ "X-API-Key" = $env:GATA_API_KEY }
$run = "01a26eb5-824d-7771-b583-70c08273a696"

irm -Headers $h "http://localhost:8908/api/v1/pipeline/runs/$run/attempts" |
        Format-Table step, stepCode, attempt, status, durationSeconds, error -Wrap
```

You should see steps 20, 25 and 26 DONE, then step 27 attempts 1–3 FAILED with the connection error. To see the run's own summary:

```powershell
(irm -Headers $h "http://localhost:8908/api/v1/pipeline/runs/$run").run | 
        Select-Object state, step, stepCode, attempts, error
```

## 2. Make sure vLLM is actually serving before you retrigger. Otherwise you'll burn three more attempts:

```powershell
irm http://10.0.5.111:8000/v1/models | Select-Object -ExpandProperty data | Select-Object id
```

If that lists your model, the server is ready. If the model is still loading, you'll get a connection error or a 503, 
so wait and try again.

## 3. Retrigger the run. It continues from the failed step, step 27, with its attempt count reset:

```powershell
irm -Method Post -Headers $h "http://localhost:8908/api/v1/runs/$run/retrigger" | 
        Select-Object currentStep, currentStepCode, stepStatus
```

You should get back 27 table_extraction PENDING. The worker picks it up on its next poll, within about 2 seconds. 
Leave .\watch-pipeline.ps1 running and the Active table will show step 27 counting through the 138 tables to describe. 
Steps 20–26 are not redone.