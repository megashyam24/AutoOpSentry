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


# ---------------------------------------------------------------- model fallback and status

@pytest.fixture(autouse=True)
def fresh_model_state():
    ai_service._state.reset()
    yield
    ai_service._state.reset()


def _api_error(code, status, message):
    return ai_service.errors.APIError(code, {"error": {"code": code, "status": status, "message": message}})


def _fake_gemini(monkeypatch, behaviour):
    """behaviour: model name -> exception to raise, or None to answer."""
    calls = []

    class FakeModels:
        def generate_content(self, model, contents, config):
            calls.append(model)
            if behaviour.get(model):
                raise behaviour[model]
            parsed = ai_service.FailureAnalysis(
                rootCause="Timed out", severity="MEDIUM", category="TIMEOUT",
                recommendation="Retry", recoverable=True, confidence=0.9)
            return SimpleNamespace(parsed=parsed, text=None)

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    monkeypatch.setenv("GEMINI_MODEL", "model-a, model-b")
    monkeypatch.setattr(ai_service, "_client", lambda: SimpleNamespace(models=FakeModels()))
    return calls


def test_model_list_is_parsed_and_defaults(monkeypatch):
    monkeypatch.setenv("GEMINI_MODEL", " a , b ,")
    assert ai_service.models() == ["a", "b"]
    monkeypatch.delenv("GEMINI_MODEL")
    assert ai_service.models() == ai_service.DEFAULT_MODELS.split(",")


def test_quota_error_falls_back_to_next_model_and_skips_it_later(monkeypatch):
    quota = _api_error(429, "RESOURCE_EXHAUSTED", "Quota exceeded. Please retry in 38m3.5s.")
    calls = _fake_gemini(monkeypatch, {"model-a": quota})

    first = ai_service.analyze_workflow_failure("wf", "1", "HTTP", "timeout")
    second = ai_service.analyze_workflow_failure("wf", "2", "HTTP", "timeout")

    assert first["model"] == "model-b" and second["model"] == "model-b"
    assert calls == ["model-a", "model-b", "model-b"]  # model-a is skipped while it cools down

    status = ai_service.status()
    assert status["state"] == "OK"
    assert status["activeModel"] == "model-b"
    a = next(m for m in status["models"] if m["name"] == "model-a")
    assert a["available"] is False and a["reason"] == "quota used up"
    assert 38 * 60 <= a["retryInSeconds"] <= 38 * 60 + 4


def test_all_models_failing_reports_unavailable(monkeypatch):
    _fake_gemini(monkeypatch, {
        "model-a": _api_error(429, "RESOURCE_EXHAUSTED", "Quota exceeded"),
        "model-b": _api_error(503, "UNAVAILABLE", "High demand"),
    })

    with pytest.raises(ai_service.AiUnavailable):
        ai_service.analyze_workflow_failure("wf", "1", "HTTP", "timeout")
    assert ai_service.status()["state"] == "UNAVAILABLE"

    # While both cool down, no request is sent at all.
    with pytest.raises(ai_service.AiUnavailable, match="cooling down"):
        ai_service.analyze_workflow_failure("wf", "2", "HTTP", "timeout")


def test_bad_request_does_not_try_other_models(monkeypatch):
    calls = _fake_gemini(monkeypatch, {"model-a": _api_error(400, "INVALID_ARGUMENT", "Bad schema")})

    with pytest.raises(ai_service.AiUnavailable):
        ai_service.analyze_workflow_failure("wf", "1", "HTTP", "timeout")
    assert calls == ["model-a"]
    assert ai_service.status()["state"] == "DEGRADED"


def test_retry_after_parsing():
    assert ai_service._retry_after_seconds(_api_error(429, "RESOURCE_EXHAUSTED", "Please retry in 41.2s.")) == 41.2
    assert ai_service._retry_after_seconds(_api_error(429, "RESOURCE_EXHAUSTED", "Please retry in 1h2m3s")) == 3723
    assert ai_service._retry_after_seconds(_api_error(429, "RESOURCE_EXHAUSTED", "Slow down")) is None


def test_health_and_analyze_expose_gemini_status_and_model(client, monkeypatch):
    _fake_gemini(monkeypatch, {"model-a": _api_error(503, "UNAVAILABLE", "High demand")})

    body = client.post("/analyze", json=VALID).get_json()
    assert body["model"] == "model-b"
    assert "model" not in body["analysis"]

    health = client.get("/health").get_json()
    assert health["gemini"]["state"] == "OK"
    assert health["model"] == "model-b"
