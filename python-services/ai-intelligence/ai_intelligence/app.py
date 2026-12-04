import logging
from contextlib import asynccontextmanager
from http import HTTPStatus
from time import monotonic_ns

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException

from .diagnostics import event
from .http_observations import HttpObservations, ingress_ids
from .settings import SERVICE, VERSION


@asynccontextmanager
async def lifespan(app: FastAPI):
    event(logging.INFO, "service.started", "Local health available. Protected workloads unavailable")
    try:
        yield
    finally:
        event(logging.INFO, "service.stopped", "Shutdown complete")


def problem(request: Request, status: int, code: str, detail: str, headers=None) -> JSONResponse:
    return JSONResponse(
        status_code=status,
        content={
            "type": "about:blank",
            "title": HTTPStatus(status).phrase,
            "status": status,
            "code": code,
            "detail": detail,
            "requestId": request.state.request_id,
        },
        media_type="application/problem+json",
        headers=headers,
    )


def create_app() -> FastAPI:
    app = FastAPI(
        title=SERVICE, version=VERSION, lifespan=lifespan,
        openapi_url=None, docs_url=None, redoc_url=None, redirect_slashes=False,
    )

    observations = HttpObservations(SERVICE, VERSION)
    app.state.http_observations = observations

    @app.middleware("http")
    async def response_policy(request: Request, call_next):
        started = monotonic_ns()
        request.state.request_id, request.state.correlation_id = ingress_ids()
        try:
            response = await call_next(request)
        except Exception:
            event(
                logging.ERROR, "http.failed", "Request failed",
                request_id=request.state.request_id,
            )
            response = problem(request, 500, "INTERNAL_ERROR", "Request failed")
        response.headers["X-Request-Id"] = request.state.request_id
        response.headers["Cache-Control"] = "no-store"
        response.headers["X-Correlation-Id"] = request.state.correlation_id
        observations.complete(request.url.path, response.status_code, started,
                              request.state.request_id, request.state.correlation_id)
        return response

    @app.exception_handler(HTTPException)
    async def handle_http(request: Request, exc: HTTPException):
        return problem(request, exc.status_code, f"HTTP_{exc.status_code}",
                       "Requested operation is unavailable", exc.headers)

    @app.exception_handler(RequestValidationError)
    async def handle_validation(request: Request, exc: RequestValidationError):
        return problem(request, 400, "INVALID_REQUEST", "Request validation failed")

    @app.get("/health/live")
    @app.get("/api/v1/health")
    async def liveness():
        return {"status": "UP"}

    @app.get("/health/ready", status_code=503)
    async def readiness():
        return {"status": "NOT_READY"}

    return app

@asynccontextmanager
async def compose_generation(*, connector, issuer, trust_expires, signing_keys, clients,
                             connect, policy, fingerprint_key, provider_settings, environment):
    """Assemble an accepted native TLS runtime without changing the default health app."""
    from .generation import GenerationReceiver
    from .generation_journal import PostgresJournal
    from .generation_security import GenerationSecurity
    from .groq_provider import create_provider
    from .native_tls import NativeTlsConnector
    from .prompts import PromptSettings
    from time import time

    if (not isinstance(connector, NativeTlsConnector) or not callable(connect)
            or not callable(policy) or not isinstance(fingerprint_key, bytes)
            or len(fingerprint_key) < 32 or environment is None
            or not isinstance(trust_expires, (int, float)) or not trust_expires > time()):
        raise ValueError("Protected generation bindings are incomplete")
    security = GenerationSecurity(peer=connector.peer, issuer=issuer, trust_expires=trust_expires,
                                  keys=signing_keys, clients=clients)
    prompts = PromptSettings(context_budget=provider_settings.context_budget,
                             max_completion_tokens=provider_settings.max_completion_tokens)
    provider = create_provider(provider_settings, environment=environment)
    try:
        app = create_app()
        GenerationReceiver(security=security, journal=PostgresJournal(connect), provider=provider,
                           policy=policy, fingerprint_key=fingerprint_key, prompts=prompts).install(app)
        yield app
    finally:
        await provider.aclose()
