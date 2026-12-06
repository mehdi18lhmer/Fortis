"""The metered Groq client: call and token budgets, privacy refusal, latency and usage, error type, and the seam.

The production entry points build their client with ``fortis_ai.llm.groq.groq_client(...)`` and then call
``.with_options(max_retries=0)``. ``metered_groq`` swaps that factory, for the duration of one case only, for one that
builds the REAL client with the same arguments and wraps it. Prompts, schemas, models, timeouts and validators are the
production ones; nothing in ``fortis_ai`` is edited.

Fail-closed guards, active only inside ``metered_groq`` (ADR 0015 §7):

- **Construction guard.** ``openai.OpenAI`` / ``Client`` (and the async classes) refuse to build a client unless the
  metered factory is building it: ``UNMETERED_CLIENT``.
- **Transport guard.** ``httpx.Client.send`` / ``AsyncClient.send`` refuse any HTTP request that is not the single
  request of a metered call: ``UNMETERED_CALL``. This also covers a client class imported before the guard, and any
  SDK retry.
- **Before each call** (nothing is sent before these pass): run stopped, SDK retries enabled, call budget spent, or the
  outgoing messages contain a declared sensitive value or fail the dataset privacy scan.
- **After each call:** a response without token usage stops the run (``TOKEN_USAGE_MISSING``): an unknown count is
  never read as zero, so the token budget cannot be silently bypassed.

What the meter keeps: counts, latencies, token numbers, the model id the API returned, and the error CLASS and HTTP
status of a failure. What it never keeps: the request (prompt), the response text, the API key, an SDK error message,
or the content that a privacy refusal was about.
"""

from __future__ import annotations

import time
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field
from typing import Any

MAX_CALLS = 10  # hard ceiling per run; the CLI may lower it, never raise it
MAX_CASES = 10
DEFAULT_MAX_TOTAL_TOKENS = 60_000  # checked AFTER each call: the call that crosses it has already been paid for


class StopRun(RuntimeError):
    """Raised to refuse a call or a client; the run stops after the current case."""

    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


@dataclass
class CallRecord:
    case_id: str
    latency_ms: int | None
    returned_model: str | None
    prompt_tokens: int | None
    completion_tokens: int | None
    total_tokens: int | None
    outcome: str  # OK or an error class such as RATE_LIMITED
    http_status: int | None = None

    def as_dict(self) -> dict:
        return dict(self.__dict__)


