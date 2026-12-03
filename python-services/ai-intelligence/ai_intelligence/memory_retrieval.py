"""Offline vector ranking. No model, network, storage or authorization provider."""
from dataclasses import dataclass, field
from math import fsum, hypot, isfinite
import re

from .memory_references import (
    MAX_CANDIDATES, MAX_RESULTS, MemoryReference, SourceReference, select_references,
)

MAX_DIMENSIONS = 2048
_MODEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}", re.ASCII)


@dataclass(frozen=True, slots=True)
class Embedding:
    model: str
    values: tuple[float, ...] = field(repr=False)

    def __post_init__(self) -> None:
        if type(self.model) is not str or not _MODEL.fullmatch(self.model):
            raise ValueError("Invalid embedding model")
        if type(self.values) is not tuple or not 1 <= len(self.values) <= MAX_DIMENSIONS:
            raise ValueError("Invalid embedding dimensions")
        # Bound coordinates before arithmetic, including huge integers.
        if any(type(v) not in (int, float) or not -1e6 <= v <= 1e6
               for v in self.values):
            raise ValueError("Invalid embedding coordinate")
        if not any(self.values):
            raise ValueError("Zero embedding")

    def unit(self) -> tuple[float, ...]:
        # Scale first, so even subnormal finite coordinates normalize safely.
        scale = max(abs(v) for v in self.values)
        scaled = tuple(v / scale for v in self.values)
        norm = hypot(*scaled)
        return tuple(v / norm for v in scaled)


@dataclass(frozen=True, slots=True)
class EmbeddedReference:
    reference: MemoryReference
    embedding: Embedding = field(repr=False)

    def __post_init__(self) -> None:
        if type(self.reference) is not MemoryReference or type(self.embedding) is not Embedding:
            raise ValueError("Invalid embedded reference")


@dataclass(frozen=True, slots=True)
class RankedReference:
    reference: MemoryReference
    score: float


def rank_references(
    *, owner_id: str, query: Embedding, candidates: tuple[EmbeddedReference, ...],
    allowed_sources: frozenset[SourceReference], deleted_conversations: frozenset[str],
    limit: int = 5, minimum_score: float = 0.0,
) -> tuple[RankedReference, ...]:
    """Rank supplied vectors within current fixture scope; return references only.

    The caller must supply trusted source authorization, not browser claims.
    Candidates are bounded and scores never establish authority. Recheck source
    access and deletion before resolving text or disclosing it to a provider.
    Model IDs must identify an exact embedding model/version/configuration.
    """
    if (type(query) is not Embedding or type(candidates) is not tuple
            or len(candidates) > MAX_CANDIDATES or type(limit) is not int
            or not 1 <= limit <= MAX_RESULTS or type(minimum_score) not in (int, float)
            or not -1 <= minimum_score <= 1):
        raise ValueError("Invalid retrieval input")
    seen: dict[str, EmbeddedReference] = {}
    for item in candidates:
        if type(item) is not EmbeddedReference:
            raise ValueError("Invalid retrieval candidate")
        if seen.setdefault(item.reference.memory_id, item) != item:
            raise ValueError("Conflicting embedded reference")

    # select_references is capped at MAX_RESULTS. Filter every candidate before
    # scoring, not only the first 20, using the validated scope below.
    select_references(owner_id=owner_id, candidates=(), allowed_sources=allowed_sources,
                      deleted_conversations=deleted_conversations)
    q = query.unit()
    ranked = []
    for item in seen.values():
        ref = item.reference
        if (ref.source.owner_id != owner_id or ref.source not in allowed_sources
                or ref.source.conversation_id in deleted_conversations):
            continue
        vector = item.embedding
        if vector.model != query.model or len(vector.values) != len(q):
            # Do not mix incompatible embedding spaces or silently hide a bad
            # authorized projection. Unauthorized vectors are never scored.
            raise ValueError("Incompatible embedding space")
        score = fsum(a * b for a, b in zip(q, vector.unit(), strict=True))
        if not isfinite(score):
            raise ValueError("Invalid similarity score")
        score = min(1.0, max(-1.0, score))
        if score >= minimum_score:
            ranked.append(RankedReference(ref, score))
    ranked.sort(key=lambda result: (-result.score, result.reference.memory_id))
    return tuple(ranked[:limit])
