import asyncio
import logging
import os
import random
import re
from collections.abc import AsyncIterator, Mapping
from dataclasses import dataclass

import httpx
from groq import APIConnectionError, APIError, APIStatusError, APITimeoutError, AsyncGroq

from .prompts import context_cost, text_size
from .provider import ProviderFailure, ProviderInput, ProviderOutput, TokenUsage

_ORIGIN = "https://api.groq.com"
_PATH = "/openai/v1/chat/completions"
_MODELS = frozenset({"openai/gpt-oss-20b", "openai/gpt-oss-120b"})
_MAX_RESPONSE = 64 * 1024


@dataclass(frozen=True)
class ProviderSettings:
    provider: str = "disabled"
    model: str = "openai/gpt-oss-20b"
    external_disclosure: bool = False
    max_completion_tokens: int = 512
    context_budget: int = 8192
    timeout: float = 5
    max_attempts: int = 2


class _BoundedStream(httpx.AsyncByteStream):
    def __init__(self, stream: httpx.AsyncByteStream):
        self._stream = stream

    async def __aiter__(self) -> AsyncIterator[bytes]:
        count = 0
        async for chunk in self._stream:
            count += len(chunk)
            if count > _MAX_RESPONSE:
                raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE")
            yield chunk

    async def aclose(self) -> None:
        await self._stream.aclose()


class _GroqTransport(httpx.AsyncBaseTransport):
    def __init__(self, transport: httpx.AsyncBaseTransport):
        self._transport = transport

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if (request.method != "POST" or request.url != httpx.URL(_ORIGIN + _PATH)):
            raise ProviderFailure(503, "PROVIDER_UNAVAILABLE")
        response = await self._transport.handle_async_request(request)
        if response.headers.get("content-encoding", "identity").lower() != "identity":
            await response.aclose()
            raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE")
        # MockTransport can return a materialized response. Real HTTP transport returns a stream.
        if response.is_stream_consumed:
            if len(response.content) > _MAX_RESPONSE:
                raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE")
        else:
            response.stream = _BoundedStream(response.stream)
        return response

    async def aclose(self) -> None:
        await self._transport.aclose()


def create_provider(settings: ProviderSettings, *, environment: Mapping[str, str] | None = None,
                    transport: httpx.AsyncBaseTransport | None = None) -> "GroqProvider":
    if settings.provider != "groq" or settings.external_disclosure is not True:
        raise ProviderFailure(503, "PROVIDER_DISABLED")
    if (settings.model not in _MODELS or not 1 <= settings.max_completion_tokens <= 2048
            or not settings.max_completion_tokens + 256 < settings.context_budget <= 16_384
            or not 0 < settings.timeout <= 6 or settings.max_attempts not in (1, 2)):
        raise ProviderFailure(503, "INVALID_PROVIDER_CONFIGURATION")
    env = os.environ if environment is None else environment
    key = env.get("GROQ_API_KEY", "")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,512}", key):
        raise ProviderFailure(503, "PROVIDER_CREDENTIAL_UNAVAILABLE")
    if env.get("GROQ_LOG"):
        raise ProviderFailure(503, "INVALID_PROVIDER_CONFIGURATION")
    timeout = httpx.Timeout(min(settings.timeout, 3), connect=min(1.5, settings.timeout))
    network = transport if transport is not None else httpx.AsyncHTTPTransport(
        trust_env=False, retries=0, limits=httpx.Limits(max_connections=8, max_keepalive_connections=2),
    )
    http = httpx.AsyncClient(transport=_GroqTransport(network), timeout=timeout, trust_env=False,
                             follow_redirects=False, headers={"Accept-Encoding": "identity"})
    client = AsyncGroq(api_key=key, base_url=_ORIGIN, max_retries=0, timeout=timeout, http_client=http)
    return GroqProvider(settings, client)


