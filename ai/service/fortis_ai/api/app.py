"""Private FastAPI app: the endpoints Spring Boot calls (ARCHITECTURE.md §11.2).

Implemented now:

- ``GET  /v1/health`` — status and versions only, no user data, no authentication.
- ``POST /v1/discovery/extract`` — one receipt text in, the Discovery Agent's checked proposal out.
- ``POST /v1/analysis/run`` — one user's authorized prices + renewal schedules in, the deterministic
  Financial Analyzer and Monitoring Engine results out (``analysis_wire.py``). No LLM.
- ``POST /v1/value/assess`` — prices + questionnaire answers in, the DRAFT Value Assessment Policy's
  levels out (``value_wire.py``). No LLM.
- ``POST /v1/chat/respond`` — one step of the Chatbot Agent: the conversation, the allowed tools and
  the tool results so far in; tool calls or a checked answer out (``agents/chatbot.py``). Spring Boot
  runs the tools for the logged-in user and drives the loop.
- ``POST /v1/research/lookup`` — provider + plan + country in (no user data), official plan prices out:
  each with its source URL, whether the source is the provider's official site, and whether this
  service read that page itself and found the same price (``agents/price_lookup.py``).
- ``POST /v1/research/tax-lookup`` — a country code in (no user data), the VAT rates its tax authority publishes
  out, each with its source URL, kind (standard, digital services, …) and whether this service read that page
  itself and found the same rate (``agents/tax_lookup.py``, ADR 0017).
- ``POST /v1/research/news`` — a provider name and a country in (no user data), recent news about the provider
  out: title, link, site, publication date (from the search result), topic and a short quote; context only, never
  billing facts (``agents/news_lookup.py``, ADR 0018).
- ``POST /v1/recommendations/generate`` — one user's analyzed subscriptions in (no user id), a validated
  KEEP / REVIEW suggestion or ``REJECTED`` per item out (``recommendation_wire.py``, ADR 0012). Spring Boot
  stores its deterministic template for every rejected item and when this endpoint answers 503.

Nothing is stored here: Spring Boot owns all data (§19 invariant 3).

Service-to-service authentication: every call except health must carry
``X-Fortis-Service-Token`` equal to ``FORTIS_AI_SERVICE_TOKEN`` (repository-root ``.env``).
If the token is not configured the service refuses every call (fail closed). In a real
deployment this host is also only reachable on the private network.

Run locally (needs ``pip install -e ".[agents,api]"``)::

    uvicorn fortis_ai.api.app:create_app --factory --host 127.0.0.1 --port 8001

``--factory`` makes uvicorn call ``create_app()`` at startup. There is no module-level ``app``, so
importing this module (e.g. in tests) has no side effects such as reading ``.env``.
"""

from __future__ import annotations

import math
import hmac
import logging
import os
from collections.abc import Callable, Sequence
from datetime import date
from typing import Annotated, Any, Literal, Protocol

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from fortis_ai.agents import chatbot as chatbot_agent
from fortis_ai.agents import discovery as discovery_agent
from fortis_ai.agents import price_lookup
from fortis_ai.agents import recommendation as recommendation_agent
from fortis_ai.agents import news_lookup
from fortis_ai.agents import tax_lookup
from fortis_ai.api import recommendation_wire
from fortis_ai.api.usage_wire import UsageRequest, summarize as summarize_usage
from fortis_ai.schemas.usage import InvalidUsageError
from fortis_ai.api.analysis_wire import AnalysisRunRequest, AnalysisRunResponse, to_response
from fortis_ai.api.value_wire import ValueAssessRequest, ValueAssessResponse, assess
from fortis_ai.config import MissingCredentialError, load_env
from fortis_ai.orchestration.analysis import run_analysis
from fortis_ai.policies.recommendation_rules import RecommendationItem

SCHEMA_VERSION = "ai-api-v1"
TOKEN_HEADER = "X-Fortis-Service-Token"

log = logging.getLogger("fortis_ai.api")

Extractor = Callable[[str], discovery_agent.DiscoveryResult]
PriceLookup = Callable[[str, str | None, str], price_lookup.LookupResult]
TaxLookup = Callable[[str], tax_lookup.TaxLookupResult]
NewsLookup = Callable[[str, str], news_lookup.NewsResult]
ChatStepper = Callable[[list[dict[str, str]], tuple[chatbot_agent.ToolRound, ...], list[str]], chatbot_agent.ChatStep]


