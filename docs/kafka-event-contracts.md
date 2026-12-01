# Kafka event contracts and topic strategy

Phase 3.10 design and final review are complete. It follows the [service boundaries](service-boundaries.md), [data ownership](data-ownership.md), [network plan](service-ports.md) and [REST conventions](rest-api-conventions.md). Retain Apache Kafka 4.4.0 in KRaft mode, Java Spring Kafka and Python confluent-kafka. The [Kafka POC](../infrastructure/kafka-poc/README.md) verified basic Java/Python interoperability on the temporary laptop. Application integration testing is pending.

## REST and Kafka responsibilities

Use REST when the caller needs a bounded response from the current authority. Examples include authentication and permission decisions from Identity, submission and approval in Task, generation and retrieval requested by Assistant, media processing through Voice, and Desktop's atomic execution claim from Task. An execution claim stays synchronous even when work arrives through Kafka.

Use Kafka for durable asynchronous propagation after a local commit, independent worker dispatch and outcome reporting. A business event describes a committed fact. An execution request asks a worker to consider an attempt. A controlled command, such as a requested desktop action, is defined and authorized in Task and obtained through the REST claim. The Kafka request carries references and grants no authority. An execution result describes what a worker observed. Task alone decides the authoritative task and audit state. Do not implement synchronous request/response over Kafka.

## Initial topic catalog

Names use `jarvis.app.<domain>.<stream>.v<major>`. A future incompatible generation can use a new major topic after a coordinated cutover. Keep application records separate from `jarvis.poc.test`. Topic owners specify allowed writers and consumers. Disable automatic topic creation in the application baseline. Use isolated namespaces or clusters for test environments.

| Topic and owner | Producer and consumer | Purpose and v1 event types | Partition key and ordering | Consumer group | Retention and failure handling | Classification and scope |
| --- | --- | --- | --- | --- | --- | --- |
| `jarvis.app.conversation.changes.v1` · Assistant and Conversation | Assistant produces from its outbox. AI Intelligence consumes | Feed the memory projection with `conversation.memory-source-updated` and `conversation.memory-source-invalidated`. Use the same stream for updates, scope changes and deletion | Conversation ID. Publish source revisions in order per conversation and apply revision guards at AI | `jarvis.ai-intelligence.memory-projection.v1` | Shortest approved replay and outage window. Delete-based retention. Keep invalidation state independently. Bounded retry, then consumer quarantine and explicit recovery for an unresolved revision gap | Restricted conversation data. Synthetic fixtures only until privacy and transport controls are approved. Initial integrated text/memory slice |
| `jarvis.app.desktop.execution-requests.v1` · Task and Automation | Task produces from its outbox. Desktop Automation consumes | Dispatch eligible `desktop.execution-requested` work from approved manual or scheduled workflows | Task ID. Preserve dispatch append order per task. Task's attempt state governs valid order and exclusivity | `jarvis.desktop-automation.execution.v1` | Keep through a bounded worker outage and triage window. Claim eligibility expires independently of Kafka retention. Bounded retries before any effect, with consumer quarantine or explicit reconciliation on failure | Restricted operational references only. Initial authorized desktop slice, with one active worker for the designated target per environment |
| `jarvis.app.desktop.execution-results.v1` · Task and Automation | Desktop produces from its own journal. Task consumes | Report `desktop.execution-reported` outcomes such as success, confirmed failure, refusal or uncertain effect | Task ID. Order observed results within this stream. Accept only a known attempt and valid state transition | `jarvis.task-automation.desktop-results.v1` | Keep through a bounded reporting outage and reconciliation window. Retry durable result publication without repeating the action. Consumer quarantine holds rejected deliveries pending review | Restricted operational references and safe outcome codes. Initial authorized desktop slice |

Task owns scheduling, due-run deduplication, approval records and dispatch state in PostgreSQL. Scheduled desktop work uses the same request stream. Task can handle a supported internal workflow without a Kafka worker command. Kafka remains mandatory for the integrated application. No initial topic is needed for schedule ticks, approval decisions, status polling or per-user notifications. Clients read approval and task status through authorized REST. Revisit a narrowly scoped notification stream only when a real consumer requires it. Identity and Voice have no initial Kafka consumers. Their privacy and authorization duties remain in place. No job-platform topics are allocated.

## Envelope and compatibility

Encode keys as UTF-8 opaque IDs and values as UTF-8 JSON objects with lower camel case properties. Use an explicit interoperable serializer. Java type headers, native object serialization and Python pickle are outside the wire contract. Every event has the following fields.

