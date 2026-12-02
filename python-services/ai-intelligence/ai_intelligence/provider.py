from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from typing import Literal, Protocol


@dataclass(frozen=True)
class PromptMessage:
    role: Literal["system", "user"]
    text: str = field(repr=False)


@dataclass(frozen=True)
class ProviderInput:
    messages: tuple[PromptMessage, ...] = field(repr=False)
    max_completion_tokens: int


@dataclass(frozen=True)
class TokenUsage:
    prompt_tokens: int | None
    completion_tokens: int | None
    total_tokens: int | None


@dataclass(frozen=True)
class ProviderOutput:
    text: str = field(repr=False)
    usage: TokenUsage | None = None


class ProviderFailure(Exception):
    def __init__(self, status: int, code: str, retry_after: int | None = None):
        super().__init__(code)
        self.status = status
        self.code = code
        self.retry_after = retry_after


class Provider(Protocol):
    async def generate(self, request: ProviderInput, authorize: Callable[[], Awaitable[None]]) -> ProviderOutput: ...
