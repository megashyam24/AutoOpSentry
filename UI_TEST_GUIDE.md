# AutoOps Sentinel: step-by-step test guide

Work through the sections in order. Each step says what to do and what you should see. Tick the box when it matches.
Plan on about 30 minutes for everything. The core checks (sections 0–4) take about 10.

---

## 0. Start everything

1. Start **Docker Desktop** and wait until it says *Engine running*.
2. Open **Command Prompt** or **PowerShell** in `D:\AutopsSentinel\AutoOpSentry` and run:

   ```
   docker start n8n
   docker compose up -d
   ```

3. Check the containers:

   ```
   docker ps --format "table {{.Names}}\t{{.Status}}"
   ```

- [ ] `sentinel-kafka`, `sentinel-ai-engine` and `sentinel-backend` say **(healthy)**. This takes about 40 seconds after starting.
- [ ] `sentinel-dashboard` and `n8n` say **Up**.

> If you changed backend code, rebuild it first: `docker compose up -d --build backend`.

Keep three browser tabs open for the tests:

| Tab | URL |
|---|---|
| Dashboard | http://localhost:3000/dashboard.html |
| n8n executions | http://localhost:5678 → **Executions** |
| Your inbox | the Gmail account the n8n workflows send from |

---

## 1. Overview screen

Open http://localhost:3000/dashboard.html.