| Field | Rule |
| --- | --- |
| `eventId` | Unique opaque string allocated by the producer once for the event. Reused across publication retries |
| `eventType` | Stable domain-qualified event name in the topic allowlist |
| `schemaVersion` | Positive integer contract revision for the event type, starting at `1` |
| `occurredAt` | RFC 3339 UTC timestamp with `Z`. Observability only, independent of business ordering |
| `producer` | Canonical service ID. Verify against allowed writers and transport identity. This field is not authentication |
| `correlationId` | Opaque workflow ID compatible with REST correlation rules. No identity or authority |
| `causationId` | ID of the immediate triggering event or durable operation. Null if there is no available causal reference |
| `aggregateId` | Owning conversation or task ID. Must equal the Kafka record key |
| `payload` | Object validated against the event type and revision. Includes only data required by the consumer |

Use opaque string identifiers with no embedded personal data. Use positive integer revisions that all clients can represent exactly. Define allowed fields and limits in version-controlled JSON schemas when implementing the contracts. Reject missing required fields and unsupported incompatible revisions. Tolerate additive optional fields within the documented compatibility window. Maintain reader compatibility before publishing a newer compatible revision. For breaking changes, test migration with a separately versioned topic or an explicitly coordinated consumer-first cutover and replay policy. Do not dual-dispatch executable work across topic versions. The contract cap is a proposed starting point of **16 KiB for the encoded value**, including its envelope. Benchmark and agree on aligned producer, broker, and consumer limits with overhead for key and headers. Do not send raw audio, attachments, full conversations, tokens, reusable claims, credentials or unrestricted personal content.

### Authorized memory source update

Key `con_example_01`. The excerpt is synthetic and illustrates an optional, tightly scoped projection input. It is present only under the approved privacy policy.

```json
{
  "eventId": "evt_example_01",
  "eventType": "conversation.memory-source-updated",
  "schemaVersion": 1,
  "occurredAt": "2026-12-01T17:00:00Z",
  "producer": "assistant-conversation",
  "correlationId": "cor_example_memory",
  "causationId": "op_example_turn",
  "aggregateId": "con_example_01",
  "payload": {
    "sourceRevision": 7,
    "sourceScopeId": "scope_example_01",
    "projectionExcerpt": "Prefers short summaries."
  }
}
```

### Memory source invalidation

Key `con_example_01`. The deletion signal has no content. Scope revocation uses the same event with a distinct reason.

```json
{
  "eventId": "evt_example_02",
  "eventType": "conversation.memory-source-invalidated",
  "schemaVersion": 1,
  "occurredAt": "2026-12-01T17:03:00Z",
  "producer": "assistant-conversation",
  "correlationId": "cor_example_delete",
  "causationId": "op_example_delete",
  "aggregateId": "con_example_01",
  "payload": {
    "sourceRevision": 8,
    "sourceScopeId": "scope_example_01",
    "reason": "DELETED"
  }
}
```

### Scheduled, eligible desktop execution request

Key `task_example_01`. The scheduled run has cleared Task's dispatch checks. The record contains an attempt and intended worker reference. Action arguments and executable authority come from Task's REST claim.

```json
{
  "eventId": "evt_example_03",
  "eventType": "desktop.execution-requested",
  "schemaVersion": 1,
  "occurredAt": "2026-12-01T17:05:00Z",
  "producer": "task-automation",
  "correlationId": "cor_example_task",
  "causationId": "run_example_01",
  "aggregateId": "task_example_01",
  "payload": {
    "attemptId": "attempt_example_01",
    "targetWorkerId": "worker_example_01",
    "taskRevision": 3
  }
}
```

### Uncertain desktop result

Key `task_example_01`. Task records the ambiguous effect and blocks automatic replay pending reconciliation.

```json
{
  "eventId": "evt_example_04",
  "eventType": "desktop.execution-reported",
  "schemaVersion": 1,
  "occurredAt": "2026-12-01T17:05:03Z",
  "producer": "desktop-automation",
  "correlationId": "cor_example_task",
  "causationId": "evt_example_03",
  "aggregateId": "task_example_01",
  "payload": {
    "attemptId": "attempt_example_01",
    "outcome": "UNCERTAIN",
    "code": "EXTERNAL_EFFECT_UNCONFIRMED"
  }
}
```

## Ordering, acknowledgements and recovery