@dataclass
class Meter:
    max_calls: int = MAX_CALLS
    max_total_tokens: int = DEFAULT_MAX_TOTAL_TOKENS
    sensitive_values: tuple[str, ...] = ()  # synthetic values that must never be sent (checked in memory only)
    calls_started: int = 0
    calls: list[CallRecord] = field(default_factory=list)
    stop_reason: str | None = None
    clients_built: int = 0
    client_settings: list[dict] = field(default_factory=list)  # timeout and max_retries of each built client
    privacy_refusals: list[dict] = field(default_factory=list)  # {"case_id", "code"} only, never the content
    case_id: str = ""
    _building: int = 0  # > 0 while the metered factory is constructing or copying a client
    _sends_allowed: int = 0  # HTTP sends still allowed for the call in progress (0 or 1)

    def __post_init__(self) -> None:
        if not 1 <= self.max_calls <= MAX_CALLS:
            raise ValueError(f"max_calls must be 1..{MAX_CALLS}")
        if self.max_total_tokens < 1:
            raise ValueError("max_total_tokens must be positive")

    @property
    def tokens_used(self) -> int:
        return sum(c.total_tokens or 0 for c in self.calls)

    def stop(self, reason: str) -> StopRun:
        """Record the FIRST stop reason (a later, derived failure never overwrites it) and build the exception."""
        self.stop_reason = self.stop_reason or reason
        return StopRun(self.stop_reason)

    def before_call(self, request: dict[str, Any], max_retries: Any) -> None:
        """Refuse the call if the run is stopped, retries are on, the budget is spent or the content is not private
        enough. Only then count it. Nothing is sent before this returns."""
        if self.stop_reason:
            raise StopRun(self.stop_reason)
        if max_retries != 0:  # the production entry points disable SDK retries; a retry would be an unmetered call
            raise self.stop("RETRIES_NOT_DISABLED")
        if self.calls_started >= self.max_calls:
            raise self.stop("CALL_BUDGET_EXHAUSTED")
        code = privacy_problem(request.get("messages"), self.sensitive_values)
        if code:
            self.privacy_refusals.append({"case_id": self.case_id, "code": code})
            raise self.stop(code)
        self.calls_started += 1

    def after_success(self, response: Any, latency_ms: int) -> None:
        usage = getattr(response, "usage", None)
        record = CallRecord(
            case_id=self.case_id, latency_ms=latency_ms, returned_model=_text(getattr(response, "model", None)),
            prompt_tokens=_count(getattr(usage, "prompt_tokens", None)),
            completion_tokens=_count(getattr(usage, "completion_tokens", None)),
            total_tokens=_count(getattr(usage, "total_tokens", None)), outcome="OK")
        self.calls.append(record)
        if record.total_tokens is None:  # unknown is not zero: without usage the token budget cannot be enforced
            self.stop("TOKEN_USAGE_MISSING")
        elif self.tokens_used > self.max_total_tokens:
            self.stop("TOKEN_BUDGET_EXHAUSTED")

    def after_failure(self, error: BaseException, latency_ms: int) -> None:
        outcome, status = classify(error)
        self.calls.append(CallRecord(self.case_id, latency_ms, None, None, None, None, outcome, status))
        self.stop(outcome)  # every API failure stops the run: no retry, no next case


def privacy_problem(messages: Any, declared: tuple[str, ...]) -> str | None:
    """A safe error code if the outgoing messages hold a declared sensitive value or fail the dataset privacy scan."""
    from evals.datasets import privacy_issues

    texts = list(_strings(messages))
    if any(value and value in text for value in declared for text in texts):
        return "SENSITIVE_VALUE_IN_REQUEST"
    if privacy_issues({"outgoing": texts}):
        return "PRIVACY_SCAN_FAILED"
    return None


def _strings(value: Any) -> Iterator[str]:
    """Every string inside the outgoing messages (contents, tool results, tool-call arguments), unescaped."""
    if isinstance(value, str):
        yield value
    elif isinstance(value, dict):
        for item in value.values():
            yield from _strings(item)
    elif isinstance(value, (list, tuple)):
        for item in value:
            yield from _strings(item)
    elif value is not None and hasattr(value, "__dict__"):
        yield from _strings(vars(value))


def _count(value: Any) -> int | None:
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else None


def _text(value: Any) -> str | None:
    return value if isinstance(value, str) and len(value) <= 200 else None


def classify(error: BaseException) -> tuple[str, int | None]:
    """The error CLASS and HTTP status only. The SDK's message is never read or stored."""
    if isinstance(error, KeyboardInterrupt):
        return "INTERRUPTED", None
    if isinstance(error, StopRun):
        return error.reason, None
    try:
        import openai
    except ImportError:  # pragma: no cover - the agents extra is installed wherever the live tier runs
        return "UNEXPECTED_ERROR", None
    status = getattr(error, "status_code", None)
    status = status if isinstance(status, int) else None
    if isinstance(error, openai.RateLimitError):
        return "RATE_LIMITED", status
    if isinstance(error, (openai.AuthenticationError, openai.PermissionDeniedError)):
        return "AUTH_FAILED", status
    if isinstance(error, openai.APITimeoutError):
        return "TIMEOUT", None
    if isinstance(error, openai.APIConnectionError):
        return "CONNECTION_FAILED", None
    if isinstance(error, openai.APIStatusError):
        return "API_ERROR", status
    return "UNEXPECTED_ERROR", None


