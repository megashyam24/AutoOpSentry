# Changelog

## 2.0.0 (2026-12-25)

The first complete release of AutoOps Sentinel: every failed n8n workflow is caught, diagnosed,
and either fixed automatically or sent to a person with the fix.

### Failure handling
- n8n failures are reported to the backend, queued on Kafka (3 partitions, dead-letter topic for
  malformed messages) and stored as incidents, with duplicate deliveries processed once.
- Diagnosis by Gemini with structured output; built-in rules take over when the AI is not
  configured, slow, out of quota or unreachable.
- `GEMINI_MODEL` accepts a list of models. A model that is out of quota, overloaded or retired is
  skipped until Gemini says it can be used again, and the next model answers.
- Automatic retry only when it is safe: a temporary category, judged recoverable, not critical,
  confidence of at least 0.7, and within a budget of 3 retries per workflow and node per hour.
- n8n retries the failed execution through its API and reports the outcome back; recovery and
  escalation emails include the cause and the recommended fix.

### Operations dashboard
- Overview: what needs your attention and from which workflows, auto-fix count, success rate and
  average time to recover, how every failure was handled, a 14-day outcome trend, failures by
  category, live system health and the latest activity.
- "Needs attention" means escalated, an alert n8n did not accept, or a retry with no result after
  10 minutes; the count, breakdown and filter agree.
- Incidents: outcome filters, search, severity, paging, deep links to each incident, and a detail
  panel with the lifecycle, fix, root cause, decision reason, confidence, the n8n error, and
  Resolve / Re-run actions.
- Light and dark themes, chart tooltips and table views, responsive down to phone width.

### AI Job Finder demo app
- Drag-and-drop resume upload with progress steps, the workflow's recent failures, and a live
  "Protected by Sentinel" panel.

### API
- `POST /api/events/workflow-failed`
- `GET /api/incidents` with `status` (one or more), `severity`, `workflow`, `open`, `attention`, paging
- `GET /api/incidents/stats?tz=`, `GET /api/incidents/{id}`
- `POST /api/incidents/{id}/recovery-result`, `/resolve`, `/reprocess`
- `GET /api/system/status` (backend, Kafka, AI engine with real Gemini state, n8n)

### Running and testing
- Docker Compose for Kafka, AI engine, backend and dashboard; generated n8n workflows in `n8n/`.
- 32 backend tests and 16 AI engine tests.
- Guides: [PROJECT_GUIDE.md](PROJECT_GUIDE.md) and [UI_TEST_GUIDE.md](UI_TEST_GUIDE.md).
