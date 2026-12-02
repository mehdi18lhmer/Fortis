"""Private FastAPI app: the endpoints Spring Boot calls (ARCHITECTURE.md §11.2).

Implemented now:

- ``GET  /v1/health`` — status and versions only, no user data, no authentication.
- ``POST /v1/discovery/extract`` — one receipt text in, the Discovery Agent's checked proposal out.
- ``POST /v1/analysis/run`` — one user's authorized prices + renewal schedules in, the deterministic
  Financial Analyzer and Monitoring Engine results out (``analysis_wire.py``). No LLM.
- ``POST /v1/value/assess`` — prices + questionnaire answers in, the DRAFT Value Assessment Policy's
  levels out (``value_wire.py``). No LLM.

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

import hmac
import logging
import os
from collections.abc import Callable
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from fortis_ai.agents import discovery as discovery_agent
from fortis_ai.api.analysis_wire import AnalysisRunRequest, AnalysisRunResponse, to_response
from fortis_ai.api.value_wire import ValueAssessRequest, ValueAssessResponse, assess
from fortis_ai.config import MissingCredentialError, load_env
from fortis_ai.orchestration.analysis import run_analysis

SCHEMA_VERSION = "ai-api-v1"
TOKEN_HEADER = "X-Fortis-Service-Token"

log = logging.getLogger("fortis_ai.api")

Extractor = Callable[[str], discovery_agent.DiscoveryResult]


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


def _configured_token() -> str | None:
    return os.environ.get("FORTIS_AI_SERVICE_TOKEN") or None


def require_service_token(token: Annotated[str | None, Header(alias=TOKEN_HEADER)] = None) -> None:
    expected = _configured_token()
    if expected is None:
        raise HTTPException(status_code=503, detail="Service token is not configured.")
    # compare_digest takes the same time whatever the input, so the token cannot be guessed by timing.
    if token is None or not hmac.compare_digest(token.encode(), expected.encode()):
        raise HTTPException(status_code=401, detail="Invalid service token.")


def create_app(extractor: Extractor | None = None) -> FastAPI:
    """Build the app. Tests pass a fake ``extractor``; production uses the Groq-backed Discovery Agent."""
    load_env()  # repository-root .env, without overriding real environment variables
    extract = extractor or discovery_agent.discover
    app = FastAPI(title="Fortis AI (private)", docs_url=None, redoc_url=None, openapi_url=None)

    @app.exception_handler(RequestValidationError)
    async def invalid_request(_request: Request, error: RequestValidationError) -> JSONResponse:
        # FastAPI's default 422 body echoes the rejected INPUT (it could be a receipt). Send only
        # where the problem is and its type, never the value.
        where = [{"loc": [str(part) for part in e.get("loc", ())], "type": e.get("type")} for e in error.errors()]
        return JSONResponse(status_code=422, content={"detail": "INVALID_REQUEST", "errors": where[:20]})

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
        log.info("discovery request_id=%s status=%s dropped=%s latency_ms=%s",
                 request.request_id, result.status, ",".join(result.dropped) or "-", result.latency_ms)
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

    return app
