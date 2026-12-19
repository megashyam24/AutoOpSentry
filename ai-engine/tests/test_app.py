import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import app as app_module  # noqa: E402
from services import ai_service  # noqa: E402

VALID = {"workflow": "Job Finder", "executionId": "42", "node": "Gmail", "error": "429 Too Many Requests"}


@pytest.fixture
def client():
    app_module.app.config["TESTING"] = True
    return app_module.app.test_client()


def test_health_reports_configuration(client, monkeypatch):
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    body = client.get("/health").get_json()
    assert body["status"] == "UP"
    assert body["aiConfigured"] is False


@pytest.mark.parametrize("payload", [None, [], {"workflow": "x"}, {"workflow": "  ", "error": "e"}])
def test_rejects_invalid_requests(client, payload):
    response = client.post("/analyze", json=payload)
    assert response.status_code == 400


def test_returns_503_without_api_key(client, monkeypatch):
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    response = client.post("/analyze", json=VALID)
    assert response.status_code == 503


def test_returns_analysis(client, monkeypatch):
    def fake(workflow, execution_id, node, error, workflow_id=None):
        assert (workflow, execution_id, node) == ("Job Finder", "42", "Gmail")
        return {"rootCause": "Rate limited", "severity": "MEDIUM", "category": "RATE_LIMIT",
                "recommendation": "Retry later", "recoverable": True, "confidence": 0.9}

    monkeypatch.setattr(ai_service, "analyze_workflow_failure", fake)
    response = client.post("/analyze", json=VALID)

    assert response.status_code == 200
    body = response.get_json()
    assert body["executionId"] == "42"
    assert body["analysis"]["category"] == "RATE_LIMIT"


def test_optional_fields_default(client, monkeypatch):
    seen = {}

    def fake(workflow, execution_id, node, error, workflow_id=None):
        seen.update(execution_id=execution_id, node=node)
        return {"rootCause": "x", "severity": "LOW", "category": "UNKNOWN",
                "recommendation": "y", "recoverable": False, "confidence": 0.1}

    monkeypatch.setattr(ai_service, "analyze_workflow_failure", fake)
    assert client.post("/analyze", json={"workflow": "wf", "error": "boom"}).status_code == 200
    assert seen == {"execution_id": "unknown", "node": "unknown"}


def test_ai_failure_maps_to_502(client, monkeypatch):
    def fail(*args, **kwargs):
        raise ai_service.AiUnavailable("Gemini API error 500")

    monkeypatch.setattr(ai_service, "analyze_workflow_failure", fail)
    assert client.post("/analyze", json=VALID).status_code == 502


def test_service_uses_structured_output_and_clamps_confidence(monkeypatch):
    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    captured = {}

    class FakeModels:
        def generate_content(self, model, contents, config):
            captured.update(model=model, contents=contents, config=config)
            parsed = ai_service.FailureAnalysis(
                rootCause="Rate limited", severity="MEDIUM", category="RATE_LIMIT",
                recommendation="Retry", recoverable=True, confidence=1.7)
            return SimpleNamespace(parsed=parsed, text=None)

    monkeypatch.setattr(ai_service, "_client", lambda: SimpleNamespace(models=FakeModels()))
    result = ai_service.analyze_workflow_failure("wf", "1", "Gmail", "x" * 20000)

    assert result["confidence"] == 1.0
    assert result["category"] == "RATE_LIMIT"
    assert captured["config"].response_mime_type == "application/json"
    assert captured["config"].response_schema is ai_service.FailureAnalysis
    assert captured["config"].thinking_config.thinking_level.value == "LOW"
    assert "[truncated]" in captured["contents"]
