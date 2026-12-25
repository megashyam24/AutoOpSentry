# AutoOpsentry

**AutoOpsentry** is an autonomous operations guardian that continuously monitors **n8n workflows** for failures and unexpected behavior. When an issue is detected, it identifies the problem, notifies the appropriate person, and, when the failure is safely recoverable, attempts to automatically resolve it.

The goal is simple: **keep automation running with minimal human intervention.**

### Core Workflow

**Monitor → Detect → Diagnose → Notify → Recover → Verify**

AutoOpsentry doesn't just report failures — it acts as a **self-healing layer** around automated workflows, while escalating issues that require human intervention.

---

## Architecture

```
 n8n workflow fails
   │  Error Trigger workflow → POST /api/events/workflow-failed
   ▼
 Backend (Spring Boot, :8080) ── validates, answers 202 once the event is on Kafka (503 if Kafka is down)
   │  topic: workflow-failed  (bad records → workflow-failed.DLT)
   ▼
 Kafka consumer → WorkflowOrchestrator
   1. Detect    record an incident (duplicates of an execution are ignored)
   2. Diagnose  AI engine (Flask + LangChain + Gemini, :5000), given similar fixed incidents (RAG);
                falls back to built-in rules if it is unreachable
   3. Decide    RecoveryPolicy → RETRY or ESCALATE
   4. Notify    POST to n8n webhook autoops-ai-result
   ▼
 n8n: retries the execution or alerts a person
   5. Verify    n8n posts the retry outcome to recoveryCallbackUrl → RECOVERED / ESCALATED

 Dashboard (:3000, or open frontend/dashboard.html) reads /api/incidents
   "Investigate with AI" → AI agent with tools; it may request a retry, and the same guards decide
```

### AI features (2.1.0)

- **LangChain pipeline**: the diagnosis is prompt → Gemini → structured output, with model fallback.
- **RAG**: before diagnosing, the engine retrieves closed incidents with a known fix that look like
  this failure (Gemini embeddings, similarity ≥ 0.75) and gives Gemini what fixed them. Every
  resolution note you write improves later diagnoses.
- **AI agent**: from an incident's detail panel, an agent investigates using tools (incident
  details, search, similar fixes, retry-rule check, request retry) and shows every step. A retry it
  asks for goes through the same guards below, checked by the backend.

See [LEARN.md](LEARN.md) for how each works and why.

### When does Sentinel auto-retry?

Only when **every** guard passes; otherwise a person is alerted. The same guards apply to a retry
requested by the AI agent or through `POST /api/incidents/{id}/retry`:

| Guard | Why |
|---|---|
| Category is transient (network, timeout, rate limit, provider 5xx) | Bad credentials, missing permissions, invalid data and code bugs fail the same way again, even if the AI thinks otherwise |
| Analysis says it is recoverable | |
| Severity is not `CRITICAL` | Critical failures always get a person |
| Confidence ≥ `sentinel.recovery.min-confidence` (0.7) | |
| Fewer than `max-retries-per-window` (3) retries for this workflow + node in the last `window` (1h) | Prevents endless retry loops |

### Incident lifecycle

`RECEIVED → ANALYZING → RETRY_REQUESTED | ESCALATED | NOTIFY_FAILED → RECOVERED | RESOLVED`

`NOTIFY_FAILED` means n8n could not be reached; use **Re-run analysis** in the dashboard (or `POST /api/incidents/{id}/reprocess`) once it is back.

---

## Running it

### Everything in Docker

```bash
cp ai-engine/.env.example ai-engine/.env      # add GEMINI_API_KEY
docker compose up --build                     # Kafka, AI engine, backend, dashboard
docker compose --profile n8n up --build       # ...plus a fresh n8n container
```

- Dashboard: http://localhost:3000/dashboard.html (overview, incidents, system health; light/dark theme)
- Job Finder demo app: http://localhost:3000/index.html
- Backend: http://localhost:8080 (health: `/actuator/health`)
- AI engine: http://localhost:5000/health

By default the backend calls back an n8n running on your machine (`host.docker.internal:5678`). If you use the `n8n` profile, set `N8N_CALLBACK_URL=http://n8n:5678/webhook/autoops-ai-result` in a root `.env`.

### Locally (development)

```bash
docker compose up kafka                        # or any Kafka on localhost:9092

cd ai-engine && pip install -r requirements.txt && python app.py
cd backend && ./mvnw spring-boot:run
# open frontend/dashboard.html in a browser
```

Without `GEMINI_API_KEY` everything still works: the AI engine answers 503 and the backend classifies failures with its built-in rules (shown as "Built-in rules" in the dashboard).

### Tests

```bash
cd backend && ./mvnw test                                   # 40 tests
cd ai-engine && pip install -r requirements-dev.txt && pytest   # 40 tests
```

---

## Configuration

Backend settings live in [`backend/src/main/resources/application.properties`](backend/src/main/resources/application.properties); each can be overridden by an environment variable:

