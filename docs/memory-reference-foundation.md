# Memory reference persistence (Phase 7.2, offline)

The V5 migration is AI-owned and extends V1-V4 without changing their checksums.
It stores only UUID references and a source revision; no text, vector, preference
or provider payload. The adapter is deliberately unbound. `allowed_sources`
must come from a verified, current Java-authorized scope, never a browser or
untrusted event. A list result is a candidate, not authority for disclosure.

Writes serialize on `generation_conversation` using the existing journal lock
order. Exact memory-ID replay is idempotent; conflicting reuse fails without
changing an existing reference. The insert trigger checks the same barrier.
Invalidation deletes references in the transaction that updates the existing
barrier (including the Kafka receipt and generation purge where applicable).
Reads require the exact owner, conversation, message, revision and a clear
barrier in the database snapshot. A concurrent source revocation or deletion
can occur after this snapshot: recheck current Java source access and local
invalidation before any use. No live entry point is added.

Before activation, approve V5 migration ownership, restore reconciliation and
least-privilege grants. The AI runtime needs SELECT/INSERT/DELETE on
memory_reference, no UPDATE, TRUNCATE, DDL or trigger-disabling authority;
retain the existing scoped generation_conversation access. Trigger functions
are SECURITY INVOKER; the deletion path must have the DELETE grant and must
not acknowledge a failed transaction. Review direct function execution and
schema privileges with the migration owner. Never grant runtime ownership or
permission to remove/reset the terminal barrier. Verify that deployment
default ACLs do not add other access. No cross-service database access.

Live acceptance (deferred): apply V1-V5 in a disposable AI database, verify
grants, exact replay/conflict, concurrent insert vs deletion in both lock
orderings, trigger-enforced refusal of direct stale inserts, rollback when
purge fails, source-scoped reads, and backup/restore with deletion replay.
Reconcile invalidations and source access before restored data becomes
available. Establish retention/size limits and deletion evidence before real
data, and keep content-bearing projection, embedding, retrieval and provider
disclosure disabled until their respective gates pass. No pgvector needed
for this reference-only increment.