class Recommender(Protocol):
    """``recommendation_agent.recommend``, or a fake in tests."""

    def __call__(self, items: Sequence[RecommendationItem], as_of: date, *,
                 includes_all_subscriptions: bool = False) -> recommendation_agent.GenerationResult: ...


class ExtractRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["ai-api-v1"]
    request_id: str = Field(min_length=1, max_length=100)
    source_type: Literal["PASTED_TEXT", "EMAIL_RECEIPT", "DOCUMENT_UPLOAD"]
    text: str = Field(min_length=1, max_length=discovery_agent.MAX_TEXT_CHARS)


class FieldOut(BaseModel):
    value: str
    quote: str


class AgentOut(BaseModel):
    model_id: str
    prompt_version: str
    agent_version: str
    latency_ms: int


class ExtractResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: Literal["COMPLETED", "ABSTAINED"]
    fields: dict[str, FieldOut | None]
    abstention_reason: str | None
    agent: AgentOut


class LookupRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["ai-api-v1"]
    request_id: str = Field(min_length=1, max_length=100)
    provider: str = Field(min_length=1, max_length=60)
    plan: str | None = Field(default=None, max_length=60)
    country: str = Field(pattern=r"^[A-Z]{2}$")


class FindingOut(BaseModel):
    plan: str
    amount: str
    currency: str
    billing_cycle: str
    tax_treatment: str
    source_url: str
    source_domain: str
    official: bool
    verified: bool
    quote: str


class LookupResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: Literal["COMPLETED", "NO_FINDINGS", "PROVIDER_NOT_SUPPORTED"]
    findings: list[FindingOut]
    domains_version: str
    searches: int
    dropped: list[str]
    agent: AgentOut | None


class TaxLookupRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["ai-api-v1"]
    request_id: str = Field(min_length=1, max_length=100)
    country: str = Field(pattern=r"^[A-Z]{2}$")


class TaxFindingOut(BaseModel):
    rate_percent: str
    rate_kind: str
    applies_to: str
    source_url: str
    source_domain: str
    official: bool
    verified: bool
    quote: str


class TaxLookupResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: Literal["COMPLETED", "NO_FINDINGS", "COUNTRY_NOT_SUPPORTED"]
    findings: list[TaxFindingOut]
    domains_version: str
    searches: int
    dropped: list[str]
    agent: AgentOut | None


class NewsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["ai-api-v1"]
    request_id: str = Field(min_length=1, max_length=100)
    provider: str = Field(min_length=1, max_length=60)
    country: str = Field(pattern=r"^[A-Z]{2}$")


class NewsItemOut(BaseModel):
    title: str
    url: str
    source_domain: str
    official: bool
    published_on: str
    topic: str
    quote: str


class NewsResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: Literal["COMPLETED", "NO_FINDINGS"]
    items: list[NewsItemOut]
    sources_version: str
    searches: int
    dropped: list[str]
    agent: AgentOut | None


class ChatMessageIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=8000)


class ToolCallWire(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1, max_length=100)
    name: str = Field(min_length=1, max_length=64)
    arguments: dict[str, Any]


class ToolResultIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    call_id: str = Field(min_length=1, max_length=100)
    name: str = Field(min_length=1, max_length=64)
    content: dict[str, Any]


class ToolRoundIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    calls: list[ToolCallWire] = Field(min_length=1, max_length=chatbot_agent.MAX_CALLS_PER_STEP)
    results: list[ToolResultIn] = Field(min_length=1, max_length=chatbot_agent.MAX_CALLS_PER_STEP)


class ChatRespondRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["ai-api-v1"]
    request_id: str = Field(min_length=1, max_length=100)
    messages: list[ChatMessageIn] = Field(min_length=1, max_length=40)
    tool_rounds: list[ToolRoundIn] = Field(default_factory=list, max_length=4)
    allowed_tools: list[str] = Field(default_factory=list, max_length=len(chatbot_agent.TOOLS))


class ChatRespondResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: Literal["TOOL_CALLS", "ANSWER", "REJECTED"]
    tool_calls: list[ToolCallWire]
    answer: str | None
    rejection_reason: str | None
    agent: AgentOut


