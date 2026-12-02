# assistant-conversation

Owns conversations, canonical messages and coordination with AI Intelligence. Phase 3.13 provides the executable service and the local health contract. Phases 5.1 and 5.2 add unbound domain and persistence components.

From `D:\JARVIS` in PowerShell, use the backend wrapper and Java 21.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx256m'
.\backend\mvnw.cmd -B -ntp -f backend/assistant-conversation/pom.xml package
java -Xms64m -Xmx256m -jar backend/assistant-conversation/target/assistant-conversation-0.0.1-SNAPSHOT.jar
```

The default listener is `127.0.0.1:8102`. Override `SERVER_PORT` in the local process if needed. Stop a manually launched instance with Ctrl+C. The build runs tests on an OS-assigned loopback port. Use the same Maven command with `test` for a test-only run.

`GET /health/live` and `GET /api/v1/health` report liveness. `GET /health/ready` returns 503 while the protected workload is unavailable. The local foundation denies other routes and has no default users. An authenticated environment or a different bind address is rejected during startup.

Spring Kafka is declared for this service’s event responsibilities. The foundation excludes Kafka auto-configuration. The JDBC store is constructed explicitly, outside the default context. See the [backend guide](../README.md) for configuration and runtime acceptance gates.

## Phase 5.1 and 5.2

The domain creates opaque UUIDs and owner-scoped conversations. Active conversations accept messages, archived conversations retain readable history, and deletion is terminal. Posting as the assistant requires a separate trusted workflow permission. Text must be non-blank, valid UTF-8 and at most 16 KiB. History reads in ascending message position with a page cap of 100 and a snapshot ceiling bound to the owner and conversation.

The JDBC store uses only the `assistant` schema in `jarvis_assistant_conversation`. A caller must supply fresh authorization through the domain interface. Store ownership is checked again under the row lock. Lifecycle changes, message writes, and idempotency records use the same transaction. Replay keys are scoped by subject, caller, action and target, and validated against a semantic fingerprint. Exact retries reuse the original reference. Changed inputs conflict. Retries following an uncertain commit must reuse the same key and pass current authorization. Retention and cleanup policy require acceptance before activation.

Deletion removes canonical message text and append fingerprints, leaves a minimal conversation tombstone and stages one content-free `conversation.memory-source-invalidated` v1 event in the same transaction. The outbox uses the conversation ID as its future Kafka key and retains the event ID across relay retries. Memory updates remain gated on explicit projection consent and an approved content transfer policy.

Live acceptance requires isolated Flyway application and least-privilege grants, real PostgreSQL concurrency, rollback and restore checks, durable outbox relay and consumer invalidation, protected BFF/service trust and workflow tests. Default routes remain health-only. [Acceptance roadmap](../../docs/implementation-acceptance-roadmap.md#phase-5-assistant-and-conversation) · [Kafka contract](../../docs/kafka-event-contracts.md)

### Offline validation

On the temporary laptop on 2 December 2026, the preflight sample showed 1,644 MiB available, 70% commit and zero pages input/s. The sequential Java 21 run used the [cached Maven invocation](../../docs/identity-session-foundation.md#offline-validation) with `backend/assistant-conversation/pom.xml` as the project. Maven exited 0 with 15 passing tests and zero failures, errors or skips. Eight tests exercised the domain and JDBC boundary with synthetic stores. Seven exercised the normal health-only entry point, including denied conversation routes and absence of database and Kafka beans. The test JVM exited and its loopback listener closed.

From PowerShell at the repository root, `.\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe -B scripts/tests/test_foundation_contracts.py` exited 0 with six checks passed. A separate standard-library JSON sanity check confirmed the deletion schema's event type and content-free payload fields.

## Phase 5.3 and 5.4

- **Assistant REST.** Create, get, list and delete conversations, submit a user message, read a single message and page through history. Create and submit return `201` with a resource location. Delete uses a strong `If-Match` and returns `204`. These mutations require an `Idempotency-Key` and replay the stored resource or successful deletion under current authority. Validated keys remain supported by the offline store until deletion removes message replays. Set the production retention and retry window before activation. Message submission stores a user turn. Generation is invoked separately in the offline fixture.
- **Pagination and errors.** Pages default to 25 and are capped at 100. Conversation listing is a live keyset ordered by UUID with tombstones excluded. New rows can fall before an existing cursor. History is ordered by message position through the first page's high-water mark. Encrypted cursors bind the user, caller and route scope. Responses use `no-store`, a generated request UUID and a validated or generated correlation UUID. Problems contain stable codes and an opaque instance. [Assistant REST OpenAPI](src/main/resources/contracts/assistant-rest-v1.openapi.json)
- **Generation.** Assistant reads the latest persisted user turn under ownership checks, requests current consent and a new certificate-bound `generation.create` grant for the conversation, then rechecks the canonical revision before sending. The wire body carries only that approved turn, the version, and conversation, message and correlation IDs. The transport uses a pinned HTTPS origin, explicit trust, finite connection and response deadlines, and a 100,000-byte response cap. The client makes at most one jittered retry after a connection failure before delivery. An ambiguous outcome requires reconciliation using the original message ID. Response identifiers must match the request. Assistant rechecks completion authority and the live conversation before atomically committing one reply per user message. Concurrent calls can reach AI before Assistant commits, so AI must deduplicate execution by verified subject, conversation and message after authenticating and consuming the scoped grant. [AI generation OpenAPI](src/main/resources/contracts/ai-generation-v1.openapi.json)

For the first authenticated end-to-end text conversation, wire the BFF and Identity verification path, the Assistant route and generation controls, and the protected Python receiver with mTLS peer binding, grant replay and audit, and operation reconciliation. Provision private trust and cursor keys, and accept the Assistant-owned PostgreSQL migrations and grants, replay, restore and concurrency. Implement the authorized generation path with Groq in Phase 6 and verify data handling before real input is used. Deliver and consume the existing Kafka outbox contract with authenticated Kafka and deletion/replay tests. Complete the approved lifecycle, authenticated fault and disclosure-race cases and permanent-laptop acceptance. [Service delegation](../../docs/service-delegation-foundation.md) · [Acceptance roadmap](../../docs/implementation-acceptance-roadmap.md#phase-5-assistant-and-conversation)

Offline validation on the temporary laptop used the same cached Maven invocation as above. The final Java run exited 0 with 24 passing tests, including three MockMvc tests, six AI workflow and transport-fixture tests, and the 15 Assistant regression tests. The test JVM and loopback listener exited. Python 3.12 delegation and foundation suites exited 0 with four and six passing checks. Both OpenAPI documents parsed, all local references resolved, and the operation counts were seven and one. Wire interoperability and PostgreSQL behavior require live evidence.
