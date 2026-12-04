# Offline memory retrieval foundation (Phase 7.4 increment)

The AI service ranks supplied, bounded embeddings using normalized cosine similarity.
No embedding model or provider is selected or called. No vector is stored. The fixture
model identifier must represent one exact embedding space; incompatible authorized
vectors fail closed. Results are ordered by score and memory UUID for stable ties.
Only references within the independently supplied owner/source/revision scope and
outside the deletion set are scored. Results contain no source text or vectors.

This is a standalone component, not a protected endpoint or an authorization decision.
Java Assistant must supply current authority, and recheck source access and deletion
before resolving content or disclosing it. Reconcile restore and Kafka invalidation
before enabling retrieval. The current reference migration does not store embeddings.
Provider selection, privacy, vector migration and pgvector Windows/PostgreSQL 18
compatibility, operational resource and integration acceptance remain separate gates.

Focused offline command from `python-services/ai-intelligence`:
`py -3.12 -B -m unittest discover -s tests -p test_memory_retrieval.py -v`
