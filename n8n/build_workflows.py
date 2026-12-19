"""Builds the AutoOps Sentinel v2 n8n workflows from an n8n export.

    python build_workflows.py <export.json> <output_dir> <alert_email>

<export.json> comes from `n8n export:workflow --all`. The script keeps your node ids,
credentials and webhook paths, applies the v2 changes, and writes one file per workflow
ready for `n8n import:workflow --separate --input=<output_dir>`:

* AutoOps Sentinel - Error Handler      also sends workflowId and executionUrl
* AutoOps Sentinel - Error Handler V1   JSON body built with JSON.stringify (quotes no longer
                                        break it); no longer its own error workflow
* AutoOps Sentinel - AI Result Handler  RETRY -> retries the execution through the n8n API,
                                        reports the outcome to Sentinel, mails the result;
                                        ESCALATE -> mails the alert with the AI's fix
* Sentinel - Auto-Fix Demo (new)        simulates a partner API that is down for a few seconds:
                                        the run fails, Sentinel's automatic retry succeeds
* Credential "Sentinel - n8n API key"   Header Auth placeholder; paste your n8n API key into it
"""

import json
import sys
import uuid
from pathlib import Path

ERROR_HANDLER_ID = "WsDw7duktgS1AR48"
ERROR_HANDLER_V1_ID = "9OAlPj8jYRvPahBn"
RESULT_HANDLER_ID = "A0UUW1bWq7DOT7EQ"
DEMO_ID = "sntlAutoFixDemo1"
API_CREDENTIAL = {"id": "sntlApiKey000001", "name": "Sentinel - n8n API key"}
DASHBOARD_URL = "http://localhost:3000/dashboard.html"
N8N_API = "http://localhost:5678/api/v1"  # n8n calling itself, from inside its container


# --------------------------------------------------------------------------- email

# Shared by both Code nodes: turns the Sentinel callback into display-ready, HTML-escaped fields.
FIELDS_JS = r"""
const esc = (v) => String(v ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const human = (v) => String(v || 'unknown').toLowerCase().replace(/_/g, ' ');
function fields(b) {
  const a = b.analysis || (b.aiResult && b.aiResult.analysis) || {};
  return {
    workflow: esc(b.workflow),
    workflowRaw: String(b.workflow || 'Workflow'),
    executionId: esc(b.executionId),
    node: esc(b.node),
    error: esc(b.error),
    severity: esc(a.severity || 'UNKNOWN'),
    category: esc(human(a.category)),
    confidencePct: Math.round((Number(a.confidence) || 0) * 100) + '%',
    analysedBy: a.source === 'RULES' ? 'Built-in rules (AI unavailable)' : 'AI',
    rootCause: esc(a.rootCause || 'Not available'),
    recommendation: esc(a.recommendation || 'Open the execution in n8n and inspect the failed node.'),
    decisionReason: esc(b.decisionReason),
    executionUrl: /^https?:\/\//i.test(b.executionUrl || '') ? b.executionUrl : '',
    incidentId: b.incidentId,
    recoveryCallbackUrl: b.recoveryCallbackUrl,
  };
}
"""

PREPARE_ALERT_JS = FIELDS_JS + r"""
const f = fields($json.body || {});
return [{ json: { ...f,
  subject: `🚨 ${f.workflowRaw} failed - action needed (${f.severity})`,
  headline: 'Workflow failure: action needed',
  subtitle: 'Sentinel analysed this failure. A retry will not fix it, so it needs you.',
  accent: '#ef6b6b',
  statusLabel: 'ESCALATED TO YOU',
  outcomeTitle: 'WHY IT WAS NOT AUTO-FIXED',
  outcomeText: f.decisionReason,
} }];
"""

