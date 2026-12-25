"""Diagnoses n8n workflow failures with Gemini: chooses the model, falls back between models, and
runs the LangChain diagnosis pipeline in services/chain.py."""

import enum
import logging
import os
import re
import threading
import time
from google.genai import errors
from pydantic import BaseModel, Field

from services import chain as pipeline
from services import knowledge

log = logging.getLogger(__name__)

MAX_ERROR_CHARS = 8000


class Severity(str, enum.Enum):
    LOW = "LOW"
    MEDIUM = "MEDIUM"
    HIGH = "HIGH"
    CRITICAL = "CRITICAL"


class Category(str, enum.Enum):
    NETWORK = "NETWORK"
    TIMEOUT = "TIMEOUT"
    RATE_LIMIT = "RATE_LIMIT"
    EXTERNAL_SERVICE = "EXTERNAL_SERVICE"
    AUTHENTICATION = "AUTHENTICATION"
    PERMISSION = "PERMISSION"
    VALIDATION = "VALIDATION"
    NOT_FOUND = "NOT_FOUND"
    CONFIGURATION = "CONFIGURATION"
    CODE = "CODE"
    UNKNOWN = "UNKNOWN"


class FailureAnalysis(BaseModel):
    rootCause: str = Field(description="One or two sentences on the most likely cause.")
    severity: Severity
    category: Category
    recommendation: str = Field(description="Concrete next step for the workflow owner.")
    recoverable: bool = Field(
        description="True only if simply re-running the same execution is likely to succeed "
                    "and is safe (no duplicated side effects)."
    )
    confidence: float = Field(description="Confidence in this analysis, from 0 to 1.")


class AiNotConfigured(RuntimeError):
    """No API key: the backend should fall back to its rule-based analysis."""


class AiUnavailable(RuntimeError):
    """Gemini failed or returned something unusable."""


SYSTEM_INSTRUCTION = pipeline.SYSTEM_INSTRUCTION


DEFAULT_MODELS = "gemini-3.5-flash-lite,gemini-3.1-flash-lite"

# Failures that say "this model can't serve you right now": try the next model in the list.
_MOVE_ON_STATUSES = {"RESOURCE_EXHAUSTED", "UNAVAILABLE", "NOT_FOUND", "DEADLINE_EXCEEDED", "INTERNAL"}
_MOVE_ON_CODES = {404, 429, 500, 503, 504}

# How long to skip a model after it failed, when Gemini doesn't say.
_COOLDOWN_SECONDS = {"RESOURCE_EXHAUSTED": 3600, "NOT_FOUND": 24 * 3600}
_DEFAULT_COOLDOWN_SECONDS = 60


def models() -> list[str]:
    """Models to try, in order. GEMINI_MODEL may hold one name or a comma-separated list."""
    names = [m.strip() for m in os.getenv("GEMINI_MODEL", DEFAULT_MODELS).split(",")]
    return [m for m in names if m] or DEFAULT_MODELS.split(",")


def model_name() -> str:
    """The first model that is not cooling down: the one the next request will use."""
    available = [m for m in models() if not _state.cooling_down(m)]
    return (available or models())[0]


class _State:
    """What the engine has learned about each model. Shared by the threads of this process."""

    def __init__(self):
        self._lock = threading.Lock()
        self.cooldown_until: dict[str, float] = {}
        self.cooldown_reason: dict[str, str] = {}
        self.last_success: dict | None = None
        self.last_failure: dict | None = None

    def cooling_down(self, model: str) -> bool:
        return self.cooldown_until.get(model, 0) > time.time()

    def succeeded(self, model: str) -> None:
        with self._lock:
            self.cooldown_until.pop(model, None)
            self.cooldown_reason.pop(model, None)
            self.last_success = {"model": model, "at": time.time()}

    def failed(self, model: str, reason: str, cooldown: float | None) -> None:
        with self._lock:
            if cooldown:
                self.cooldown_until[model] = time.time() + cooldown
                self.cooldown_reason[model] = reason
            self.last_failure = {"model": model, "reason": reason, "at": time.time()}

    def reset(self) -> None:
        with self._lock:
            self.cooldown_until.clear()
            self.cooldown_reason.clear()
            self.last_success = None
            self.last_failure = None


_state = _State()


def status() -> dict:
    """Whether Gemini is actually answering, for the health endpoint."""
    now = time.time()
    model_states = []
    for m in models():
        until = _state.cooldown_until.get(m, 0)
        model_states.append({
            "name": m,
            "available": until <= now,
            "retryInSeconds": max(0, round(until - now)) if until > now else None,
            "reason": _state.cooldown_reason.get(m) if until > now else None,
        })

    success, failure = _state.last_success, _state.last_failure
    if not is_configured():
        state, detail = "NOT_CONFIGURED", "No GEMINI_API_KEY: the backend uses its built-in rules"
    elif not any(m["available"] for m in model_states):
        soonest = min(m["retryInSeconds"] or 0 for m in model_states)
        state = "UNAVAILABLE"
        detail = f"Every Gemini model is refusing requests ({model_states[0]['reason']}); retrying in {_human(soonest)}"
    elif failure and (not success or failure["at"] > success["at"]):
        state, detail = "DEGRADED", f"Last request failed on {failure['model']}: {failure['reason']}"
    else:
        state, detail = "OK", f"Answering with {model_name()}"

    return {
        "state": state,
        "detail": detail,
        "activeModel": model_name(),
        "models": model_states,
        "lastSuccessAgoSeconds": round(now - success["at"]) if success else None,
    }


def _human(seconds: float) -> str:
    seconds = int(seconds)
    if seconds < 90:
        return f"{seconds}s"
    if seconds < 5400:
        return f"{round(seconds / 60)} min"
    return f"{round(seconds / 3600)} h"