def _configured_token() -> str | None:
    return os.environ.get("FORTIS_AI_SERVICE_TOKEN") or None


def require_service_token(token: Annotated[str | None, Header(alias=TOKEN_HEADER)] = None) -> None:
    expected = _configured_token()
    if expected is None:
        raise HTTPException(status_code=503, detail="Service token is not configured.")
    # compare_digest takes the same time whatever the input, so the token cannot be guessed by timing.
    if token is None or not hmac.compare_digest(token.encode(), expected.encode()):
        raise HTTPException(status_code=401, detail="Invalid service token.")


def _research_unavailable(error: price_lookup.ResearchUnavailable) -> HTTPException:
    """503 = try again soon. Groq's daily limit is 429 with a Retry-After header (whole seconds), so the backend waits
    for the daily window to refill instead of retrying within minutes."""
    if error.code == price_lookup.DAILY_LIMIT and error.retry_after_seconds is not None:
        return HTTPException(status_code=429, detail=error.code,
                             headers={"Retry-After": str(max(1, math.ceil(error.retry_after_seconds)))})
    return HTTPException(status_code=503, detail=error.code)


def create_app(extractor: Extractor | None = None, chat: ChatStepper | None = None,
               prices: PriceLookup | None = None, recommender: Recommender | None = None,
               taxes: TaxLookup | None = None, news: NewsLookup | None = None) -> FastAPI:
    """Build the app. Tests pass fakes (``extractor``, ``chat``, ``prices``, ``recommender``); production uses
    the Groq-backed agents."""
    load_env()  # repository-root .env, without overriding real environment variables
    extract = extractor or discovery_agent.discover
    chat_step = chat or chatbot_agent.chat_step
    look_up = prices or price_lookup.lookup
    look_up_taxes = taxes or tax_lookup.lookup
    look_up_news = news or news_lookup.lookup
    recommend = recommender or recommendation_agent.recommend
    app = FastAPI(title="Fortis AI (private)", docs_url=None, redoc_url=None, openapi_url=None)

    @app.exception_handler(RequestValidationError)
    async def invalid_request(_request: Request, error: RequestValidationError) -> JSONResponse:
        # FastAPI's default 422 body echoes the rejected INPUT (it could be a receipt). Send only
        # where the problem is and its type, never the value.
        where = [{"loc": [str(part) for part in e.get("loc", ())], "type": e.get("type")} for e in error.errors()]
        return JSONResponse(status_code=422, content={"detail": "INVALID_REQUEST", "errors": where[:20]})

    @app.post("/v1/usage/summarize", dependencies=[Depends(require_service_token)])
    def usage_summary(request: UsageRequest) -> dict:
        try:
            return summarize_usage(request)
        except (InvalidUsageError, ValueError):
            raise HTTPException(status_code=422, detail="INVALID_USAGE_REQUEST") from None

    @app.get("/v1/health")
    def health() -> dict[str, str]:
        return {"status": "ok", "schema_version": SCHEMA_VERSION, "discovery_agent_version": discovery_agent.AGENT_VERSION}

    @app.post("/v1/discovery/extract", response_model=ExtractResponse, dependencies=[Depends(require_service_token)])
    def extract_receipt(request: ExtractRequest) -> ExtractResponse:
        try:
            result = extract(request.text)
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except discovery_agent.DiscoveryUnavailable as error:
            # Log the code and the request id only — never the receipt (ARCHITECTURE.md §13).
            log.warning("discovery request_id=%s failed: %s", request.request_id, error.code)
            raise HTTPException(status_code=503, detail=error.code) from None
        # Field names and fixed reason codes only (discovery.DROP_REASONS): never a value or quote (§13).
        log.info("discovery request_id=%s status=%s dropped=%s reasons=%s latency_ms=%s",
                 request.request_id, result.status, ",".join(result.dropped) or "-",
                 ",".join(result.drop_reasons) or "-", result.latency_ms)
        return ExtractResponse(
            request_id=request.request_id,
            status=result.status,
            fields={name: (FieldOut(value=f.value, quote=f.quote) if f else None) for name, f in result.fields.items()},
            abstention_reason=result.abstention_reason,
            agent=AgentOut(model_id=result.model, prompt_version=discovery_agent.PROMPT_VERSION,
                           agent_version=discovery_agent.AGENT_VERSION, latency_ms=result.latency_ms),
        )

    @app.post("/v1/analysis/run", response_model=AnalysisRunResponse, dependencies=[Depends(require_service_token)])
    def analysis_run(request: AnalysisRunRequest) -> AnalysisRunResponse:
        try:
            domain_request = request.to_domain()
        except ValueError:
            # The analyzers' own validation (bad zone, conflicting schedules, …). Their messages can
            # contain input values, so only a stable code goes out (orchestration.py docstring).
            raise HTTPException(status_code=422, detail="INVALID_ANALYSIS_REQUEST") from None
        result = run_analysis(domain_request)  # deterministic; an unexpected error is a bug -> 500
        log.info("analysis request_id=%s status=%s", request.request_id, result.status.value)
        return to_response(result)

    @app.post("/v1/value/assess", response_model=ValueAssessResponse, dependencies=[Depends(require_service_token)])
    def value_assess(request: ValueAssessRequest) -> ValueAssessResponse:
        try:
            response = assess(request)
        except ValueError:
            # The typed schema refused an input (e.g. importance 7). Its message names a field,
            # but only a stable code goes out.
            raise HTTPException(status_code=422, detail="INVALID_VALUE_REQUEST") from None
        log.info("value request_id=%s items=%d", request.request_id, len(response.assessments))
        return response

    @app.post("/v1/chat/respond", response_model=ChatRespondResponse, dependencies=[Depends(require_service_token)])
    def chat_respond(request: ChatRespondRequest) -> ChatRespondResponse:
        if request.messages[-1].role != "user":
            raise HTTPException(status_code=422, detail="INVALID_CHAT_REQUEST")
        rounds = tuple(
            chatbot_agent.ToolRound(
                calls=tuple(chatbot_agent.ToolCall(c.id, c.name, c.arguments) for c in r.calls),
                results=tuple(chatbot_agent.ToolResult(x.call_id, x.name, x.content) for x in r.results),
            )
            for r in request.tool_rounds
        )
        try:
            step = chat_step([m.model_dump() for m in request.messages], rounds, request.allowed_tools)
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except chatbot_agent.ChatUnavailable as error:
            # The code and the request id only — never the conversation (ARCHITECTURE.md §13).
            log.warning("chat request_id=%s failed: %s", request.request_id, error.code)
            raise HTTPException(status_code=503, detail=error.code) from None
        log.info("chat request_id=%s status=%s tools=%s dropped=%s latency_ms=%s", request.request_id, step.status,
                 ",".join(c.name for c in step.tool_calls) or "-", ",".join(step.dropped_calls) or "-", step.latency_ms)
        return ChatRespondResponse(
            request_id=request.request_id,
            status=step.status,
            tool_calls=[ToolCallWire(id=c.id, name=c.name, arguments=c.arguments) for c in step.tool_calls],
            answer=step.answer,
            rejection_reason=step.rejection_reason,
            agent=AgentOut(model_id=step.model, prompt_version=chatbot_agent.PROMPT_VERSION,
                           agent_version=chatbot_agent.AGENT_VERSION, latency_ms=step.latency_ms),
        )

    @app.post("/v1/research/lookup", response_model=LookupResponse, dependencies=[Depends(require_service_token)])
    def research_lookup(request: LookupRequest) -> LookupResponse:
        try:
            price_lookup.validate_request(request.provider, request.plan, request.country)
        except ValueError:
            raise HTTPException(status_code=422, detail="INVALID_LOOKUP_REQUEST") from None
        try:
            result = look_up(request.provider, request.plan, request.country)
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except price_lookup.ResearchUnavailable as error:
            log.warning("research request_id=%s failed: %s", request.request_id, error.code)
            raise _research_unavailable(error) from None
        log.info("research request_id=%s status=%s findings=%d verified=%d searches=%d dropped=%s latency_ms=%s",
                 request.request_id, result.status, len(result.findings), sum(f.verified for f in result.findings),
                 result.searches, ",".join(result.dropped) or "-", result.latency_ms)
        return LookupResponse(
            request_id=request.request_id,
            status=result.status,
            findings=[FindingOut(**f.__dict__) for f in result.findings],
            domains_version=price_lookup.DOMAINS_VERSION,
            searches=result.searches,
            dropped=list(result.dropped),
            agent=AgentOut(model_id=result.model, prompt_version=price_lookup.PROMPT_VERSION,
                           agent_version=price_lookup.AGENT_VERSION, latency_ms=result.latency_ms) if result.model else None,
        )

    @app.post("/v1/research/tax-lookup", response_model=TaxLookupResponse, dependencies=[Depends(require_service_token)])
    def research_tax_lookup(request: TaxLookupRequest) -> TaxLookupResponse:
        try:
            result = look_up_taxes(request.country)
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except price_lookup.ResearchUnavailable as error:
            log.warning("tax research request_id=%s failed: %s", request.request_id, error.code)
            raise _research_unavailable(error) from None
        log.info("tax research request_id=%s country=%s status=%s findings=%d verified=%d searches=%d dropped=%s",
                 request.request_id, request.country, result.status, len(result.findings),
                 sum(f.verified for f in result.findings), result.searches, ",".join(result.dropped) or "-")
        return TaxLookupResponse(
            request_id=request.request_id,
            status=result.status,
            findings=[TaxFindingOut(**f.__dict__) for f in result.findings],
            domains_version=tax_lookup.TAX_DOMAINS_VERSION,
            searches=result.searches,
            dropped=list(result.dropped),
            agent=AgentOut(model_id=result.model, prompt_version=tax_lookup.PROMPT_VERSION,
                           agent_version=tax_lookup.AGENT_VERSION, latency_ms=result.latency_ms) if result.model else None,
        )

    @app.post("/v1/research/news", response_model=NewsResponse, dependencies=[Depends(require_service_token)])
    def research_news(request: NewsRequest) -> NewsResponse:
        try:
            result = look_up_news(request.provider, request.country)
        except ValueError:
            raise HTTPException(status_code=422, detail="INVALID_PROVIDER") from None
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except price_lookup.ResearchUnavailable as error:
            log.warning("news research request_id=%s failed: %s", request.request_id, error.code)
            raise _research_unavailable(error) from None
        log.info("news research request_id=%s status=%s items=%d searches=%d dropped=%s", request.request_id,
                 result.status, len(result.items), result.searches, ",".join(result.dropped) or "-")
        return NewsResponse(
            request_id=request.request_id,
            status=result.status,
            items=[NewsItemOut(**i.__dict__) for i in result.items],
            sources_version=news_lookup.SOURCES_VERSION,
            searches=result.searches,
            dropped=list(result.dropped),
            agent=AgentOut(model_id=result.model, prompt_version=news_lookup.PROMPT_VERSION,
                           agent_version=news_lookup.AGENT_VERSION, latency_ms=result.latency_ms) if result.model else None,
        )

    @app.post("/v1/recommendations/generate", response_model=recommendation_wire.RecommendationGenerateResponse,
              dependencies=[Depends(require_service_token)])
    def recommendations_generate(
            request: recommendation_wire.RecommendationGenerateRequest) -> recommendation_wire.RecommendationGenerateResponse:
        try:
            items = recommendation_wire.to_items(request)
        except ValueError:
            # A price the Financial Analyzer refuses. Its message can contain input values: only a code goes out.
            raise HTTPException(status_code=422, detail="INVALID_RECOMMENDATION_REQUEST") from None
        try:
            result = recommend(items, request.as_of, includes_all_subscriptions=request.includes_all_subscriptions)
        except MissingCredentialError:
            raise HTTPException(status_code=503, detail="LLM_NOT_CONFIGURED") from None
        except recommendation_agent.RecommendationUnavailable as error:
            # The code and the request id only — never names, prices or answers (ARCHITECTURE.md §13).
            log.warning("recommendation request_id=%s failed: %s", request.request_id, error.code)
            raise HTTPException(status_code=503, detail=error.code) from None
        rejected = [o for o in result.items if o.status == recommendation_agent.REJECTED]
        log.info("recommendation request_id=%s items=%d validated=%d rejected=%d reasons=%s dropped=%d latency_ms=%s",
                 request.request_id, len(result.items), len(result.items) - len(rejected), len(rejected),
                 ",".join(sorted({r for o in rejected for r in o.rejection_reasons})) or "-", len(result.dropped),
                 result.latency_ms)
        return recommendation_wire.to_response(request.request_id, result)

    return app
