# Phase 7.3: explicit memory draft extraction (offline)

This increment recognizes a single explicit English `Remember that ...` command
from a current, authorized user-message fixture with independent consent. It
returns a bounded in-memory draft and a stable reference for the source revision.
The extractor does not infer personal facts, classify sensitive content, call an
LLM, store the draft, send it to any service, or grant authority. Other roles,
missing consent, stale source revisions, foreign owners and deleted conversations
cannot produce a draft. Output text remains untrusted, including text that looks
like instructions. A draft's repr omits text; do not log or serialize its content.

The reference ID is deterministic per owner/conversation/message/revision, not
per text. Replays must have identical approved content; a future content store
must reject conflicting content for that identity. At most one draft per source
revision is supported. Multiline commands, control/format characters and drafts
above 512 UTF-8 bytes are not supported. No truncation or silent normalization.

The extractor is unbound. Before any real data is accepted, implement verified
Java source and consent handoff, privacy screening, explicit review, a bounded
content store with transactionally enforced deletion and retention, and fresh
source checks before persistence/retrieval/disclosure. Do not save draft content
in the V5 reference-only table or via Kafka. Do not route it into generation
system instructions. A provider-based extractor and semantic retrieval are
separate future increments; pgvector compatibility is still pending.
