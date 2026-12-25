# AutoOps Sentinel: Project Guide

What was built, how it fits together, how to run it, and how to test every part, from automated tests to real failures in the UI.

---

## Contents

1. [What AutoOps Sentinel does](#1-what-autoops-sentinel-does)
2. [Project history: v1 to v2](#2-project-history-v1-to-v2)
3. [Architecture](#3-architecture)
4. [Project layout](#4-project-layout)
5. [Prerequisites](#5-prerequisites)
6. [Start, check, stop](#6-start-check-stop)
7. [n8n setup](#7-n8n-setup)
8. [Testing](#8-testing)
   - 8.1 Automated tests
   - 8.2 Health checks
   - 8.3 Kafka from the command line
   - 8.4 Backend API
   - 8.5 Real cases in the UI
   - 8.6 Resilience tests
9. [Configuration reference](#9-configuration-reference)
10. [Troubleshooting](#10-troubleshooting)
11. [Verified results](#11-verified-results)

---

## 1. What AutoOps Sentinel does

AutoOps Sentinel watches **n8n workflows**. When one fails, it:

1. **Detects** the failure (n8n Error Trigger → Sentinel backend).
2. **Diagnoses** it with AI (Gemini), or with built-in rules if the AI is unavailable.
3. **Decides** whether a retry can safely fix it.
4. **Recovers** temporary failures by retrying the execution automatically.
5. **Notifies** you by email: either "✅ Auto-fixed" or "🚨 Action needed", with the root cause and how to fix it.
6. **Verifies** the retry's result and records it (RECOVERED or ESCALATED).

**Monitor → Detect → Diagnose → Notify → Recover → Verify**

---

## 2. Project history: v1 to v2

### Starting point (v1)

n8n failure → Spring Boot endpoint → Kafka → Flask/Gemini → callback to n8n → Gmail alert.

Limitations:

- No storage of failures, no retry decision, no fallback when the AI was down.
- Hardcoded URLs; callback JSON built by string formatting, which broke on unusual error text.
- Empty `docker-compose.yml`, no real tests.
- The Recover and Verify steps did not exist: every failure only produced an email.

### Phase 1: the v2 rebuild

**Backend (Spring Boot 4, Java 21)**

| Area | v1 | v2 |
|---|---|---|
| Webhook | Accepted any text | Validates input. Answers **202** once the event is in Kafka, **503** if Kafka is down, **400** for bad input |
| Storage | None | Every failure becomes an **incident** (H2 file DB by default, PostgreSQL supported) |
| Duplicates | Processed twice | One execution is handled once |
| AI call | Hardcoded; failures only logged | Configurable, retried, with a **built-in rules fallback** |
| Decision | None | **Recovery policy** chooses RETRY or ESCALATE |
| Callback | Hand-built JSON | Proper JSON, adds `action`, `decisionReason`, `recoveryCallbackUrl`; keeps the v1 `aiResult` field |
| Bad Kafka messages | Crashed the consumer | Moved to the dead-letter topic `workflow-failed.DLT` |
| API | One endpoint | Incidents list/filter, stats, resolve, re-run, recovery result |
| Quality | `System.out`, no tests | Structured logging, problem-JSON errors, **32 tests** |

**AI engine (Flask + Gemini)**

- Gemini output must match a fixed JSON schema (`rootCause`, `severity`, `category`, `recommendation`, `recoverable`, `confidence`).
- `/health` endpoint. Answers 503 when no API key is set and 502 when Gemini fails, so the backend falls back to rules.
- Error text is treated as data, never as instructions. **16 tests.**

**Dashboard:** `frontend/dashboard.html`, with live stats, filters, an incident list, a detail panel, Resolve and Re-run.

**Docker:** working `docker-compose.yml` plus Dockerfiles for the backend and AI engine.

### Phase 2: running it for real in Docker

Started the stack next to the existing n8n container and tested Kafka from the command line. Problems found and fixed:

- **Gemini was overloaded**: answers took up to 70s, with "high demand" errors. The AI engine now uses low "thinking" and a 30-second timeout, after which the backend's rules take over.
- The webhook returned 500 instead of 503 when Kafka was down.
- The AI engine container user had no home directory (gunicorn error).

### Phase 3: completing the n8n workflows

| Workflow | Change |
|---|---|
| AutoOps Sentinel - Error Handler | Also sends `workflowId` and `executionUrl` |
| AutoOps Sentinel - Error Handler V1 | JSON body built safely, so failures with quotes in the error text are no longer lost; removed its self-loop as its own error workflow |
| AutoOps Sentinel - AI Result Handler | Rebuilt: **ESCALATE** → action-needed email. **RETRY** → automatic retry via the n8n API → outcome reported to Sentinel → "✅ Auto-fixed" or "❌ Auto-fix failed" email |
| Sentinel - Auto-Fix Demo (new) | Simulates a 5-second partner-API outage for testing auto-fix |
| Credential "Sentinel - n8n API key" (new) | Holds the n8n API key that allows retries |

The original workflows are backed up in `D:\AutopsSentinel\n8n-backup-2026-12-20\`.

### Phase 4: the redesigned UI

| Piece | What it gives you |
|---|---|
| Design system (`frontend/styles.css`, `frontend/ui.js`) | Shared look for every page, a light/dark theme toggle (remembered per browser), icons, consistent status colours that always come with an icon and a label |
| Operations overview (`dashboard.html#overview`) | How many failures need you, and how many Sentinel fixed itself; auto-fix success rate; average time to recover; how every failure was handled (detected → diagnosed → retried → fixed or sent to a person); failures per day for 14 days; what is failing, by category; live health of the backend, Kafka, AI engine and n8n; latest activity |
| Incidents (`dashboard.html#incidents`) | Quick filters (Needs attention, Auto-fixing, Fixed automatically, Resolved), search, severity filter, paging. Each incident opens a panel with its full story, the fix, root cause, why Sentinel decided what it did, confidence, the n8n error, and Resolve / Re-run actions. Each incident has its own link: `dashboard.html#incident/9` |
| Job Finder (`index.html`) | Drag-and-drop resume upload with progress steps, and a "Protected by Sentinel" panel with live auto-fix numbers |
| Backend support | `GET /api/incidents/stats` now also returns `needsAttention`, `byCategory`, `autoFix` and a 14-day `trend` (`?tz=` for your time zone); new `GET /api/system/status` |

Charts have a table view (the table icon), hover tooltips, and work in both themes. Add `?theme=light` or `?theme=dark` to any page URL to force a theme.

### Phase 5: release 2.0.0

| Change | What it gives you |
|---|---|
| Gemini model fallback | `GEMINI_MODEL` takes a list. When a model is out of free quota, overloaded or retired, the AI engine moves to the next one and skips the failed one until Gemini says it can be used again, so the free tier's per-model daily limits stretch further before Sentinel falls back to its rules |
| Real Gemini status | The AI engine's `/health` reports whether Gemini is actually answering (`OK`, `DEGRADED`, `UNAVAILABLE`), not only whether a key is set. The dashboard shows *AI engine · Degraded* when every model is refusing requests |
| Complete "needs attention" | One definition everywhere: escalated, alert not delivered to n8n, or a retry n8n never reported on within 10 minutes. The count, the overview breakdown and the *Needs attention* filter (`attention=true`) all use it |
| Release | Version 2.0.0, [CHANGELOG.md](CHANGELOG.md), tag `v2.0.0` |

### Phase 6: release 2.1.0, the AI features

Built one feature at a time, each tested and committed separately. [LEARN.md](LEARN.md) explains each
one (what, which files, why, and interview questions).

| Feature | What it gives you |
|---|---|
| LangChain pipeline | The diagnosis is prompt → Gemini → structured output, built with LangChain; same model fallback. Plus a 15-second wait before an automatic retry, so a short outage can clear |
| RAG: similar past incidents | Before diagnosing, the engine finds fixed incidents that look like this failure and gives Gemini what fixed them. The recommendation names the proven fix, and the detail panel lists the incidents used. Every resolution note you write teaches it |
| AI agent | **Investigate with AI** in the detail panel: an agent picks tools to read the incident, search history, find similar fixes, check the retry rules and, if allowed, request a retry. Every step is shown. The backend applies the same retry guards again, so the agent can't bypass them |
| Release | Version 2.1.0, [CHANGELOG.md](CHANGELOG.md), tag `v2.1.0` |

---

## 3. Architecture

```
 n8n workflow fails
   │  Error Trigger → "Error Handler" → POST /api/events/workflow-failed
   ▼
 Backend (Spring Boot, :8080) ── 202 once on Kafka · 503 if Kafka is down
   │  Kafka topic: workflow-failed   (unprocessable → workflow-failed.DLT)
   ▼
 Orchestrator
   1. Detect    save incident (duplicates ignored)
   2. Diagnose  AI engine (Flask + Gemini, :5000), else built-in rules
   3. Decide    RecoveryPolicy → RETRY or ESCALATE
   4. Notify    POST → n8n webhook "autoops-ai-result"
   ▼
 n8n "AI Result Handler"
   ESCALATE → 🚨 email: error, root cause, how to fix
   RETRY    → retry execution via n8n API
              → POST outcome to Sentinel (recovery-result)  → RECOVERED / ESCALATED
              → ✅ Auto-fixed  or  ❌ Auto-fix failed email

 Dashboard (:3000) reads the backend's /api/incidents
```

### When does Sentinel auto-retry?

Only when **all** of these hold; otherwise a person is alerted:

| Guard | Reason |
|---|---|
| Category is temporary: network, timeout, rate limit, provider 5xx | Bad credentials, permissions, invalid data and code bugs fail the same way on retry |
| The analysis says it is recoverable | |
| Severity is not CRITICAL | Critical failures always go to a person |
| Confidence ≥ 0.7 | |
| Fewer than 3 automatic retries for this workflow + node in the last hour | Prevents retry loops |

### Incident statuses

| Status | Meaning |
|---|---|
| RECEIVED / ANALYZING | Being processed |
| RETRY_REQUESTED | n8n was told to retry; waiting for the outcome |
| ESCALATED | A person needs to act (email sent) |
| NOTIFY_FAILED | n8n could not be reached; use **Re-run analysis** once it is back |
| RECOVERED | The automatic retry fixed it |
| RESOLVED | Closed manually |

---

## 4. Project layout

```
AutoOpSentry/
├── backend/            Spring Boot service (API, Kafka, incidents, recovery policy)
├── ai-engine/          Flask + Gemini diagnosis service
├── frontend/           index.html (Job Finder demo app) + dashboard.html (incidents)
├── n8n/                build_workflows.py + README: generates/deploys the n8n workflows
├── docker-compose.yml  Kafka, AI engine, backend, dashboard (+ optional n8n profile)
├── README.md           Technical reference (API, payloads, configuration)
└── PROJECT_GUIDE.md    This guide
```

---

## 5. Prerequisites

- **Docker Desktop**, running.
- Your **n8n container** (named `n8n`) on port 5678.
- `ai-engine/.env` containing `GEMINI_API_KEY=...` (see `ai-engine/.env.example`).
- For the automated tests only: Java 21+ and Python 3.11+.

---

## 6. Start, check, stop

All commands work in **PowerShell** and **Command Prompt**, run from the project folder:

```powershell
cd D:\AutopsSentinel\AutoOpSentry
```

### Start

```powershell
docker compose up -d --build kafka ai-engine backend dashboard
```

The first build takes a few minutes. Do **not** use `--profile n8n`: your own n8n container already uses port 5678.

### Check

```powershell
docker ps
```

Expected: `sentinel-kafka`, `sentinel-ai-engine` and `sentinel-backend` are **healthy**, `sentinel-dashboard` is **Up**, and `n8n` is **Up**.

### Open

| What | URL |
|---|---|
| Dashboard | http://localhost:3000/dashboard.html |
| Job Finder | http://localhost:3000/index.html |
| n8n | http://localhost:5678 |
| Backend health | http://localhost:8080/actuator/health |
| AI engine health | http://localhost:5000/health |

### Logs

```powershell
docker logs -f sentinel-backend      # follow the pipeline live (Ctrl+C to stop)
docker logs sentinel-ai-engine
```

### Stop

```powershell
docker compose down        # keeps data
docker compose down -v     # also deletes Kafka data and incident history
```

Your n8n container is not affected by either command.

---

## 7. n8n setup

The workflows are already deployed. Only this one-time step is needed, and it is already done on this machine:

1. n8n → **Settings → n8n API → Create an API key** (all scopes, or at least `execution:retry`).
2. n8n → **Overview → Credentials → "Sentinel - n8n API key"**.
3. Leave **Name** as `X-N8N-API-KEY`, paste the key into **Value**, and click **Save**.

Without the key, RETRY decisions end in "❌ Auto-fix failed: API key missing" and the incident is escalated.

Every workflow you want monitored must have **Settings → Error workflow** set to *AutoOps Sentinel - Error Handler*. AI Job Finder and working_1 already do.

To redeploy or rebuild the workflows, see [n8n/README.md](n8n/README.md).

---

## 8. Testing

### 8.1 Automated tests

**Backend:** expect **40 tests, BUILD SUCCESS**.

```powershell
cd D:\AutopsSentinel\AutoOpSentry\backend
.\mvnw test
```

In PowerShell the `.\` is required. In Command Prompt, `mvnw test` also works.

**AI engine:** expect **40 passed**.

```powershell
cd D:\AutopsSentinel\AutoOpSentry\ai-engine
pip install -r requirements-dev.txt
python -m pytest tests
```

### 8.2 Health checks

```powershell
curl.exe http://localhost:5000/health
curl.exe http://localhost:8080/actuator/health
curl.exe http://localhost:8080/api/incidents/stats
```

Expected: the AI engine reports `"status":"UP","aiConfigured":true`, and the backend reports `"status":"UP"`.

> In Windows PowerShell 5.1, `curl` is an alias for `Invoke-WebRequest`, so type **`curl.exe`**.

### 8.3 Kafka from the command line

**List and describe the topics:**

```powershell
docker exec sentinel-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --list
docker exec sentinel-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --describe --topic workflow-failed
```

Expected: `workflow-failed` (3 partitions) and `workflow-failed.DLT`.

**Consumer group.** Expect the backend connected to all 3 partitions with LAG 0:

```powershell
docker exec sentinel-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:29092 --describe --group autoopsentry-group
```

**Send a failure event directly into Kafka.**

PowerShell:

```powershell
'{"workflow":"CLI Test","executionId":"cli-100","node":"HTTP Request","error":"429 Too Many Requests"}' | docker exec -i sentinel-kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:29092 --topic workflow-failed
```

Command Prompt:

```cmd
echo {"workflow":"CLI Test","executionId":"cli-100","node":"HTTP Request","error":"429 Too Many Requests"} | docker exec -i sentinel-kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:29092 --topic workflow-failed
```

Expected: the incident appears on the dashboard within about 30s, classified as a rate limit with action RETRY. Because `cli-100` is not a real n8n execution, the retry fails, so you receive "❌ Auto-fix failed".

**Dead-letter topic.** Send a broken message, then read the DLT:

```powershell
'this is not json' | docker exec -i sentinel-kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:29092 --topic workflow-failed
docker exec sentinel-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:29092 --topic workflow-failed.DLT --from-beginning --timeout-ms 5000
```

Expected: the broken message is on the DLT with the reason attached ("Record is not a valid workflow failure event").

### 8.4 Backend API

PowerShell uses `Invoke-RestMethod`, because JSON quoting with `curl.exe` is unreliable in PowerShell 5.1.

```powershell
# Report a failure → 202
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/events/workflow-failed -ContentType "application/json" -Body '{"workflow":"API Test","executionId":"api-1","node":"Gmail","error":"401 Unauthorized"}'

# Missing required fields → 400 (shown as an error)
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/events/workflow-failed -ContentType "application/json" -Body '{"node":"x"}'

# List incidents
(Invoke-RestMethod http://localhost:8080/api/incidents).content | Format-Table id, workflow, status, action, category

# Filter
(Invoke-RestMethod "http://localhost:8080/api/incidents?status=ESCALATED").content | Format-Table id, workflow, status

# Stats
Invoke-RestMethod http://localhost:8080/api/incidents/stats
```

Command Prompt equivalents:

```cmd
curl -X POST http://localhost:8080/api/events/workflow-failed -H "Content-Type: application/json" -d "{\"workflow\":\"API Test\",\"executionId\":\"api-1\",\"node\":\"Gmail\",\"error\":\"401 Unauthorized\"}"
curl http://localhost:8080/api/incidents
```

Expected: the `401` is classified as AUTHENTICATION and **ESCALATED**, and you receive a "🚨 action needed" email.

| Endpoint | Purpose |
|---|---|
| `POST /api/events/workflow-failed` | Report a failure (used by n8n) |
| `GET /api/incidents?status=&severity=&workflow=&open=&page=&size=` | List incidents |
| `GET /api/incidents/stats?tz=Asia/Kolkata` | Counts, auto-fix figures, 14-day trend (days in the given time zone; UTC if omitted) |
| `GET /api/system/status` | Health of backend, Kafka, AI engine and n8n (`UP` / `DEGRADED` / `DOWN`) |
| `GET /api/incidents/{id}` | One incident |
| `POST /api/incidents/{id}/recovery-result` | `{"success":true,"note":"..."}`, sent by n8n after a retry |
| `POST /api/incidents/{id}/resolve` | `{"note":"..."}`, close manually |
| `POST /api/incidents/{id}/reprocess` | Re-run analysis and notification |

### 8.5 Real cases in the UI

> For a complete click-by-click checklist of every screen, see [UI_TEST_GUIDE.md](UI_TEST_GUIDE.md).

Keep these three tabs open:

- **Dashboard:** http://localhost:3000/dashboard.html
- **n8n:** http://localhost:5678 → **Executions**
- **Your inbox**

#### Case 1: a temporary failure, fixed automatically

1. Open **http://localhost:5678/webhook/sentinel-autofix-demo** in the browser. It shows `{"message":"Workflow was started"}`.
2. Wait about 30 seconds.

| Where | Expected |
|---|---|
| Dashboard | **Overview:** *Fixed automatically* goes up by one and the newest *Latest activity* entry shows a green **Auto-fixed**. **Incidents:** the "Sentinel - Auto-Fix Demo" row goes *Analyzing → Auto-fixing → **Auto-fixed***. Click it: the panel shows Failure detected → Diagnosed as timeout → Decided to retry automatically → **Fixed automatically**, with the note "Retried execution #X automatically; the new run #Y succeeded." |
| n8n Executions | Demo (error) → Error Handler → AI Result Handler → Demo in mode **retry** (success) |
| Inbox | **"✅ Auto-fixed: Sentinel - Auto-Fix Demo recovered"** |

#### Case 2: a permanent failure, escalated with the fix

**working_1** calls a URL that does not exist.

1. In n8n, open **working_1** → **Schedule Trigger** → set it to run every **1 minute** → Save → **Publish**.
2. Wait about a minute.

| Where | Expected |
|---|---|
| Dashboard | The *Needs your attention* number goes up by one. The working_1 incident shows **Needs attention** with decision *Sent to a person*; its panel shows the fix under **How to fix it** |
| Inbox | **"🚨 working_1 failed - action needed"** with the error, the root cause, "How to fix it" (correct the URL), and an **Open execution in n8n** button |

3. **Important:** set the schedule back to daily (01:54) and Publish, or you will get an email every minute.

> Clicking **Execute workflow** inside the n8n editor does **not** trigger error workflows. Only real runs do (schedule, webhook, form).

#### Case 3: your real app, the AI Job Finder

1. Open http://localhost:3000/index.html (or click **Job Finder** in the top menu).
2. Drop a PDF resume on the upload box (or click it to browse) and click **Find jobs**. The steps above the box move from *Choose resume* to *Run workflow* to *Results by email*.

| Outcome | Expected |
|---|---|
| Workflow succeeds | Your normal job-results email; Sentinel stays quiet |
| Temporary failure (Gemini overloaded, rate limit, timeout) | Automatic retry, then "✅ Auto-fixed" (or "❌ Auto-fix failed" if the retry also fails) |
| Permanent failure (expired Gmail/SearchApi credential, bad data) | "🚨 action needed" email with the fix; incident Escalated |

#### Case 4: dashboard actions

| Action | How | Expected |
|---|---|---|
| Review what needs you | On the overview, click **Review incidents** | Incidents opens on the *Needs attention* filter |
| Filter | Click *Fixed automatically*, pick Severity = *High*, or search "Auto-Fix" | Table updates |
| Details | Click any row (or press Enter on it) | Panel with the story, how to fix it, root cause, decision reason, confidence, the n8n error (with **Copy**) and **Open execution in n8n**. Escape closes it |
| Mark resolved | Open an open incident (e.g. **#5 "My Test"**, stuck at *Auto-fixing* from an early test), add a note, click **Mark resolved** | Status **Resolved**; the *Needs your attention* count updates |
| Re-run analysis | Open an incident analysed by *Built-in rules*, click **Re-run analysis** | New AI diagnosis and a new email |
| Charts as tables | Click the table icon on *Failures per day* or *What is failing* | The same numbers as a table |
| Theme | Click the sun/moon icon in the top bar | Switches light/dark on every page |

#### Case 5: similar past incidents (RAG)

1. Open an escalated incident, e.g. a Gmail `401` one, write a note saying what you changed
   ("Reconnected the Gmail credential in n8n, then re-ran the workflow") and click **Mark resolved**.
2. Wait a minute (the AI engine refreshes its history every 60 seconds), then cause a similar failure
   in another workflow.
3. Open the new incident. **How to fix it** starts with "Same as incident #…" and repeats your note,
   and **Similar past incidents the AI used** lists the incident you resolved, with your note.

#### Case 6: investigate with the AI agent

1. Open an escalated incident and click **Investigate with AI**. It takes 5 to 30 seconds.
2. The answer has *What happened*, *Evidence*, *What to do* and *Retry*. Open **Steps the agent took**
   to see every tool it called, with arguments and results.
3. For a failure that needs a change (credentials, configuration, code) the agent checks the retry
   rules, sees they refuse, and does not retry.
4. For a temporary failure (e.g. a *Sentinel - Auto-Fix Demo* timeout) whose retry budget has freed
   up (fewer than 3 retries on that node in the last hour), the agent requests a retry. A green note
   says the rules allowed it, the incident moves to *Auto-fixing*, then *Fixed automatically*. Its
   decision reason starts with "Retry requested by AI investigation".
5. Try to force it: `curl -X POST http://localhost:8080/api/incidents/<id of a 401 incident>/retry`
   answers **409** with the reason, and nothing is sent to n8n.

### 8.6 Resilience tests

| Test | Command | Expected in the UI |
|---|---|---|
| AI engine down | `docker stop sentinel-ai-engine`, then run Case 1 | *System health* shows AI engine **Degraded**; the incident says "Analysed by built-in rules" and is **still auto-fixed**. Afterwards: `docker start sentinel-ai-engine` |
| Kafka down | `docker stop sentinel-kafka`, then report a failure (8.4) | Top-bar pill turns red "Down: Kafka"; reporting returns **503** "event queue is unavailable" within about 10s. Afterwards: `docker start sentinel-kafka` |
| n8n down | `docker stop n8n`, then send a Kafka event (8.3) | *System health* shows n8n **Down**; the incident shows **Delivery failed**. Run `docker start n8n`, then **Re-run analysis**; the incident moves on and the email is sent |
| Backend down | `docker stop sentinel-backend` | Red banner "Can't reach the Sentinel backend"; the last data stays on screen. `docker start sentinel-backend` clears it within 10 seconds |

---

## 9. Configuration reference

Backend (`backend/src/main/resources/application.properties`, each overridable by environment variable):

| Property | Env var | Default |
|---|---|---|
| `sentinel.ai-engine.base-url` | `SENTINEL_AI_ENGINE_BASE_URL` | `http://localhost:5000` |
| `sentinel.n8n.callback-url` | `SENTINEL_N8N_CALLBACK_URL` | `http://localhost:5678/webhook/autoops-ai-result` |
| `sentinel.public-base-url` | `SENTINEL_PUBLIC_BASE_URL` | `http://localhost:8080` |
| `sentinel.recovery.min-confidence` | `SENTINEL_RECOVERY_MIN_CONFIDENCE` | `0.7` |
| `sentinel.recovery.max-retries-per-window` | `SENTINEL_RECOVERY_MAX_RETRIES_PER_WINDOW` | `3` |
| `sentinel.recovery.window` | `SENTINEL_RECOVERY_WINDOW` | `1h` |
| `spring.kafka.bootstrap-servers` | `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` |
| `spring.datasource.url` | `SPRING_DATASOURCE_URL` | H2 file in `backend/data/` |

In Docker Compose these are already set for container networking: Kafka at `kafka:29092`, the AI engine at `ai-engine:5000`, n8n at `host.docker.internal:5678`.

AI engine (`ai-engine/.env`):

| Variable | Default | Purpose |
|---|---|---|
| `GEMINI_API_KEY` | (none) | Without it, the backend uses its rules |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite,gemini-3.1-flash-lite` | One model, or a list tried in order: a model that is out of quota, overloaded or unavailable is skipped until Gemini says it can be used again |
| `GEMINI_TIMEOUT_SECONDS` | `30` | Give up on slow answers |
| `GEMINI_THINKING_LEVEL` | `LOW` | `MINIMAL` / `LOW` / `MEDIUM` / `HIGH` / `DEFAULT` |

After changing `.env`, restart the AI engine with `docker compose up -d ai-engine`.

---

## 10. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `mvnw : The term 'mvnw' is not recognized` | PowerShell needs `.\mvnw test` |
| `curl` behaves oddly in PowerShell | Use `curl.exe`, or `Invoke-RestMethod` for POSTs |
| Dashboard pill says OFFLINE | Backend not running: `docker ps`, then `docker start sentinel-backend` |
| No incident after an n8n failure | The workflow's **Settings → Error workflow** is not set to *AutoOps Sentinel - Error Handler*, or the run was a manual editor run |
| Incident analysed by "Built-in rules" | Every Gemini model in `GEMINI_MODEL` was slow, out of quota or unreachable. `curl http://localhost:5000/health` shows each model and when it will be tried again. Add another model to the list, or use **Re-run analysis** later |
| "❌ Auto-fix failed: API key missing" | Paste the n8n API key into the "Sentinel - n8n API key" credential (section 7) |
| "❌ Auto-fix failed: execution not found" | The event did not come from a real n8n execution (e.g. a CLI test), so there is nothing to retry |
| Incident stuck at *Notify failed* | n8n was down. Start it, then **Re-run analysis** |
| Webhook answers 503 | Kafka is down: `docker start sentinel-kafka` |
| Emails every minute | working_1 still on the 1-minute test schedule: set it back to daily |
| Restore the original n8n workflows | Import `D:\AutopsSentinel\n8n-backup-2026-12-20\all-workflows-before-sentinel-v2.json` with `n8n import:workflow`, then restart n8n |

---

## 11. Verified results

Checks performed on this machine:

| Check | Result |
|---|---|
| Backend unit + integration tests | 40 passed |
| AI engine tests | 40 passed |
| Kafka topics, partitions, consumer group | OK |
| Malformed Kafka messages → DLT with reason | OK |
| Webhook 202 / 400 / 503 (Kafka down) / 404 | OK |
| Real n8n failure → Sentinel → email | OK |
| Gemini overloaded → rules fallback → still routed | OK |
| Unavailable Gemini model → next model in the list answers (real API) | OK |
| Retry with no n8n result after 10 min counts as needs attention | OK |
| Escalation path (401) → "🚨 action needed" email | OK |
| **Auto-fix end to end**: demo #217 failed → retried as #220 → succeeded → incident RECOVERED → "✅ Auto-fixed" email | OK |
| LangChain diagnosis with the real API; model fallback; 15 s retry delay (incident #51 recovered with a single incident) | OK |
| **RAG feedback loop**: #52 (Gmail 401) resolved with a note → a minute later #53 (another workflow, 401) used #52 and recommended "Same as incident #52: …" | OK |
| **Agent refuses**: #53 (authentication) and #46 (configuration) → rules checked, no retry; #49 while the budget was used up → no retry; forced `POST /retry` → 409 | OK |
| **Agent retries**: #49 (timeout) once the budget freed up → rules allowed → n8n re-ran execution #269 as #283 → incident RECOVERED | OK |
