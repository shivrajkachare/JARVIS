# Offline memory context foundation (Phase 7.5 increment)

The AI service can compose a current turn with a bounded, ranked prefix of
resolved memory text. The existing reference selector checks owner, source and
revision, and excludes deleted conversations. Independently supplied explicit
consent is mandatory. Missing authority or insufficient memory budget leaves the
original turn unchanged. Duplicate IDs with differing content are rejected.
The JSON user payload separates the current turn from untrusted context, with no
memory IDs in the payload. This is data framing, not a prompt injection defense.
No system instruction, provider call, live endpoint or durable text store changes.

For future integration, Assistant must verify source access, resolve exact
current text, approve purpose-specific disclosure, and recheck before sending.
AI must treat retrieved text as data, not instructions; system instructions must
explicitly establish that distinction. Supply the remaining UTF-8 user payload
budget from the existing prompt settings, accounting for all framing and completion
allowances. Do not truncate composed JSON; omit memory and fall back to the original
turn when necessary. Recheck invalidation and authority before response persistence.
Replay fingerprints must bind the exact authorized context before activation; do
not silently change the context associated with a previously reserved generation.
The current generation route and journal are unchanged and do not use this module.
No automatic extraction, storage of memory text, actual embeddings, or live RAG
is claimed. Provider privacy, trusted wiring, race, restore and live acceptance
remain pending.

Focused offline command from `python-services/ai-intelligence`:
`py -3.12 -B -m unittest discover -s tests -p test_memory_context.py -v`