def _short_reason(e: errors.APIError) -> str:
    if e.status == "RESOURCE_EXHAUSTED":
        return "quota used up"
    if e.status == "UNAVAILABLE":
        return "model overloaded"
    if e.status == "NOT_FOUND":
        return "model not available"
    return f"{e.status or e.code}"


def _retry_after_seconds(e: errors.APIError) -> float | None:
    """Gemini says how long to wait in quota errors, e.g. "Please retry in 38m3.0s" or retryDelay "41s"."""
    text = f"{e.message} {e.details}"
    m = re.search(r"retry in (?:(\d+)h)?(?:(\d+)m)?([\d.]+)s", text)
    if m:
        h, mins, secs = m.groups()
        return int(h or 0) * 3600 + int(mins or 0) * 60 + float(secs)
    m = re.search(r"retryDelay['\"]?\s*[:=]\s*['\"]?(\d+)s", text)
    return float(m.group(1)) if m else None


def is_configured() -> bool:
    return bool(os.getenv("GEMINI_API_KEY"))


def timeout_seconds() -> float:
    return float(os.getenv("GEMINI_TIMEOUT_SECONDS", "30"))


def thinking_level() -> str:
    # Classifying one error message needs little reasoning; LOW keeps answers fast when the model is busy.
    return os.getenv("GEMINI_THINKING_LEVEL", "LOW").upper()


def build_prompt(workflow: str, execution_id: str, node: str, error: str, workflow_id: str | None = None) -> str:
    if len(error) > MAX_ERROR_CHARS:
        error = error[:MAX_ERROR_CHARS] + "\n[truncated]"
    lines = [
        f"Workflow: {workflow}",
        f"Workflow ID: {workflow_id}" if workflow_id else None,
        f"Execution ID: {execution_id}",
        f"Failed node: {node}",
        "Error message (between the markers):",
        "<<<ERROR",
        error,
        "ERROR>>>",
    ]
    return "\n".join(line for line in lines if line is not None)


def _thinking_level_or_none() -> str | None:
    level = thinking_level()
    return None if level in ("", "DEFAULT", "NONE") else level


def _find_api_error(e: BaseException) -> errors.APIError | None:
    """LangChain wraps Gemini's error; the original (with status and retry delay) is in the cause chain."""
    seen = set()
    while e is not None and id(e) not in seen:
        if isinstance(e, errors.APIError):
            return e
        seen.add(id(e))
        e = e.__cause__ or e.__context__
    return None


def analyze_workflow_failure(workflow: str, execution_id: str, node: str, error: str,
                             workflow_id: str | None = None) -> dict:
    if not is_configured():
        raise AiNotConfigured("GEMINI_API_KEY is not set")

    candidates = available_models()
    if not candidates:
        raise AiUnavailable("Every configured Gemini model is cooling down after quota or availability errors")

    prompt = build_prompt(workflow, execution_id, node, error, workflow_id)
    # RAG: retrieve once per failure, before trying models. Never raises; empty when nothing matches.
    similar = knowledge.default().retrieve(workflow, node, error)
    inputs = {"failure": prompt, "past_incidents": knowledge.format_for_prompt(similar)}
    last_error: Exception | None = None
    for model in candidates:
        try:
            result = _analyze_with(model, inputs)
        except _TryNextModel as e:
            log.warning("Gemini model %s failed (%s); trying the next model", model, e)
            last_error = e.__cause__ or e
            continue
        _state.succeeded(model)
        result["model"] = model
        result["similarIncidents"] = [{"id": s.id, "similarity": s.similarity} for s in similar]
        return result

    raise AiUnavailable(f"All Gemini models failed; last error: {last_error}") from last_error


class _TryNextModel(RuntimeError):
    """This model can't serve the request right now; another one might."""


def model_failure(model: str, e: Exception) -> Exception:
    """Records why a Gemini call failed and returns what to raise: _TryNextModel when another model might
    work (quota, overload, unknown model, timeout), AiUnavailable when none would. Shared with the agent."""
    api_error = _find_api_error(e)
    if api_error is None:
        # Timeouts, connection errors, or a reply that doesn't match the schema
        _state.failed(model, "request failed", _DEFAULT_COOLDOWN_SECONDS)
        return _TryNextModel(f"Gemini request failed: {type(e).__name__}: {e}")
    reason = _short_reason(api_error)
    if api_error.status in _MOVE_ON_STATUSES or api_error.code in _MOVE_ON_CODES:
        cooldown = _retry_after_seconds(api_error) or _COOLDOWN_SECONDS.get(api_error.status, _DEFAULT_COOLDOWN_SECONDS)
        _state.failed(model, reason, cooldown)
        return _TryNextModel(f"Gemini API error {api_error.status}: {api_error.message}")
    _state.failed(model, reason, None)
    return AiUnavailable(f"Gemini API error {api_error.status}: {api_error.message}")


def available_models() -> list[str]:
    """Configured models that are not cooling down, in order."""
    return [m for m in models() if not _state.cooling_down(m)]


def mark_succeeded(model: str) -> None:
    _state.succeeded(model)


def _analyze_with(model: str, inputs: dict) -> dict:
    chain = pipeline.chain_for(model, timeout_seconds(), _thinking_level_or_none(), FailureAnalysis)
    try:
        analysis = chain.invoke(inputs)
    except Exception as e:  # noqa: BLE001  Gemini, HTTP and parsing errors all arrive here
        raise model_failure(model, e) from e

    if not isinstance(analysis, FailureAnalysis):
        _state.failed(model, "unusable response", None)
        raise _TryNextModel("Gemini returned a response that does not match the schema")

    result = analysis.model_dump(mode="json")
    result["confidence"] = round(min(1.0, max(0.0, float(result["confidence"]))), 2)
    return result
