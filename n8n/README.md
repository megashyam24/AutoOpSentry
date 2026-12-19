# n8n workflows for AutoOps Sentinel v2

| Workflow | Role |
|---|---|
| AutoOps Sentinel - Error Handler / Error Handler V1 | Error workflows: send every failure (incl. `workflowId`, `executionUrl`) to the backend |
| AutoOps Sentinel - AI Result Handler | Receives Sentinel's decision. **ESCALATE** → "action needed" email with the AI's fix. **RETRY** → retries the execution through the n8n API, reports the outcome to Sentinel (`recoveryCallbackUrl`), emails "✅ Auto-fixed" or "❌ Auto-fix failed" |
| Sentinel - Auto-Fix Demo | Simulates a partner API that is down for 5 seconds. Open http://localhost:5678/webhook/sentinel-autofix-demo: the run fails, Sentinel retries it, the retry succeeds |

## One-time setup: n8n API key (needed for automatic retries)

1. n8n → **Settings → n8n API → Create an API key** (scope must include `execution:retry`, or use a key with all scopes).
2. n8n → **Credentials → "Sentinel - n8n API key"** → paste the key into **Value** (keep Name `X-N8N-API-KEY`) → Save.

Without the key, RETRY decisions end in an "Auto-fix failed: API key missing" email and the incident is escalated.

## Rebuilding / redeploying

```bash
# export current workflows from the n8n container
docker exec n8n n8n export:workflow --all --output=/tmp/wf.json
docker cp n8n:/tmp/wf.json export.json

python build_workflows.py export.json build you@example.com

docker cp build n8n:/tmp/sentinel
docker exec n8n n8n import:credentials --input=/tmp/sentinel/credential-n8n-api-key.json   # first time only
docker exec n8n n8n import:workflow --separate --input=/tmp/sentinel/workflows
docker exec n8n n8n publish:workflow --id=<id>     # for each imported workflow
docker restart n8n
```

(In Git Bash, prefix docker commands with `MSYS_NO_PATHCONV=1` so `/tmp/...` paths are not rewritten.)