| Property | Env var | Default |
|---|---|---|
| `sentinel.ai-engine.base-url` | `SENTINEL_AI_ENGINE_BASE_URL` | `http://localhost:5000` |
| `sentinel.n8n.callback-url` | `SENTINEL_N8N_CALLBACK_URL` | `http://localhost:5678/webhook/autoops-ai-result` |
| `sentinel.public-base-url` | `SENTINEL_PUBLIC_BASE_URL` | `http://localhost:8080` (how n8n reaches the backend) |
| `sentinel.recovery.min-confidence` | `SENTINEL_RECOVERY_MIN_CONFIDENCE` | `0.7` |
| `sentinel.recovery.max-retries-per-window` | `SENTINEL_RECOVERY_MAX_RETRIES_PER_WINDOW` | `3` |
| `sentinel.recovery.window` | `SENTINEL_RECOVERY_WINDOW` | `1h` |
| `sentinel.recovery.retry-delay` | `SENTINEL_RECOVERY_RETRY_DELAY` | `15s` (wait before asking n8n to retry, so a short outage can clear) |
| `spring.kafka.bootstrap-servers` | `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` |
| `spring.datasource.url` | `SPRING_DATASOURCE_URL` | H2 file in `backend/data/` (PostgreSQL driver included) |

AI engine: `GEMINI_API_KEY`, `GEMINI_MODEL` (one model or a comma-separated list tried in order when a model is out of quota or overloaded; default `gemini-3.5-flash-lite,gemini-3.1-flash-lite`), `PORT`, `LOG_LEVEL`.

Similar-incident retrieval (RAG): `SENTINEL_BACKEND_URL` (where to read history, default `http://localhost:8080`), `RAG_ENABLED` (`true`), `RAG_TOP_K` (`3`), `RAG_MIN_SIMILARITY` (`0.75`), `RAG_REFRESH_SECONDS` (`60`), `EMBEDDING_MODEL` (`gemini-embedding-001`), `EMBEDDING_CACHE_PATH` (`data/embeddings.json`).

AI agent: `AGENT_MAX_TOOL_CALLS` (`6`), `AGENT_DEADLINE_SECONDS` (`40`).

---

## n8n integration

### 1. Report failures (Error Trigger workflow)

Add an **Error Trigger** → **HTTP Request** workflow and set it as the error workflow of the workflows you want watched. HTTP Request: `POST http://localhost:8080/api/events/workflow-failed`, JSON body:

```json
{
  "workflow":     "{{ $json.workflow.name }}",
  "workflowId":   "{{ $json.workflow.id }}",
  "executionId":  "{{ $json.execution.id }}",
  "node":         "{{ $json.execution.lastNodeExecuted }}",
  "error":        "{{ $json.execution.error.message }}",
  "executionUrl": "{{ $json.execution.url }}"
}
```

Only `workflow` and `error` are required; failures inside a trigger node arrive without an execution id.

### 2. Act on the decision (webhook `autoops-ai-result`)

The backend POSTs:

```json
{
  "incidentId": 12,
  "workflow": "AI Job Finder", "workflowId": "abc", "executionId": "345",
  "node": "Gmail", "error": "429 Too Many Requests", "executionUrl": "...",
  "action": "RETRY",
  "decisionReason": "Transient rate limit failure (confidence 0.92); retry 1 of 3 in this window",
  "analysis": {
    "rootCause": "...", "severity": "MEDIUM", "category": "RATE_LIMIT",
    "recommendation": "...", "recoverable": true, "confidence": 0.92, "source": "AI"
  },
  "incidentUrl": "http://localhost:8080/api/incidents/12",
  "recoveryCallbackUrl": "http://localhost:8080/api/incidents/12/recovery-result",
  "aiResult": { "workflow": "...", "executionId": "...", "analysis": { "...": "same as above" } }
}
```

`aiResult` keeps the v1 shape, so existing expressions such as `{{ $json.body.aiResult.analysis.severity }}` keep working.

Branch on `{{ $json.body.action }}`:
- **ESCALATE** → send the alert (Gmail, Slack…) with root cause and recommendation.
- **RETRY** → re-run the work (retry the execution through the n8n API if your version supports it, or call the failed workflow again with an Execute Workflow node), then report the outcome:
  `POST {{ $json.body.recoveryCallbackUrl }}` with `{"success": true}` or `{"success": false, "note": "..."}`.
  A failed retry turns the incident into `ESCALATED`, so alert a person in that branch too.

---

## REST API

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/events/workflow-failed` | Report a failure (n8n) |
| GET | `/api/incidents?status=&severity=&workflow=&open=&attention=&page=&size=` | List incidents, newest first. `status` takes one or more values (`ESCALATED,NOTIFY_FAILED`); `attention=true` lists what needs a person |
| GET | `/api/incidents/stats?tz=` | Counts, auto-fix success rate and recovery time, 14-day trend |
| GET | `/api/system/status` | Health of backend, Kafka, AI engine and n8n |
| GET | `/api/incidents/{id}` | One incident |
| POST | `/api/incidents/{id}/recovery-result` | `{"success": bool, "note": "..."}` from n8n after a retry |
| POST | `/api/incidents/{id}/resolve` | `{"note": "..."}`: close it manually |
| POST | `/api/incidents/{id}/reprocess` | Re-run analysis and notification |
| GET | `/api/incidents/knowledge?limit=` | Closed incidents with a known fix (what RAG retrieves from) |
| GET | `/api/incidents/{id}/retry-check` | Would the guards allow a retry now, and why (changes nothing) |
| POST | `/api/incidents/{id}/retry` | `{"requestedBy": "...", "reason": "..."}`: retry an escalated incident if every guard passes; `409` with the reason otherwise |
| POST | `/api/incidents/{id}/investigate` | Run the AI agent: its answer and every tool call |

Errors use RFC 9457 problem JSON (`400` invalid input, `404` unknown incident, `409` incident already closed or retry refused by the guards, `503` Kafka or the AI investigation unavailable).