class GroqProvider:
    def __init__(self, settings: ProviderSettings, client: AsyncGroq):
        self._settings = settings
        self._client = client

    async def aclose(self):
        await self._client.close()

    async def generate(self, request: ProviderInput, authorize) -> ProviderOutput:
        settings = self._settings
        try:
            if tuple(message.role for message in request.messages) != ("system", "user"):
                raise ValueError("Invalid prompt roles")
            if (not 1 <= request.max_completion_tokens <= settings.max_completion_tokens
                    or context_cost(request.messages, request.max_completion_tokens) > settings.context_budget):
                raise ProviderFailure(422, "PROVIDER_CONTEXT_LIMIT")
        except ValueError:
            raise ProviderFailure(422, "INVALID_PROVIDER_INPUT") from None
        if any(logging.getLogger(name).isEnabledFor(logging.DEBUG)
               for name in ("groq", "groq._base_client", "httpx", "httpcore")):
            raise ProviderFailure(503, "INVALID_PROVIDER_CONFIGURATION")
        try:
            async with asyncio.timeout(settings.timeout) as deadline:
                for attempt in range(settings.max_attempts):
                    await authorize()
                    try:
                        return await self._send(request)
                    except APIStatusError as failure:
                        if failure.status_code in (401, 403):
                            raise ProviderFailure(503, "PROVIDER_AUTHENTICATION_FAILED") from None
                        if failure.status_code != 429:
                            raise ProviderFailure(503, "PROVIDER_UNAVAILABLE") from None
                        retry = self._retry_after(failure.response)
                        delay = None if retry is None else retry + random.uniform(0.02, 0.05)
                        if attempt + 1 >= settings.max_attempts or delay is None or not self._fits(deadline, delay):
                            raise ProviderFailure(429, "PROVIDER_RATE_LIMITED", retry) from None
                    except APIConnectionError as failure:
                        cause = failure.__cause__
                        if isinstance(cause, ProviderFailure):
                            raise cause from None
                        delay = random.uniform(0.05, 0.15)
                        if (attempt + 1 >= settings.max_attempts or not isinstance(cause, (httpx.ConnectError, httpx.ConnectTimeout))
                                or not self._fits(deadline, delay)):
                            if isinstance(failure, APITimeoutError):
                                raise ProviderFailure(504, "PROVIDER_TIMEOUT") from None
                            raise ProviderFailure(503, "PROVIDER_UNAVAILABLE") from None
                    except (APIError, ValueError, TypeError, AttributeError):
                        raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE") from None
                    await asyncio.sleep(delay)
        except TimeoutError:
            raise ProviderFailure(504, "PROVIDER_TIMEOUT") from None
        raise ProviderFailure(503, "PROVIDER_UNAVAILABLE")

    async def _send(self, request: ProviderInput) -> ProviderOutput:
        response = await self._client.chat.completions.create(
            model=self._settings.model,
            messages=[{"role": message.role, "content": message.text} for message in request.messages],
            max_completion_tokens=request.max_completion_tokens, stream=False, n=1,
            reasoning_effort="low", include_reasoning=False,
        )
        if response.model != self._settings.model or len(response.choices) != 1:
            raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE")
        choice = response.choices[0]
        message = choice.message
        content = message.content
        if (choice.finish_reason != "stop" or message.role != "assistant" or message.tool_calls
                or message.function_call):
            raise ProviderFailure(503, "INVALID_PROVIDER_RESPONSE")
        text_size(content)
        usage = response.usage
        return ProviderOutput(content, None if usage is None else TokenUsage(
            self._token_count(usage.prompt_tokens), self._token_count(usage.completion_tokens),
            self._token_count(usage.total_tokens),
        ))

    @staticmethod
    def _token_count(value: int | None) -> int | None:
        return value if type(value) is int and value >= 0 else None

    @staticmethod
    def _retry_after(response: httpx.Response) -> int | None:
        value = response.headers.get("retry-after", "")
        if re.fullmatch(r"[0-9]{1,5}", value) and int(value) <= 86_400:
            return int(value)
        return None

    @staticmethod
    def _fits(deadline: asyncio.Timeout, delay: float) -> bool:
        return asyncio.get_running_loop().time() + delay + 0.25 < deadline.when()