EVALUATE_RETRY_JS = FIELDS_JS + r"""
const b = $('Webhook').item.json.body || {};
const f = fields(b);
const res = $json;
const code = res.statusCode;
const body = (res.body && typeof res.body === 'object') ? res.body : {};
let ok = false;
let note;
if (code === 200 && (body.status === 'success' || (body.finished === true && body.status !== 'error'))) {
  ok = true;
  note = `Retried execution #${b.executionId} automatically; the new run #${body.id} succeeded.`;
} else if (code === 401 || code === 403) {
  note = 'Could not retry: the n8n API key is missing or invalid. Paste it into the "Sentinel - n8n API key" credential in n8n.';
} else if (code === 404) {
  note = `Could not retry: execution #${b.executionId} was not found (its data may not have been saved).`;
} else if (code === 409) {
  note = `Could not retry: n8n refused (execution #${b.executionId} is still running or was already retried).`;
} else if (code === 200) {
  note = `Retried automatically as execution #${body.id}, but it ended with status "${body.status}".`;
} else {
  note = 'Could not retry: ' + ((res.error && res.error.message) || ('n8n API answered HTTP ' + code));
}
return [{ json: { ...f,
  retrySuccess: ok,
  retryNote: note,
  subject: ok ? `✅ Auto-fixed: ${f.workflowRaw} recovered` : `❌ Auto-fix failed: ${f.workflowRaw} needs attention`,
  headline: ok ? 'Failure fixed automatically' : 'Automatic fix failed: action needed',
  subtitle: ok ? 'Sentinel detected a temporary failure, retried it, and the retry succeeded. No action needed.'
               : 'Sentinel judged this failure temporary and retried it, but that did not fix it.',
  accent: ok ? '#57c98a' : '#ef6b6b',
  statusLabel: ok ? 'RECOVERED' : 'ESCALATED TO YOU',
  outcomeTitle: 'WHAT SENTINEL DID',
  outcomeText: esc(note),
} }];
"""


