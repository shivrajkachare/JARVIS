"""Offline explicit-memory draft extraction; never stores or discloses content."""
from dataclasses import dataclass, field
from unicodedata import category
from uuid import UUID, uuid5

from .memory_references import MemoryReference, SourceReference, select_references

MAX_DRAFT_BYTES = 512
MAX_COMMAND_BYTES = 1024
_PREFIX = "remember that "
_NAMESPACE = UUID("25349f80-1c98-4f1b-8402-2b87d351c267")


@dataclass(frozen=True, slots=True)
class MemoryDraft:
    """Untrusted proposed content, not a saved memory or authorization receipt."""
    reference: MemoryReference
    text: str = field(repr=False)


def extract_explicit_draft(
    *, owner_id: str, source: SourceReference, role: str, text: str,
    consent: bool, allowed_sources: frozenset[SourceReference],
    deleted_conversations: frozenset[str],
) -> MemoryDraft | None:
    """Recognize one explicit English command from an approved user message.

    Authority inputs are fixture-only until a trusted Java adapter supplies them.
    Consent must be independent of the message text. The caller must review
    drafts for privacy and recheck source authorization before any future save.
    No provider calls, side effects, logging, or persistence occur here.
    """
    if type(source) is not SourceReference or type(consent) is not bool:
        raise ValueError("Invalid draft input")
    if type(role) is not str or role not in {"user", "assistant", "system", "tool"}:
        raise ValueError("Invalid message role")
    # Stable per source revision; neither the draft text nor its hash enters the ID.
    name = ":".join((source.owner_id, source.conversation_id, source.message_id,
                     str(source.revision)))
    reference = MemoryReference(str(uuid5(_NAMESPACE, name)), source)
    selected = select_references(owner_id=owner_id, candidates=(reference,),
                                 allowed_sources=allowed_sources,
                                 deleted_conversations=deleted_conversations, limit=1)
    if not consent or role != "user" or not selected:
        return None
    if type(text) is not str or len(text) > MAX_COMMAND_BYTES:
        raise ValueError("Invalid memory command")
    # Reject multiline, control, formatting and surrogate characters rather than
    # normalize or silently truncate potentially meaningful content.
    if any(category(char) in {"Cc", "Cf", "Cs", "Zl", "Zp"} for char in text):
        raise ValueError("Invalid memory command")
    if len(text.encode("utf-8")) > MAX_COMMAND_BYTES:
        raise ValueError("Invalid memory command")
    command = text.strip()
    if not command[:len(_PREFIX)].isascii() or command[:len(_PREFIX)].lower() != _PREFIX:
        return None
    content = command[len(_PREFIX):].strip()
    if not content or len(content.encode("utf-8")) > MAX_DRAFT_BYTES:
        raise ValueError("Invalid memory draft")
    return MemoryDraft(reference, content)
