"""Offline composition of a user turn with independently approved memory text."""
from dataclasses import dataclass, field
import json

from .memory_references import (
    MAX_CANDIDATES, MAX_RESULTS, MemoryReference, SourceReference, select_references,
)

MAX_TURN_BYTES = 16_384
MAX_MEMORY_BYTES = 512


def _text(value: str, maximum: int) -> None:
    if type(value) is not str or not value.strip() or "\0" in value or len(value) > maximum:
        raise ValueError("Invalid context text")
    try:
        size = len(value.encode("utf-8"))
    except UnicodeError:
        raise ValueError("Invalid context text") from None
    if size > maximum:
        raise ValueError("Invalid context text")


@dataclass(frozen=True, slots=True)
class ApprovedMemory:
    """Resolved text supplied by a future trusted adapter; not proof of authority."""
    reference: MemoryReference
    text: str = field(repr=False)

    def __post_init__(self) -> None:
        if type(self.reference) is not MemoryReference:
            raise ValueError("Invalid memory reference")
        _text(self.text, MAX_MEMORY_BYTES)


@dataclass(frozen=True, slots=True)
class ContextTurn:
    text: str = field(repr=False)
    used_references: tuple[MemoryReference, ...]


def compose_memory_turn(
    *, owner_id: str, turn: str, candidates: tuple[ApprovedMemory, ...],
    allowed_sources: frozenset[SourceReference], deleted_conversations: frozenset[str],
    consent: bool, available_bytes: int, limit: int = 5,
) -> ContextTurn:
    """Build an untrusted user payload, never a system prompt or provider request.

    Inputs are offline fixtures until Java supplies freshly verified source scope,
    approved resolved text and purpose-specific disclosure consent. A future caller
    must recheck that authority before transmission and must include the resulting
    bytes in its existing provider budget. No memory is emitted without consent.
    """
    _text(turn, MAX_TURN_BYTES)
    if (type(consent) is not bool or type(available_bytes) is not int
            or not 1 <= available_bytes <= MAX_TURN_BYTES
            or type(limit) is not int or not 1 <= limit <= MAX_RESULTS
            or type(candidates) is not tuple or len(candidates) > MAX_CANDIDATES):
        raise ValueError("Invalid context input")
    # Validate the whole set, including conflicts after the result limit.
    seen: dict[str, ApprovedMemory] = {}
    for item in candidates:
        if type(item) is not ApprovedMemory:
            raise ValueError("Invalid context candidate")
        if seen.setdefault(item.reference.memory_id, item) != item:
            raise ValueError("Conflicting memory content")
    selected = select_references(
        owner_id=owner_id, candidates=tuple(item.reference for item in seen.values()),
        allowed_sources=allowed_sources, deleted_conversations=deleted_conversations,
        limit=limit,
    )
    if not consent or len(turn.encode("utf-8")) > available_bytes:
        # Preserve the original turn. Its existing prompt builder owns truncation.
        return ContextTurn(turn, ())

    texts: list[str] = []
    used: list[MemoryReference] = []
    payload = turn
    for reference in selected:
        candidate = seen[reference.memory_id].text
        tentative = json.dumps(
            {"current_turn": turn, "untrusted_memory_context": [*texts, candidate]},
            ensure_ascii=False, separators=(",", ":"),
        )
        if len(tentative.encode("utf-8")) > available_bytes:
            # Keep the prefix of ranked candidates. Do not truncate memory text.
            break
        texts.append(candidate)
        used.append(reference)
        payload = tentative
    return ContextTurn(payload, tuple(used))