def email_html(ref: str) -> str:
    """The alert email as an n8n expression. `ref` points at the Code node output."""
    def v(field):
        return "{{ " + ref + "." + field + " }}"

    def section(label, body, color="#dbe3ee"):
        return f"""
      <div style="margin-top:18px;">
        <div style="font-size:11px;color:#64748b;letter-spacing:.5px;margin-bottom:7px;">{label}</div>
        <div style="font-size:14px;line-height:1.6;color:{color};">{body}</div>
      </div>"""

    button = ('<a href="{{ X }}" style="display:inline-block;margin:0 8px 8px 0;padding:10px 16px;'
              'background:#f0a93a;color:#17130a;border-radius:7px;font-size:13px;font-weight:bold;'
              'text-decoration:none;">LABEL</a>')
    exec_button = ("{{ " + ref + ".executionUrl ? '" +
                   button.replace("{{ X }}", "' + " + ref + ".executionUrl + '").replace("LABEL", "Open execution in n8n")
                   + "' : '' }}")
    dash_button = button.replace("{{ X }}", DASHBOARD_URL).replace("LABEL", "Open Sentinel dashboard").replace(
        "background:#f0a93a;color:#17130a;", "background:#1e293b;color:#e2e8f0;border:1px solid #334155;")

    return f"""=<div style="margin:0;padding:30px 15px;background:#0b1120;font-family:Arial,Helvetica,sans-serif;">
  <div style="max-width:650px;margin:auto;background:#111827;border:1px solid #263244;border-radius:12px;overflow:hidden;color:#e5e7eb;">

    <div style="padding:24px 28px;background:#0f172a;border-bottom:1px solid #263244;">
      <div style="font-size:12px;font-weight:bold;letter-spacing:2px;color:#f0a93a;margin-bottom:8px;">AUTOOPS SENTINEL</div>
      <div style="font-size:23px;font-weight:600;color:#f8fafc;">{v('headline')}</div>
      <div style="margin-top:8px;font-size:13px;color:#94a3b8;">{v('subtitle')}</div>
    </div>

    <div style="margin:24px 28px 18px 28px;padding:16px 18px;background:#1a1f2b;border:1px solid #303a4d;border-left:4px solid {v('accent')};border-radius:8px;">
      <div style="font-size:11px;color:{v('accent')};letter-spacing:1px;margin-bottom:6px;font-weight:bold;">{v('statusLabel')}</div>
      <div style="font-size:17px;font-weight:600;color:#f8fafc;">{v('workflow')}</div>
      <div style="margin-top:10px;font-size:12px;color:#94a3b8;">Execution #{v('executionId')} &nbsp;&bull;&nbsp; Failed node: {v('node')} &nbsp;&bull;&nbsp; Incident #{v('incidentId')}</div>
    </div>

    <div style="padding:0 28px 20px 28px;">
      <div style="font-size:11px;font-weight:bold;letter-spacing:1px;color:#64748b;margin-bottom:8px;">THE ERROR</div>
      <div style="padding:13px 15px;background:#161d2a;border:1px solid #293548;border-radius:7px;font-family:Consolas,monospace;font-size:12px;line-height:1.5;color:#f3b4b4;white-space:pre-wrap;word-break:break-word;">{v('error')}</div>
    </div>

    <div style="margin:0 28px 20px 28px;padding:16px 18px;background:#0f172a;border:1px solid #263244;border-left:4px solid {v('accent')};border-radius:9px;">
      <div style="font-size:11px;font-weight:bold;letter-spacing:1px;color:{v('accent')};margin-bottom:8px;">{v('outcomeTitle')}</div>
      <div style="font-size:14px;line-height:1.6;color:#dbe3ee;">{v('outcomeText')}</div>
    </div>

    <div style="margin:0 28px 24px 28px;padding:20px;background:#0f172a;border:1px solid #263244;border-radius:9px;">
      <div style="font-size:11px;font-weight:bold;letter-spacing:1px;color:#f0a93a;margin-bottom:16px;">&#10022; DIAGNOSIS</div>
      <table width="100%" cellpadding="0" cellspacing="0"><tr>
        <td width="33%" style="vertical-align:top;">
          <div style="font-size:11px;color:#64748b;margin-bottom:6px;">SEVERITY</div>
          <span style="display:inline-block;padding:5px 11px;background:#3a2d16;color:#f6c66d;border-radius:5px;font-size:12px;font-weight:bold;">{v('severity')}</span>
        </td>
        <td width="33%" style="vertical-align:top;">
          <div style="font-size:11px;color:#64748b;margin-bottom:6px;">CATEGORY</div>
          <div style="font-size:14px;font-weight:600;color:#f8fafc;">{v('category')}</div>
        </td>
        <td width="34%" style="vertical-align:top;">
          <div style="font-size:11px;color:#64748b;margin-bottom:6px;">CONFIDENCE</div>
          <div style="font-size:14px;font-weight:600;color:#f8fafc;">{v('confidencePct')}</div>
        </td>
      </tr></table>
      <div style="margin-top:18px;padding-top:4px;border-top:1px solid #263244;"></div>
      {section('ROOT CAUSE', v('rootCause'))}
      {section('HOW TO FIX IT', v('recommendation'), '#f6d28b')}
      <div style="margin-top:14px;font-size:11px;color:#64748b;">Analysed by: {v('analysedBy')}</div>
    </div>

    <div style="padding:0 28px 22px 28px;">{exec_button}{dash_button}</div>

    <div style="padding:16px 28px;background:#0d1422;border-top:1px solid #263244;font-size:11px;color:#64748b;">
      <span style="color:#f0a93a;">&#9679;</span> AutoOps Sentinel
      <span style="float:right;">Self-healing automation monitoring</span>
    </div>
  </div>
</div>"""


# --------------------------------------------------------------------------- builders

def node_by_type(wf, suffix):
    return next(n for n in wf["nodes"] if n["type"].endswith(suffix))


def finalize(wf):
    """Keep only what import needs, with a fresh version so n8n records a new history entry."""
    keep = ("id", "name", "description", "nodes", "connections", "settings", "staticData", "meta", "pinData", "tags")
    out = {k: wf.get(k) for k in keep if k in wf}
    out["active"] = True
    out["versionId"] = str(uuid.uuid4())
    out.setdefault("pinData", {})
    out["tags"] = []
    return out


def build_error_handler(wf):
    http = node_by_type(wf, "httpRequest")
    params = http["parameters"]["bodyParameters"]["parameters"]
    names = {p["name"] for p in params}
    for name, value in (("workflowId", "={{ $json.workflow.id }}"), ("executionUrl", "={{ $json.execution.url }}")):
        if name not in names:
            params.append({"name": name, "value": value})
    return finalize(wf)


