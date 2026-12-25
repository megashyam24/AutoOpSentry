import logging
import os

from dotenv import load_dotenv
from flask import Flask, jsonify, request

load_dotenv()

from services import agent, ai_service  # noqa: E402  (needs the environment loaded first)

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO"),
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
log = logging.getLogger("ai-engine")

REQUIRED_FIELDS = ("workflow", "error")

app = Flask(__name__)


@app.get("/health")
def health():
    return jsonify({
        "status": "UP",
        "aiConfigured": ai_service.is_configured(),
        "model": ai_service.model_name(),
        "gemini": ai_service.status(),
        "knowledge": ai_service.knowledge.default().status(),
    })


@app.post("/analyze")
def analyze():
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return jsonify({"error": "Request body must be a JSON object"}), 400

    for field in REQUIRED_FIELDS:
        value = data.get(field)
        if not isinstance(value, str) or not value.strip():
            return jsonify({"error": f"Missing field: {field}"}), 400

    workflow = data["workflow"]
    execution_id = str(data.get("executionId") or "unknown")
    node = str(data.get("node") or "unknown")
    workflow_id = data.get("workflowId")

    try:
        analysis = ai_service.analyze_workflow_failure(
            workflow, execution_id, node, data["error"], workflow_id
        )
    except ai_service.AiNotConfigured as e:
        log.warning("Analysis requested but AI is not configured: %s", e)
        return jsonify({"error": "AI is not configured", "details": str(e)}), 503
    except ai_service.AiUnavailable as e:
        log.error("AI analysis failed for execution %s: %s", execution_id, e)
        return jsonify({"error": "AI analysis failed", "details": str(e)}), 502

    log.info("Execution %s: %s / %s (confidence %.2f)", execution_id,
             analysis["severity"], analysis["category"], analysis["confidence"])
    return jsonify({
        "workflow": workflow,
        "executionId": execution_id,
        "model": analysis.pop("model", None),
        "similarIncidents": analysis.pop("similarIncidents", []),
        "analysis": analysis,
    })


@app.post("/investigate")
def investigate():
    """Runs the investigation agent on one incident; the backend calls this when a person asks."""
    data = request.get_json(silent=True)
    incident_id = data.get("incidentId") if isinstance(data, dict) else None
    if isinstance(incident_id, bool) or not isinstance(incident_id, int) or incident_id <= 0:
        return jsonify({"error": "incidentId must be a positive integer"}), 400

    try:
        result = agent.investigate(incident_id)
    except ai_service.AiNotConfigured as e:
        return jsonify({"error": "AI is not configured", "details": str(e)}), 503
    except agent.AgentError as e:
        return jsonify({"error": "Cannot investigate", "details": str(e)}), 404 if "not found" in str(e) else 502
    except ai_service.AiUnavailable as e:
        log.error("Investigation of incident %s failed: %s", incident_id, e)
        return jsonify({"error": "AI investigation failed", "details": str(e)}), 502

    log.info("Incident %s investigated with %s: %d tool calls, retry requested: %s", incident_id,
             result["model"], result["toolCalls"], result["retryRequested"])
    return jsonify(result)


if __name__ == "__main__":
    app.run(
        host="0.0.0.0",
        port=int(os.getenv("PORT", "5000")),
        debug=os.getenv("FLASK_DEBUG", "false").lower() == "true",
    )
