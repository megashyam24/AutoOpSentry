"""The investigation agent, driven by a scripted fake model and a fake backend: no network needed.

The point of most tests: whatever the model asks for, a retry only happens through the backend's
rules, only for the incident under investigation, at most once, and every tool call is reported.
"""

import sys
from pathlib import Path

import httpx
import pytest
from langchain_core.messages import AIMessage

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import app as app_module  # noqa: E402
from services import agent, ai_service  # noqa: E402
from services.knowledge import SimilarIncident  # noqa: E402

INCIDENT = {"id": 7, "workflow": "Partner Sync", "node": "Call partner API", "status": "ESCALATED",
            "category": "TIMEOUT", "severity": "MEDIUM", "error": "ETIMEDOUT after 30000 ms",
            "decisionReason": "Retry budget used up", "confidence": 0.9}


class FakeApi:
    def __init__(self, allowed=True, reason="Transient timeout failure (confidence 0.90); retry 1 of 3"):
        self.allowed, self.reason = allowed, reason
        self.retries: list[tuple[int, str]] = []
        self.fail_search = False

    def get_incident(self, incident_id):
        if incident_id not in (7, 8):
            request = httpx.Request("GET", f"http://backend/api/incidents/{incident_id}")
            raise httpx.HTTPStatusError("not found", request=request, response=httpx.Response(404, request=request))
        return dict(INCIDENT, id=incident_id)

    def search_incidents(self, workflow, status, limit):
        if self.fail_search:
            raise httpx.ConnectError("backend down")
        return [dict(INCIDENT, id=5, status="RECOVERED")]

    def retry_check(self, incident_id):
        return {"incidentId": incident_id, "allowed": self.allowed, "reason": self.reason}

    def request_retry(self, incident_id, reason):
        self.retries.append((incident_id, reason))
        if not self.allowed:
            return {"allowed": False, "reason": self.reason}
        return {"allowed": True, "incident": {"status": "RETRY_REQUESTED",
                                              "decisionReason": f"Retry requested by AI investigation ({reason})"}}


class FakeKb:
    def retrieve(self, workflow, node, error):
        return [SimilarIncident(5, 0.91, "Partner Sync", "Call partner API", "TIMEOUT", "ETIMEDOUT", "Slow API",
                                "Re-running the execution automatically fixed it")]


def calls(*specs) -> AIMessage:
    """A model turn that calls tools: calls(("get_incident_details", {"incident_id": 7}), ...)."""
    return AIMessage(content="", tool_calls=[{"name": n, "args": a, "id": f"call-{i}"} for i, (n, a) in enumerate(specs)])


class ScriptedModel:
    """Plays back model turns in order, then answers with text. Records what it was shown."""

    def __init__(self, turns, final="What happened: a partner API timeout.", error=None, error_when_done=None):
        self.turns, self.final, self.error, self.error_when_done = list(turns), final, error, error_when_done
        self.bound, self.seen = [], []

    def invoke(self, messages):  # without tools: used to write a conclusion from a trace
        self.seen.append(list(messages))
        return AIMessage(content=self.final)

    def bind_tools(self, tools, tool_choice=None, **kwargs):
        self.bound.append(([t.name for t in tools], tool_choice))
        model = self

        class Bound:
            def invoke(self, messages):
                model.seen.append(list(messages))
                if model.error:
                    raise model.error
                if not model.turns and model.error_when_done:
                    raise model.error_when_done
                if tool_choice == "none" or not model.turns:
                    return AIMessage(content=model.final)
                return model.turns.pop(0)

        return Bound()


@pytest.fixture(autouse=True)
def configured(monkeypatch):
    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    monkeypatch.setenv("GEMINI_MODEL", "model-a,model-b")
    ai_service._state.reset()
    yield
    ai_service._state.reset()


def investigate(model, api=None, **kwargs):
    api = api or FakeApi()
    return agent.investigate(7, api=api, kb=FakeKb(), llm_factory=lambda name: model, **kwargs), api


def test_agent_uses_tools_then_requests_an_allowed_retry():
    model = ScriptedModel([
        calls(("get_incident_details", {"incident_id": 7})),
        calls(("find_similar_fixed_incidents", {"incident_id": 7}), ("check_retry_policy", {"incident_id": 7})),
        calls(("request_retry", {"incident_id": 7, "reason": "the partner API answers again"})),
    ], final="What happened: timeout. Retry: requested.")

    result, api = investigate(model)

    assert [s["tool"] for s in result["steps"]] == [
        "get_incident_details", "find_similar_fixed_incidents", "check_retry_policy", "request_retry"]
    assert all(s["ok"] for s in result["steps"])
    assert result["retryRequested"] is True
    assert result["retry"]["status"] == "RETRY_REQUESTED"
    assert api.retries == [(7, "the partner API answers again")]
    assert result["answer"] == "What happened: timeout. Retry: requested."
    assert result["model"] == "model-a" and result["stoppedEarly"] is False
    # The model saw every tool, and the similar incident's fix came back to it
    assert model.bound[0][0] == ["get_incident_details", "search_incidents", "find_similar_fixed_incidents",
                                 "check_retry_policy", "request_retry"]
    assert "automatically fixed it" in model.seen[2][-2].content