def build_error_handler_v1(wf):
    edit = node_by_type(wf, ".set")
    assignments = edit["parameters"]["assignments"]["assignments"]
    names = {a["name"] for a in assignments}
    for name, value in (("workflowId", "={{ $json.workflow.id }}"), ("executionUrl", "={{ $json.execution.url }}")):
        if name not in names:
            assignments.append({"id": str(uuid.uuid4()), "name": name, "value": value, "type": "string"})
    http = node_by_type(wf, "httpRequest")
    # JSON.stringify escapes quotes and newlines in error messages; hand-built JSON broke on them.
    http["parameters"]["jsonBody"] = "={{ JSON.stringify($json) }}"
    wf.setdefault("settings", {}).pop("errorWorkflow", None)
    return finalize(wf)


def build_result_handler(wf, alert_email):
    webhook = node_by_type(wf, "webhook")
    old_gmail = node_by_type(wf, "gmail")
    gmail_credentials = old_gmail["credentials"]
    webhook["position"] = [-200, 100]

    def gmail(node_id, name, ref, position):
        return {
            "id": node_id, "name": name, "type": "n8n-nodes-base.gmail", "typeVersion": 2.2,
            "position": position, "webhookId": str(uuid.uuid4()), "credentials": gmail_credentials,
            "parameters": {
                "sendTo": alert_email,
                "subject": "={{ " + ref + ".subject }}",
                "message": email_html(ref),
                "options": {"appendAttribution": False},
            },
        }

    def code(node_id, name, js, position):
        return {"id": node_id, "name": name, "type": "n8n-nodes-base.code", "typeVersion": 2,
                "position": position, "parameters": {"jsCode": js.strip()}}

    switch = {
        "id": "6f1c2a10-0000-4000-8000-000000000001", "name": "Route by action",
        "type": "n8n-nodes-base.switch", "typeVersion": 3.2, "position": [20, 100],
        "parameters": {
            "mode": "expression",
            "numberOutputs": 2,
            "output": "={{ $json.body.action === 'RETRY' ? 0 : 1 }}",
        },
    }
    retry = {
        "id": "6f1c2a10-0000-4000-8000-000000000002", "name": "Retry execution",
        "type": "n8n-nodes-base.httpRequest", "typeVersion": 4.2, "position": [260, 0],
        "onError": "continueRegularOutput",
        "credentials": {"httpHeaderAuth": API_CREDENTIAL},
        "parameters": {
            "method": "POST",
            "url": "={{ '" + N8N_API + "/executions/' + encodeURIComponent($json.body.executionId) + '/retry' }}",
            "authentication": "genericCredentialType",
            "genericAuthType": "httpHeaderAuth",
            "sendBody": True,
            "specifyBody": "json",
            "jsonBody": '{ "loadWorkflow": true }',
            "options": {
                "response": {"response": {"fullResponse": True, "neverError": True}},
                "timeout": 300000,
            },
        },
    }
    report = {
        "id": "6f1c2a10-0000-4000-8000-000000000004", "name": "Report outcome to Sentinel",
        "type": "n8n-nodes-base.httpRequest", "typeVersion": 4.2, "position": [700, 0],
        "onError": "continueRegularOutput",
        "parameters": {
            "method": "POST",
            "url": "={{ $json.recoveryCallbackUrl }}",
            "sendBody": True,
            "specifyBody": "json",
            "jsonBody": "={{ JSON.stringify({ success: $json.retrySuccess, note: $json.retryNote }) }}",
            "options": {},
        },
    }

    wf["nodes"] = [
        webhook,
        switch,
        retry,
        code("6f1c2a10-0000-4000-8000-000000000003", "Evaluate retry", EVALUATE_RETRY_JS, [480, 0]),
        report,
        gmail("6f1c2a10-0000-4000-8000-000000000005", "Send recovery report",
              "$('Evaluate retry').item.json", [920, 0]),
        code("6f1c2a10-0000-4000-8000-000000000006", "Prepare alert", PREPARE_ALERT_JS, [260, 220]),
        gmail(old_gmail["id"], "Send alert", "$json", [480, 220]),
    ]

    def link(target):
        return [{"node": target, "type": "main", "index": 0}]

    wf["connections"] = {
        webhook["name"]: {"main": [link("Route by action")]},
        "Route by action": {"main": [link("Retry execution"), link("Prepare alert")]},
        "Retry execution": {"main": [link("Evaluate retry")]},
        "Evaluate retry": {"main": [link("Report outcome to Sentinel")]},
        "Report outcome to Sentinel": {"main": [link("Send recovery report")]},
        "Prepare alert": {"main": [link("Send alert")]},
    }
    return finalize(wf)


