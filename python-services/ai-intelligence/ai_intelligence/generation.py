import asyncio
import json
import re
import time
from collections.abc import Awaitable, Callable
from hashlib import sha256
from hmac import digest
from typing import Annotated, Literal
from uuid import uuid4

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator

from security_contracts.delegation import Grant

from .app import problem
from .generation_journal import Journal, State
from .generation_security import GenerationSecurity
from .provider import Provider, ProviderFailure, ProviderInput

PATH = "/api/v1/generation-requests"
MAX_BODY = 100_000
UUID_PATTERN = r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
Identifier = Annotated[str, Field(pattern=f"^{UUID_PATTERN}$", min_length=36, max_length=36)]


class GenerationMessage(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    schemaVersion: Literal[1]
    conversationId: Identifier
    messageId: Identifier
    correlationId: Identifier
    text: str = Field(min_length=1, max_length=16_384, repr=False)

    @field_validator("schemaVersion", mode="before")
    @classmethod
    def integer_version(cls, value):
        if type(value) is not int:
            raise ValueError("The schema version must be an integer")
        return value

    @field_validator("text")
    @classmethod
    def utf8_text(cls, value: str) -> str:
        if not value.strip() or "\0" in value or len(value.encode("utf-8")) > 16_384:
            raise ValueError("Invalid generation text")
        return value


def _unique_fields(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON field")
        result[key] = value
    return result


def _reject_constant(_value):
    raise ValueError("Invalid JSON constant")


def _header(request: Request, name: str) -> str | None:
    values = request.headers.getlist(name)
    if len(values) > 1:
        raise ProviderFailure(400, "AMBIGUOUS_HEADER")
    return values[0] if values else None


async def _read(request: Request) -> GenerationMessage:
    media = _header(request, "content-type") or ""
    if not re.fullmatch(r"application/json(?:\s*;\s*charset\s*=\s*(?:utf-8|\"utf-8\"))?", media, re.I):
        raise ProviderFailure(415, "UNSUPPORTED_MEDIA_TYPE")
    length = _header(request, "content-length")
    if length is not None:
        if not re.fullmatch(r"[0-9]{1,12}", length):
            raise ProviderFailure(400, "INVALID_LENGTH")
        if int(length) > MAX_BODY:
            raise ProviderFailure(413, "REQUEST_TOO_LARGE")
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > MAX_BODY:
            raise ProviderFailure(413, "REQUEST_TOO_LARGE")
        body.extend(chunk)
    try:
        value = json.loads(body.decode("utf-8"), object_pairs_hook=_unique_fields, parse_constant=_reject_constant)
    except (ValueError, RecursionError):
        raise ProviderFailure(400, "INVALID_JSON") from None
    try:
        return GenerationMessage.model_validate(value)
    except ValidationError:
        raise ProviderFailure(422, "VALIDATION_FAILED") from None


class GenerationReceiver:
    def __init__(self, *, security: GenerationSecurity, journal: Journal, provider: Provider,
                 policy: Callable[[Grant, GenerationMessage, str], Awaitable[bool]],
                 fingerprint_key: bytes, concurrency: int = 2, timeout: float = 8):
        if (not all((security, journal, provider, callable(policy))) or len(fingerprint_key) < 32
                or not 1 <= concurrency <= 8 or not 0 < timeout <= 10):
            raise ValueError("Invalid generation receiver configuration")
        self._security = security
        self._journal = journal
        self._provider = provider
        self._policy = policy
        self._fingerprint_key = fingerprint_key
        self._concurrency = concurrency
        self._timeout = timeout
        self._active = 0

    async def handle(self, request: Request) -> GenerationMessage:
        # One event loop per worker. Admission covers body streaming, security, storage and provider calls.
        if self._active >= self._concurrency:
            raise ProviderFailure(429, "GENERATION_BUSY", 1)
        self._active += 1
        try:
            async with asyncio.timeout(self._timeout):
                return await self._generate(request)
        except TimeoutError:
            raise ProviderFailure(504, "GENERATION_TIMEOUT") from None
        finally:
            self._active -= 1

    async def _generate(self, request: Request) -> GenerationMessage:
        auth = _header(request, "authorization") or ""
        scheme, _, token = auth.partition(" ")
        if scheme.lower() != "bearer" or not token or len(token) > 4096:
            raise ProviderFailure(401, "INVALID_DELEGATION")
        turn = await _read(request)
        if (_header(request, "idempotency-key") != turn.messageId
                or _header(request, "x-correlation-id") != turn.correlationId):
            raise ProviderFailure(400, "IDENTIFIER_MISMATCH")
        request.state.generation_correlation = turn.correlationId
        grant = self._security.authenticate(request.scope, token, turn.conversationId)
        if grant is None:
            raise ProviderFailure(401, "INVALID_DELEGATION")

        async def check_policy(phase: str):
            if time.time() >= grant.expires or await self._policy(grant, turn, phase) is not True:
                raise ProviderFailure(403, "GENERATION_DENIED")
            if time.time() >= grant.expires:
                raise ProviderFailure(403, "GENERATION_DENIED")

        await check_policy("receive")
        fingerprint = digest(self._fingerprint_key, b"generation:v1\0" + turn.text.encode("utf-8"), sha256)
        claim = str(uuid4())
        decision = await self._journal.reserve(grant, turn.messageId, turn.correlationId, fingerprint, claim)
        if decision.state is State.GRANT_REJECTED:
            raise ProviderFailure(401, "INVALID_DELEGATION")
        if decision.state is State.CONFLICT:
            raise ProviderFailure(409, "GENERATION_CONFLICT")
        if decision.state is State.COMPLETED:
            await check_policy("return")
            return self._response(turn, decision.text)
        if decision.state is not State.RESERVED:
            raise ProviderFailure(503, "GENERATION_UNAVAILABLE")
        await check_policy("disclose")
        response = await self._provider.generate(ProviderInput(turn.text), lambda: check_policy("disclose"))
        result = self._response(turn, response.text)
        await check_policy("return")
        if not await self._journal.complete(grant, turn.messageId, claim, result.text):
            raise ProviderFailure(503, "GENERATION_UNAVAILABLE")
        await check_policy("return")
        return result

    @staticmethod
    def _response(turn: GenerationMessage, text: str | None) -> GenerationMessage:
        try:
            return GenerationMessage(schemaVersion=1, conversationId=turn.conversationId,
                                     messageId=turn.messageId, correlationId=turn.correlationId, text=text)
        except ValidationError:
            raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE") from None

    def install(self, app: FastAPI) -> None:
        @app.post(PATH, response_model=GenerationMessage)
        async def generate(request: Request):
            correlations = request.headers.getlist("x-correlation-id")
            request.state.generation_correlation = (
                correlations[0] if len(correlations) == 1 and re.fullmatch(UUID_PATTERN, correlations[0])
                else str(uuid4())
            )
            try:
                response = await self.handle(request)
            except ProviderFailure as failure:
                headers = {}
                if failure.status == 401:
                    headers["WWW-Authenticate"] = "Bearer"
                if failure.retry_after is not None:
                    headers["Retry-After"] = str(failure.retry_after)
                response = problem(request, failure.status, failure.code, "Generation request could not be completed",
                                   headers)
            except Exception:
                response = problem(request, 503, "GENERATION_UNAVAILABLE", "Generation request could not be completed")
            if isinstance(response, GenerationMessage):
                response = JSONResponse(response.model_dump())
            response.headers["X-Correlation-Id"] = request.state.generation_correlation
            return response