| # | Check | Expected |
|---|---|---|
| 1.1 | Tab title and icon | An amber shield icon. The title is "AutoOps Sentinel · Operations", with a "(6)" style count in front when something needs you |
| 1.2 | Top right pill | Green dot and **All systems operational** |
| 1.3 | Under the page title | Green dot and "Live · updated just now". It keeps updating every 10 seconds |
| 1.4 | **Needs your attention** card (left) | A large number (escalated failures, alerts n8n didn't accept, and retries with no result after 10 minutes), with a list underneath of which workflows they came from. The *Incidents* menu badge shows the same number. Click **Review incidents**: the Incidents page opens on the *Needs attention* filter |
| 1.5 | Four stat tiles | *Fixed automatically*, *Auto-fix success rate* (with a green bar), *Avg time to recover*, *Failures caught* |
| 1.6 | **How Sentinel handled every failure** | Detected → Diagnosed (AI vs rules split) → Retried automatically → a green *Fixed automatically* box and an orange *Sent to a person* box. Detected should equal Diagnosed |
| 1.7 | **Failures per day** | Stacked bars for the last 14 days, with a summary line ("N failures in the last 14 days · M fixed automatically"). Hover a bar: a tooltip shows the day's numbers |
| 1.8 | Table view | Click the small table icon in the chart's corner: the same numbers appear as a table. Click again to get the chart back |
| 1.9 | **What is failing** | Bars by category with counts, and "X% of failures were temporary and could be retried". Hover a bar: the tooltip says whether that category can be auto-retried |
| 1.10 | **System health** | Sentinel backend, Kafka, AI engine and n8n, each with a green **Operational** badge |
| 1.11 | **Latest activity** | The 5 newest failures with their outcome. Click one: its detail panel opens |
| 1.12 | Footer | "AutoOps Sentinel v2 …" and the backend address `http://localhost:8080` |

---

## 2. Incidents screen

Click **Incidents** in the top menu.

| # | Check | Expected |
|---|---|---|
| 2.1 | Table | Columns: Status, Workflow (with the failing node underneath), Category, Severity, Decision, Analysis (AI or rules, with confidence), Detected |
| 2.2 | Status badges | Green **Auto-fixed**, orange **Needs attention**, blue spinning **Auto-fixing** (only while a retry is running), yellow **Retry unconfirmed** (n8n never reported back within 10 minutes), grey **Resolved** |
| 2.3 | Filters | Click *Needs attention*, *Auto-fixing*, *Fixed automatically*, *Resolved*, then *All*. The table changes each time |
| 2.4 | Search | Type `Job` in *Search workflow*: only AI Job Finder rows remain. Clear it |
| 2.5 | Severity | Choose *High*: only High rows remain. Set it back to *Any severity* |
| 2.6 | Paging | With more than 12 incidents, **Older** / **Newer** move between pages. "1–12 of N" updates |
| 2.7 | Keyboard | Press Tab to reach a row, then Enter: the detail panel opens |

---

## 3. Incident detail panel

Click an **Auto-fixed** row.

| # | Check | Expected |
|---|---|---|
| 3.1 | Header | "Incident #N" and "Execution N" chips; the workflow name · node |
| 3.2 | Badges | Status, severity, category, and "Temporary" for retryable categories |
| 3.3 | Story | Four steps with times: **Failure detected → Diagnosed → Decided to retry automatically → Fixed automatically** |
| 3.4 | How to fix it | The amber box with the recommendation |
| 3.5 | Facts | Root cause, *Why Sentinel decided this*, Outcome note ("Retried execution #X automatically; the new run #Y succeeded."), and a confidence bar with a percentage |
| 3.6 | Error | The raw n8n error. **Copy** shows "Error copied to clipboard" |
| 3.7 | Links | **Open execution in n8n** opens that execution in n8n. **Raw JSON** shows the API record |
| 3.8 | Address bar | The URL ends in `#incident/N`. Copy it into a new tab: the same panel opens directly |
| 3.9 | Closing | Press **Escape**, click ✕, or click the dimmed page: the panel closes |
| 3.10 | No actions on closed incidents | Auto-fixed and resolved incidents have no Resolve / Re-run buttons |

Now open a **Needs attention** row:

- [ ] The last step is orange **Waiting for a person**.
- [ ] The bottom has a note box, **Re-run analysis** and **Mark resolved**.

Open a **Retry unconfirmed** row (e.g. *My Test*):

- [ ] The last step is **No result from n8n**, telling you to check the execution and then mark it resolved.

---

## 4. Real case: a temporary failure fixed automatically

1. In a new tab, open **http://localhost:5678/webhook/sentinel-autofix-demo**.
   It shows `{"message":"Workflow was started"}`.
2. Go back to the dashboard and wait 30–45 seconds. There's no need to refresh.

| Where | Expected |
|---|---|
| Overview | *Failures caught* and *Fixed automatically* each go up by 1; today's bar in *Failures per day* grows in blue; the top *Latest activity* item is a green **Auto-fixed** "Sentinel - Auto-Fix Demo" |
| Incidents | The new row goes **Analyzing → Auto-fixing → Auto-fixed** |
| Detail panel | All four steps green, ending in **Fixed automatically** |
| n8n Executions | Demo (error) → AutoOps Sentinel - Error Handler → AI Result Handler → Demo again in **retry** mode (success) |
| Inbox | **"✅ Auto-fixed: Sentinel - Auto-Fix Demo recovered"** |

---

## 5. Real case: a permanent failure sent to you with the fix

Report a credential failure straight to the backend (PowerShell):

```powershell
Invoke-RestMethod -Method Post http://localhost:8080/api/events/workflow-failed -ContentType "application/json" -Body '{"workflow":"Guide Test","executionId":"guide-1","node":"Gmail","error":"401 Unauthorized: invalid_grant"}'
```

Command Prompt equivalent:

```cmd
curl.exe -X POST http://localhost:8080/api/events/workflow-failed -H "Content-Type: application/json" -d "{\"workflow\":\"Guide Test\",\"executionId\":\"guide-1\",\"node\":\"Gmail\",\"error\":\"401 Unauthorized: invalid_grant\"}"
```

| Where | Expected |
|---|---|
| Terminal | `status: accepted` |
| Overview (within ~15 s) | *Needs your attention* goes up by 1 and "Guide Test" appears in its list; the *Incidents* menu count goes up |
| Incidents | "Guide Test" row: **Needs attention**, category *Authentication*, decision *Sent to a person* |
| Inbox | **"🚨 Guide Test failed - action needed"** with the cause and the fix |

### 5b. Resolve it

1. Open the *Guide Test* incident.
2. Type a note, e.g. `Reconnected the Gmail credential`, and click **Mark resolved**.

- [ ] A toast says "Incident marked resolved".
- [ ] The status becomes **Resolved** and the last step is "Resolved by a person". The action buttons disappear.
- [ ] Back on the overview, *Needs your attention* goes down by 1.
- [ ] The *Resolved* filter on Incidents shows it.

### 5c. Re-run analysis

Open any **Needs attention** incident analysed by *Rules* and click **Re-run analysis**.

- [ ] A toast says "Analysis re-run requested". Within a few seconds the panel refreshes, usually with an AI diagnosis, and a new email arrives.

### 5d. The AI learns from your fix (RAG)

Do this after **5b**, so *Guide Test* is resolved with your note. Wait one minute (the AI engine
refreshes its history every 60 seconds), then report the same kind of failure from another workflow:

```powershell
Invoke-RestMethod -Method Post http://localhost:8080/api/events/workflow-failed -ContentType "application/json" -Body '{"workflow":"Guide Test 2","executionId":"guide-2","node":"Send email","error":"401 Unauthorized: invalid_grant"}'
```

Open the *Guide Test 2* incident.

- [ ] The *Diagnosed* step says "using N similar past incident(s)".
- [ ] **How to fix it** names your incident, e.g. "Same as incident #N: Reconnected the Gmail credential".
- [ ] **Similar past incidents the AI used** lists *Guide Test* with "Fixed by a person: Reconnected the Gmail credential". Clicking it opens that incident.

### 5e. Investigate with the AI agent

Open the *Guide Test 2* incident (still **Needs attention**).

1. In **AI investigation**, click **Investigate with AI**. The button shows "Investigating…" for 5 to 30 seconds.

- [ ] A toast says "Investigation done".
- [ ] The answer has four parts: *What happened*, *Evidence* (naming incidents as #N), *What to do*, *Retry*.
- [ ] *Retry* says no retry was requested because authentication failures need a change.
- [ ] **Steps the agent took** opens a list of tool calls, for example *Read incident details*, *Looked up similar fixed incidents*, *Checked the retry rules*, each with its arguments and result.
- [ ] The incident is still **Needs attention**: nothing was retried.

Now an incident the rules may retry. Open a *Sentinel - Auto-Fix Demo* incident that **Needs attention**
(a timeout) and click **Investigate with AI**.

- [ ] If that node had fewer than 3 retries in the last hour, a green note says the agent asked for a retry and the rules allowed it. The status moves to **Auto-fixing**, then **Auto-fixed**, and *Why Sentinel decided this* starts with "Retry requested by AI investigation".
- [ ] If it had 3 already, *Retry* explains the retry budget is used up and nothing changes. Try again after an hour.

The rules can't be skipped, even directly (Command Prompt; use the *Guide Test 2* incident number):

```cmd
curl.exe -X POST http://localhost:8080/api/incidents/<N>/retry
```

- [ ] The answer is HTTP **409** with `"reason":"Authentication failures do not fix themselves on retry"`.

---

## 6. Job Finder page

Open http://localhost:3000/index.html (or click **Job Finder** in the menu).

| # | Check | Expected |
|---|---|---|
| 6.1 | Layout | Upload card and *Recent failures in this workflow* on the left; *Protected by Sentinel* on the right; footer at the bottom |
| 6.2 | Top right pill | "Sentinel is watching" with a green dot |
| 6.3 | Wrong file | Choose a `.txt` or `.png` file: a yellow message says it isn't a PDF |
| 6.4 | Drag and drop | Drag a PDF onto the box: it turns amber while hovering, then shows the file name and size |
| 6.5 | No file | Reload the page and click **Find jobs** with no file chosen: "Choose a PDF resume first." |
| 6.6 | Send | Choose a PDF and click **Find jobs**: the steps move to *Run workflow*, then *Results by email*, with a green "The Job Finder workflow is running…" message |
| 6.7 | Protection numbers | *fixed automatically*, *auto-fix success* and *avg time to recover* match the dashboard tiles |
| 6.8 | History | The Job Finder's own failures with their outcomes. Clicking one opens it in the dashboard |
| 6.9 | n8n stopped | Run `docker stop n8n`, then **Find jobs**: a red message says n8n can't be reached, with a *See incidents* link. Then run `docker start n8n` |

---

## 7. Theme, phone and screen sizes

| # | Check | Expected |
|---|---|---|
| 7.1 | Theme toggle | Click the sun/moon icon: the whole page switches between dark and light, and the charts stay readable |
| 7.2 | Remembered | Reload the page or open the other page: the theme you chose stays |
| 7.3 | Forced theme | Add `?theme=light` or `?theme=dark` to any URL |
| 7.4 | Phone size | Press **F12** → the phone/tablet icon → pick an iPhone. Nothing runs off the right edge, cards stack in one column, and the table keeps Status, Workflow and Detected |
| 7.5 | Laptop size | Resize the window narrower: the stat tiles go from three columns to two to one, and the charts redraw to fit |

---

## 8. When things break (resilience)

Run each command, check the dashboard, then undo it.

| # | Do | Expected on the dashboard | Undo |
|---|---|---|---|
| 8.1 | `docker stop sentinel-ai-engine` | Within 20 s: pill turns yellow "Degraded: AI engine"; *System health* shows AI engine **Degraded** ("built-in rules in use"). Run section 4 again: still **Auto-fixed**, and the panel says "Analysed by built-in rules" | `docker start sentinel-ai-engine` |
| 8.2 | `docker stop sentinel-kafka` | Pill turns red "Down: Kafka"; Kafka shows **Down**. The section 5 command now returns an error (503 "event queue is unavailable") | `docker start sentinel-kafka` |
| 8.3 | `docker stop n8n` | n8n shows **Down** ("alerts and retries are paused") | `docker start n8n` |
| 8.4 | `docker stop sentinel-backend` | A red banner "Can't reach the Sentinel backend"; the last numbers stay on screen | `docker start sentinel-backend`. The banner disappears within about 10 s of the backend being healthy |
| 8.5 | Gemini model fallback: open http://localhost:5000/health | `gemini.state` is `OK` and `models` lists each model with `available: true`. If a model runs out of free quota, it shows `available: false` with the reason and when it will be tried again, and analyses continue on the next model. Only when every model is refused does *System health* show AI engine **Degraded** | Nothing to undo |

---

## 9. Automated tests (optional)

```powershell
cd D:\AutopsSentinel\AutoOpSentry\backend
.\mvnw test
```

- [ ] `Tests run: 40, Failures: 0, Errors: 0`. Error lines in the log are expected: some tests simulate Kafka and n8n being down.

```powershell
cd D:\AutopsSentinel\AutoOpSentry\ai-engine
python -m pytest -q
```

- [ ] `40 passed` (install the test tools first with `pip install -r requirements-dev.txt`)

---

## 10. Stop everything

```
docker compose stop
docker stop n8n
```

Then quit Docker Desktop if you like. Your data (incidents, Kafka, n8n workflows) is kept for next time.

---

### If something doesn't match

| Symptom | Fix |
|---|---|
| Dashboard shows old numbers or no new fields | Hard-refresh with **Ctrl+F5**; if you changed backend code, run `docker compose up -d --build backend` |
| Red "can't reach backend" banner right after starting | The backend needs about 40 s to become healthy; wait and it clears by itself |
| An incident stays **Auto-fixing** | After 10 minutes it changes to **Retry unconfirmed**. Check the run in n8n **Executions**, then **Mark resolved** |
| No emails | In n8n, open *AutoOps Sentinel - AI Result Handler* and check that the Gmail credential is connected |