def build_demo():
    stamp_js = r"""
// Remember when the request came in. A retry reuses this node's saved output, so the
// timestamp stays that of the original run.
return [{ json: { receivedAt: Date.now() } }];
"""
    js = r"""
// Simulates a partner API that is briefly down: it times out during the first seconds after
// the request arrived, then works again. The original run fails; Sentinel's retry, which
// comes after the analysis, succeeds - like a real transient outage.
const OUTAGE_MS = 5000;
const age = Date.now() - $('Stamp request time').first().json.receivedAt;
if (age < OUTAGE_MS) {
  throw new Error('ETIMEDOUT: request to api.partner-service.io timed out after 30000ms (simulated outage)');
}
return [{ json: { ok: true, message: 'Partner API answered normally', secondsAfterRequest: Math.round(age / 1000) } }];
"""
    return {
        "id": DEMO_ID,
        "name": "Sentinel - Auto-Fix Demo",
        "active": True,
        "versionId": str(uuid.uuid4()),
        "settings": {"executionOrder": "v1", "errorWorkflow": ERROR_HANDLER_ID,
                     "saveDataErrorExecution": "all", "saveDataSuccessExecution": "all"},
        "staticData": None, "pinData": {}, "tags": [], "meta": None,
        "nodes": [
            {"id": "7a2d3b20-0000-4000-8000-000000000001", "name": "Start demo",
             "type": "n8n-nodes-base.webhook", "typeVersion": 2.1, "position": [0, 0],
             "webhookId": "7a2d3b20-0000-4000-8000-0000000000aa",
             "parameters": {"path": "sentinel-autofix-demo", "httpMethod": "GET", "options": {}}},
            {"id": "7a2d3b20-0000-4000-8000-000000000003", "name": "Stamp request time",
             "type": "n8n-nodes-base.code", "typeVersion": 2, "position": [220, 0],
             "parameters": {"jsCode": stamp_js.strip()}},
            {"id": "7a2d3b20-0000-4000-8000-000000000002", "name": "Call partner API",
             "type": "n8n-nodes-base.code", "typeVersion": 2, "position": [440, 0],
             "parameters": {"jsCode": js.strip()}},
        ],
        "connections": {
            "Start demo": {"main": [[{"node": "Stamp request time", "type": "main", "index": 0}]]},
            "Stamp request time": {"main": [[{"node": "Call partner API", "type": "main", "index": 0}]]},
        },
    }


def build_credential():
    return [{
        "id": API_CREDENTIAL["id"],
        "name": API_CREDENTIAL["name"],
        "type": "httpHeaderAuth",
        "data": {"name": "X-N8N-API-KEY", "value": "PASTE-YOUR-N8N-API-KEY-HERE"},
    }]


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    export_path, out_dir, alert_email = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
    workflows = {w["id"]: w for w in json.loads(export_path.read_text(encoding="utf-8"))}

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "workflows").mkdir(exist_ok=True)
    built = {
        "error-handler.json": build_error_handler(workflows[ERROR_HANDLER_ID]),
        "error-handler-v1.json": build_error_handler_v1(workflows[ERROR_HANDLER_V1_ID]),
        "ai-result-handler.json": build_result_handler(workflows[RESULT_HANDLER_ID], alert_email),
        "autofix-demo.json": build_demo(),
    }
    for name, wf in built.items():
        (out_dir / "workflows" / name).write_text(json.dumps(wf, indent=2, ensure_ascii=False), encoding="utf-8")
    (out_dir / "credential-n8n-api-key.json").write_text(json.dumps(build_credential(), indent=2), encoding="utf-8")
    print("Built:", ", ".join(f"{wf['name']} ({wf['id']})" for wf in built.values()))


if __name__ == "__main__":
    main()
