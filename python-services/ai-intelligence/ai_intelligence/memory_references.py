"""Offline reference selection only; no authorization or memory content access."""

from dataclasses import dataclass
from uuid import UUID

MAX_REVISION = 9_007_199_254_740_991
MAX_CANDIDATES = 256
MAX_RESULTS = 20


def _require_id(value: str) -> None:
    if type(value) is not str or len(value) != 36:
        raise ValueError("Invalid identifier")
    try:
        canonical = str(UUID(value))
    except ValueError:
        raise ValueError("Invalid identifier") from None
    if canonical != value:
        raise ValueError("Invalid identifier")


@dataclass(frozen=True, slots=True)
class SourceReference:
    owner_id: str
    conversation_id: str
    message_id: str
    revision: int

    def __post_init__(self) -> None:
        for value in (self.owner_id, self.conversation_id, self.message_id):
            _require_id(value)
        if type(self.revision) is not int or not 1 <= self.revision <= MAX_REVISION:
            raise ValueError("Invalid source revision")


@dataclass(frozen=True, slots=True)
class MemoryReference:
    memory_id: str
    source: SourceReference

    def __post_init__(self) -> None:
        _require_id(self.memory_id)
        if type(self.source) is not SourceReference:
            raise ValueError("Invalid source reference")


def select_references(
    *, owner_id: str, candidates: tuple[MemoryReference, ...],
    allowed_sources: frozenset[SourceReference],
    deleted_conversations: frozenset[str], limit: int = 5,
) -> tuple[MemoryReference, ...]:
    """Filter bounded, preordered references against fixture authority inputs.

    This is not authentication. A future trusted adapter must supply current
    source scope, reconcile deletion barriers, and recheck before disclosure.
    Never use browser-supplied values as authorization inputs.
    """
    _require_id(owner_id)
    if (type(limit) is not int or not 1 <= limit <= MAX_RESULTS
            or type(candidates) is not tuple or len(candidates) > MAX_CANDIDATES
            or type(allowed_sources) is not frozenset or len(allowed_sources) > MAX_CANDIDATES
            or type(deleted_conversations) is not frozenset or len(deleted_conversations) > MAX_CANDIDATES):
        raise ValueError("Invalid selection bounds")
    if any(type(source) is not SourceReference or source.owner_id != owner_id
           for source in allowed_sources):
        raise ValueError("Invalid source scope")
    for conversation_id in deleted_conversations:
        _require_id(conversation_id)

    seen: dict[str, MemoryReference] = {}
    for candidate in candidates:
        if type(candidate) is not MemoryReference:
            raise ValueError("Invalid memory reference")
        prior = seen.setdefault(candidate.memory_id, candidate)
        if prior != candidate:
            raise ValueError("Conflicting memory reference")

    return tuple(candidate for candidate in seen.values()
                 if candidate.source.owner_id == owner_id
                 and candidate.source in allowed_sources
                 and candidate.source.conversation_id not in deleted_conversations)[:limit]