class MeteredClient:
    """Wraps a real ``openai.OpenAI`` client. Only ``chat.completions.create`` and ``with_options`` are offered."""

    def __init__(self, inner: Any, meter: Meter):
        self._inner = inner
        self._meter = meter
        self.chat = _Namespace(completions=_Namespace(create=self._create))

    def with_options(self, **options: Any) -> MeteredClient:
        self._meter._building += 1  # the SDK copies the client: allowed, it stays metered
        try:
            inner = self._inner.with_options(**options)
        finally:
            self._meter._building -= 1
        self._meter.client_settings.append({"timeout": _timeout(inner), "max_retries": getattr(inner, "max_retries", None)})
        return MeteredClient(inner, self._meter)

    def _create(self, **request: Any) -> Any:
        self._meter.before_call(request, getattr(self._inner, "max_retries", None))
        started = time.monotonic()
        self._meter._sends_allowed = 1  # exactly one HTTP request for this call
        try:
            response = self._inner.chat.completions.create(**request)
        except BaseException as error:
            self._meter.after_failure(error, int((time.monotonic() - started) * 1000))
            raise
        finally:
            self._meter._sends_allowed = 0
        self._meter.after_success(response, int((time.monotonic() - started) * 1000))
        return response


class _Namespace:
    def __init__(self, **attributes: Any):
        self.__dict__.update(attributes)


def _timeout(client: Any) -> float | None:
    value = getattr(client, "timeout", None)
    return float(value) if isinstance(value, (int, float)) else None


@contextmanager
def metered_groq(meter: Meter, case_id: str) -> Iterator[None]:
    """Within this block the production factory returns a metered client, and nothing else may build a client or
    send an HTTP request (fail closed). Everything is restored afterwards, even on error."""
    import httpx
    import openai

    from fortis_ai.llm import groq as groq_module

    original_factory = groq_module.groq_client
    originals = {name: getattr(openai, name) for name in ("OpenAI", "Client", "AsyncOpenAI", "AsyncClient")}
    original_send, original_async_send = httpx.Client.send, httpx.AsyncClient.send
    real_openai = originals["OpenAI"]

    class GuardedOpenAI(real_openai):  # a subclass, so the SDK's own copies keep working
        def __init__(self, *args: Any, **kwargs: Any):
            if meter._building <= 0:
                raise meter.stop("UNMETERED_CLIENT")  # before any request can exist
            super().__init__(*args, **kwargs)

    def refuse_async(*args: Any, **kwargs: Any) -> Any:
        raise meter.stop("UNMETERED_CLIENT")

    def guarded_send(self: Any, *args: Any, **kwargs: Any) -> Any:
        if meter._sends_allowed <= 0:
            raise meter.stop("UNMETERED_CALL")  # before the transport is reached
        meter._sends_allowed -= 1
        return original_send(self, *args, **kwargs)

    async def guarded_async_send(self: Any, *args: Any, **kwargs: Any) -> Any:
        raise meter.stop("UNMETERED_CALL")

    def factory(settings: Any = None, *, timeout_seconds: float = 30.0) -> MeteredClient:
        meter.clients_built += 1
        meter._building += 1
        try:
            return MeteredClient(original_factory(settings, timeout_seconds=timeout_seconds), meter)
        finally:
            meter._building -= 1

    meter.case_id = case_id
    groq_module.groq_client = factory
    openai.OpenAI = openai.Client = GuardedOpenAI
    openai.AsyncOpenAI = openai.AsyncClient = refuse_async
    httpx.Client.send = guarded_send
    httpx.AsyncClient.send = guarded_async_send
    try:
        yield
    finally:
        groq_module.groq_client = original_factory
        for name, value in originals.items():
            setattr(openai, name, value)
        httpx.Client.send = original_send
        httpx.AsyncClient.send = original_async_send
        meter._building = 0
        meter._sends_allowed = 0
