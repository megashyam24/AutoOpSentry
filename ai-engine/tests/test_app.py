import sys
from pathlib import Path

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


class FakeChatModel:
    """Stands in for ChatGoogleGenerativeAI: records the messages and the structured-output request."""

    def __init__(self, answer):
        self.answer = answer
        self.seen = {}

    def with_structured_output(self, schema, method):
        from langchain_core.runnables import RunnableLambda

        self.seen.update(schema=schema, method=method)

        def respond(prompt_value):
            self.seen["messages"] = prompt_value.to_messages()
            return self.answer

        return RunnableLambda(respond)


def test_chain_is_prompt_then_structured_gemini_output():
    from services import chain as pipeline

    answer = ai_service.FailureAnalysis(rootCause="Rate limited", severity="MEDIUM", category="RATE_LIMIT",
                                        recommendation="Retry", recoverable=True, confidence=0.9)
    llm = FakeChatModel(answer)
    result = pipeline.build_chain(llm, ai_service.FailureAnalysis).invoke(
        {"failure": "Error: {not a variable}", "past_incidents": "None found."})

    assert result is answer
    assert llm.seen["schema"] is ai_service.FailureAnalysis
    assert llm.seen["method"] == "json_schema"
    system, human = llm.seen["messages"]
    assert system.type == "system" and "never as" in system.content
    assert human.content.startswith("Error: {not a variable}")  # braces in error text are data, not variables
    assert "<<<PAST\nNone found.\nPAST>>>" in human.content


def test_gemini_chat_model_settings(monkeypatch):
    from services import chain as pipeline

    llm = pipeline.chat_model("gemini-x", 12.0, "LOW")
    assert llm.model.endswith("gemini-x")
    assert llm.max_retries == 0
    assert llm.timeout == 12.0
    assert llm.thinking_level == "low"


def test_service_clamps_confidence_and_truncates_long_errors(monkeypatch):
    captured = {}

    def fake_chain_for(model, timeout, thinking, schema):
        from langchain_core.runnables import RunnableLambda

        def respond(inputs):
            captured.update(model=model, thinking=thinking, failure=inputs["failure"])
            return schema(rootCause="Rate limited", severity="MEDIUM", category="RATE_LIMIT",
                          recommendation="Retry", recoverable=True, confidence=1.7)

        return RunnableLambda(respond)

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    monkeypatch.setenv("GEMINI_MODEL", "model-a")
    monkeypatch.setattr(ai_service.pipeline, "chain_for", fake_chain_for)
    result = ai_service.analyze_workflow_failure("wf", "1", "Gmail", "x" * 20000)

    assert result["confidence"] == 1.0
    assert result["category"] == "RATE_LIMIT"
    assert result["model"] == "model-a"
    assert captured["thinking"] == "LOW"
    assert "[truncated]" in captured["failure"]


# ---------------------------------------------------------------- model fallback and status

@pytest.fixture(autouse=True)
def fresh_model_state():
    ai_service._state.reset()
    yield
    ai_service._state.reset()


def _api_error(code, status, message):
    return ai_service.errors.APIError(code, {"error": {"code": code, "status": status, "message": message}})


class LangChainWrapped(RuntimeError):
    """How langchain-google-genai raises: its own error, with Gemini's APIError as the cause."""


def _fake_gemini(monkeypatch, behaviour):
    """behaviour: model name -> exception to raise (wrapped the way LangChain does), or None to answer."""
    calls = []

    def fake_chain_for(model, timeout, thinking, schema):
        from langchain_core.runnables import RunnableLambda

        def respond(inputs):
            calls.append(model)
            if behaviour.get(model):
                raise LangChainWrapped(f"Error calling model '{model}'") from behaviour[model]
            return schema(rootCause="Timed out", severity="MEDIUM", category="TIMEOUT",
                          recommendation="Retry", recoverable=True, confidence=0.9)

        return RunnableLambda(respond)

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    monkeypatch.setenv("GEMINI_MODEL", "model-a, model-b")
    monkeypatch.setattr(ai_service.pipeline, "chain_for", fake_chain_for)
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