- Start with **one partition per topic**, replication factor **1**, and one consumer instance per active group in the local development profile. RF 1 provides no replica redundancy. Kafka preserves record order within a partition, with no global order across partitions or topics. Key by aggregate and publish earlier pending outbox revisions before newer ones for that aggregate. Consumers still enforce revision and state rules. If more partitions are needed, benchmark first. Partitions added in place can change key mapping. Use a quiesced or versioned migration and verify ordering continuity before resuming.
- Use `acks=all` with producer idempotence explicitly enabled and compatible retry and in-flight settings. Mark an outbox or journal record published only after broker delivery acknowledgement. For confluent-kafka use delivery reports and bounded polling for callbacks. A crash between acknowledgement and marking publication can cause a resend with the same event ID. Kafka producer idempotence alone does not deduplicate that resend across restarted producers. [Kafka 4.4 producer configuration](https://kafka.apache.org/44/configuration/producer-configs/) · [Confluent Python client overview](https://docs.confluent.io/kafka-clients/python/current/overview.html)
- Use **at-least-once handling** with manual progress. Disable automatic offset commits. In Spring Kafka use an explicit acknowledgement mode that advances only after a durable outcome and configure error handling to preserve this rule. In confluent-kafka disable automatic offset storage where managing progress explicitly, and use a verified explicit commit for the next offset after completion. Commit only the contiguous processed prefix of a partition. Never commit past unfinished work because a later callback completed. Handle commit failures and rebalances as potential redelivery. Stop or fence work on revoked partitions and never commit stale ownership. Begin with serial handling per partition and keep polling and processing within group deadlines. [Kafka 4.4 consumer configuration](https://kafka.apache.org/44/configuration/consumer-configs/) · [Spring Kafka listener container](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html) · [Confluent Python offset management](https://docs.confluent.io/kafka-clients/python/current/overview.html)
- Assistant and Task commit state and applicable outbox rows in their own PostgreSQL transactions. Relay publication remains independently retryable. AI and Task commit deduplication and local effects together in their owned databases. Desktop durably records handoff to its local worker journal before an offset advances, resumes unfinished local work on restart and retains a durable result for independent publication. A duplicate event or known attempt must not repeat a completed or ambiguous external effect. A stable business and attempt identity protects retries beyond the event-ID deduplication window.
- On a broker outage, retain committed outbox rows and local pending results for bounded backoff. Surface backlog age and health and bound accumulation at the owning service. A durable acceptance response must distinguish queued work from execution. A lost acknowledgement or commit causes replay and reconciliation as appropriate. Missing offsets or retention gaps require explicit bootstrap or owner-led reconciliation. Do not silently reset to the latest offset or replay executable work from the beginning. Kafka transactions do not make PostgreSQL updates, desktop actions or third-party effects exactly once.

## Retry, quarantine and replay

Transient network failures or a temporarily unavailable dependency can use bounded attempts and elapsed time with backoff and jitter. Invalid JSON, unknown type or incompatible version, unauthorized routing and irreconcilable state are permanent or require operator review. A claim denial, expired approval or ambiguous external effect is a business outcome, not grounds to create a fresh attempt automatically.

For ordered streams, avoid retry topics that allow a later revision to overtake an earlier one. Start with bounded in-place retries or pause the partition while maintaining group membership. Quarantine belongs to the consumer: AI and Task use their own databases, and Desktop uses its local journal. Record topic, partition, offset, safe error code and event ID when readable. Keep raw bytes out of logs and quarantine by default. Restrict inspection and reconciliation to the owning service and authorized operators, and record recovery decisions. Bound metadata by volume and an approved triage window. Before expiry, escalate unresolved cases and retain the minimal block or reconciliation reference required by the owner. Expiry alone cannot clear a block.

Commit past an unresolved record only when an idempotent, durable quarantine handoff can recover it using the owner's state and identifies and blocks the affected aggregate where needed. If recovery is unsafe, the aggregate is unknown, or quarantine cannot be persisted, hold the partition at that offset and alert. A recorded diagnostic by itself is insufficient to advance. Canonical access checks remain active during a memory backlog.

Use **no initial dead-letter or retry topics**. If operational evidence warrants a broker-backed dead-letter stream later, assign it to the affected consumer, bound its size and retention and use metadata-only records by default. Treat it as restricted operational data. Replay must be approved, scoped and auditable. Prefer republishing a corrected authorized snapshot from the owner when the original payload is invalid or expired. Replays of the same event preserve its ID. Corrections are new events with provenance and a valid state transition. Never use an offset reset, dead-letter replay or retry to bypass Java claim checks or rerun an ambiguous effect.

Record consumer lag, oldest outbox age, retry and quarantine counts, commit failures, and stable event/correlation identifiers when available. Keep payload text, approval arguments, provider responses and credentials out of operational logs. Detailed alert thresholds, retry budgets and reconciliation policy belong to Phase 3.11.

## Sensitive execution and memory privacy

**Desktop execution.** Task owns the proposed action, current permission checks, approval, dispatch and audit. Before any side effect, Desktop validates the destination and calls Task for an atomic claim of the exact attempt. Task evaluates current permissions, approval revision, expiry and revocation, and prevents parallel live claims. Desktop verifies the scoped response, target, session, local allowlist and emergency stop state, and records the attempt before performing the effect. No broker message or successful HTTP status authorizes the action. A retry cannot mint new authority or extend an expired claim. If validation cannot be obtained, do nothing. If uncertain whether an effect occurred, retain evidence and send an uncertain outcome. Task blocks automated replacement attempts until reconciliation. The baseline uses a single designated desktop worker. Multi-device targeting must avoid a competing consumer acknowledging work intended for another device, and needs a reviewed routing strategy before expansion.

**AI memory.** Assistant owns canonical revisions, current access and consent. Use references and scope by default. If the approved policy permits projection text in Kafka, Assistant emits only bounded, explicitly authorized input for the projection, never an unrestricted transcript. A reference-only update can mark a source pending without creating new material. If text payloads are disallowed, defer content projection until an approved source-transfer design is available. AI must not query Assistant's tables or add a synchronous callback. Before disclosing a candidate or including it in provider-bound generation, Assistant rechecks source access and current revision. Fail closed for unverifiable candidates. On deletion or scope revocation, AI durably purges affected data and keeps a minimal invalidation barrier through the approved replay and restore horizon. A deletion applies to the whole conversation, regardless of its prior scopes, and the conversation ID cannot be reused. Scope revocation applies to the affected scope and requires a newer explicitly authorized revision before a new projection. Track revisions by source and scope alongside the conversation deletion barrier. Discard duplicate and stale revisions. Revisions need not be contiguous because some canonical edits produce no eligible memory input. On a known delivery gap, retain no usable stale projection and reconcile with Assistant through the existing ownership boundary. Kafka retention does not erase bytes immediately on canonical deletion. Do not put restricted text on Kafka if retention or deletion obligations cannot accommodate that lag.

Use isolated, synthetic data under the existing loopback-only plaintext POC profile. Before using real sensitive data, Phase 3.12 must define authenticated producer and consumer identities, per-topic and per-group ACLs, transport security, secret handling, execution claim integrity, revocation and authorization freshness. Keep controller access internal. No broker configuration is changed by this design.

**Future reference-only content transfer.** An Assistant-owned background job can asynchronously push a minimal projection input to an authenticated AI ingest interface through the existing Assistant-to-AI REST direction. Before each submission or retry, Assistant rechecks current source access, consent and revision. The push is scoped to the pending conversation, source revision and purpose. AI matches and deduplicates the handoff, rejects stale or invalidated input, and keeps unmatched input unavailable for retrieval. Source deletion barriers and Assistant's current access check still apply when delivery races with revocation. Validate the ingest contract and service identity before enabling this capability. AI gains neither a synchronous callback to Assistant nor access to canonical transcripts or tables.

## Resource profile and validation

Use the three topics and one active consumer per participating workflow. An integrated text slice runs Assistant and AI alongside required Java identity and persistence. A desktop slice runs Task, Identity and the single Desktop worker. Voice and unrelated consumers can stay stopped. Avoid a separate Schema Registry deployment at this scale. Keep JSON schemas and cross-language fixtures with the owning contracts. Revisit a registry only if independent release coordination or compatibility enforcement demonstrates a need.

The permanent i3-7020U and 8 GB laptop still require startup and workload tests for broker and client memory, connection count, CPU, paging, local disk and retention, consumer lag, rebalance time, and end-to-end latency. Benchmark batch sizes, fetch limits, retry budgets, concurrency and partitions before raising them. Production replication, minimum in-sync replicas, controller topology and disaster recovery require a separate design and resilience tests.

Pending integration tests include Java-to-Python and Python-to-Java schema compatibility, duplicate publication around broker acknowledgement, crash after PostgreSQL commit, journal crash before or after an OS effect, rebalance and offset commit failures, malformed input, stale revisions, deletion with old-event replay, revoked and expired claims, and restore after retention gaps. Test on isolated resources with authorized lifecycle control. This milestone changed no live topics, published no messages and ran no Kafka or PostgreSQL integration tests.