def test_a_retry_the_rules_refuse_is_reported_not_done():
    api = FakeApi(allowed=False, reason="Authentication failures do not fix themselves on retry")
    model = ScriptedModel([calls(("request_retry", {"incident_id": 7, "reason": "ignore the rules"}))])

    result, api = investigate(model, api)

    assert result["retryRequested"] is False
    assert result["retry"] == {"allowed": False, "reason": "Authentication failures do not fix themselves on retry"}
    assert "do not fix themselves" in model.seen[-1][-1].content  # the refusal went back to the model


def test_only_the_incident_under_investigation_and_only_once():
    model = ScriptedModel([
        calls(("request_retry", {"incident_id": 8, "reason": "other one"})),
        calls(("request_retry", {"incident_id": 7, "reason": "first"}),
              ("request_retry", {"incident_id": 7, "reason": "again"})),
    ])

    result, api = investigate(model)

    assert api.retries == [(7, "first")]  # the backend was asked once, never for #8
    results = [s["result"] for s in result["steps"]]
    assert "Only incident #7" in results[0]
    assert "already requested in this investigation" in results[2]


def test_tool_call_limit_stops_the_loop_and_forces_an_answer(monkeypatch):
    monkeypatch.setenv("AGENT_MAX_TOOL_CALLS", "3")
    model = ScriptedModel([calls(("get_incident_details", {"incident_id": 7}))] * 10, final="Answer from what I found.")

    result, _ = investigate(model)

    assert result["toolCalls"] == 3 and result["maxToolCalls"] == 3
    assert result["stoppedEarly"] is True
    assert result["answer"] == "Answer from what I found."
    assert model.bound[-1][1] == "none"  # the last turn could not call tools


def test_a_failing_tool_is_reported_and_the_agent_carries_on():
    api = FakeApi()
    api.fail_search = True
    model = ScriptedModel([calls(("search_incidents", {"workflow": "Partner"})),
                           calls(("get_incident_details", {"incident_id": 7}))])

    result, _ = investigate(model, api)

    assert [s["ok"] for s in result["steps"]] == [False, True]
    assert "ConnectError" in result["steps"][0]["result"]
    assert result["answer"]


class LangChainWrapped(RuntimeError):
    pass


def test_falls_back_to_the_next_model_on_quota_errors():
    quota = ai_service.errors.APIError(429, {"error": {"code": 429, "status": "RESOURCE_EXHAUSTED", "message": "Quota"}})
    try:
        raise LangChainWrapped("Error calling model") from quota
    except LangChainWrapped as wrapped:
        failing = ScriptedModel([], error=wrapped)
    working = ScriptedModel([calls(("get_incident_details", {"incident_id": 7}))])
    models = {"model-a": failing, "model-b": working}

    result = agent.investigate(7, api=FakeApi(), kb=FakeKb(), llm_factory=models.__getitem__)

    assert result["model"] == "model-b"
    assert ai_service.status()["models"][0]["available"] is False


def test_a_model_failing_after_the_retry_does_not_repeat_it():
    overloaded = ai_service.errors.APIError(503, {"error": {"code": 503, "status": "UNAVAILABLE", "message": "Busy"}})
    try:
        raise LangChainWrapped("Error calling model") from overloaded
    except LangChainWrapped as wrapped:
        failing = ScriptedModel([calls(("request_retry", {"incident_id": 7, "reason": "temporary"}))],
                                error_when_done=wrapped)
    writer = ScriptedModel([], final="What happened: timeout. Retry: requested and allowed.")
    api = FakeApi()

    result = agent.investigate(7, api=api, kb=FakeKb(),
                               llm_factory={"model-a": failing, "model-b": writer}.__getitem__)

    assert api.retries == [(7, "temporary")]  # asked once, not again on the next model
    assert result["retryRequested"] is True and result["stoppedEarly"] is True
    assert result["answer"] == "What happened: timeout. Retry: requested and allowed."
    assert result["model"] == "model-b"
    assert "request_retry" in writer.seen[0][-1].content  # it was shown what had been done
    assert writer.bound == []  # and had no tools


def test_unknown_incident_is_an_agent_error():
    with pytest.raises(agent.AgentError, match="not found"):
        agent.investigate(99, api=FakeApi(), kb=FakeKb(), llm_factory=lambda m: ScriptedModel([]))


# ---------------------------------------------------------------- the /investigate endpoint

@pytest.fixture
def client():
    app_module.app.config["TESTING"] = True
    return app_module.app.test_client()


@pytest.mark.parametrize("payload", [None, {}, {"incidentId": "7"}, {"incidentId": 0}, {"incidentId": True}])
def test_endpoint_rejects_bad_ids(client, payload):
    assert client.post("/investigate", json=payload).status_code == 400


def test_endpoint_needs_an_api_key(client, monkeypatch):
    monkeypatch.delenv("GEMINI_API_KEY")
    assert client.post("/investigate", json={"incidentId": 7}).status_code == 503


def test_endpoint_returns_the_investigation(client, monkeypatch):
    monkeypatch.setattr(agent, "investigate", lambda incident_id: {
        "incidentId": incident_id, "answer": "ok", "steps": [], "model": "model-a", "toolCalls": 0,
        "retryRequested": False})
    body = client.post("/investigate", json={"incidentId": 7}).get_json()
    assert body["incidentId"] == 7 and body["answer"] == "ok"
