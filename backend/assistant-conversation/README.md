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

The domain creates opaque UUIDs and owner-scoped conversations. Active conversations accept messages, archived conversations retain readable history, and deletion is terminal. Posting as the assistant requires a separate trusted workflow permission. Text must be non-blank, valid UTF-8 and at most 16 KiB. History reads in ascending message position with a page cap of 100 and a snapshot ceiling bound to the owner and conversation. A future REST adapter must encode the internal cursor as an opaque scoped value and enforce `If-Match` for lifecycle changes.

The JDBC store uses only the `assistant` schema in `jarvis_assistant_conversation`. A caller must supply fresh authorization through the domain interface. Store ownership is checked again under the row lock. Lifecycle changes, message writes, and idempotency records use the same transaction. Replay keys are scoped by subject, caller, action and target, and validated against a semantic fingerprint. Exact retries reuse the original reference. Changed inputs conflict. Retries following an uncertain commit must reuse the same key and pass current authorization. Retention and cleanup policy require acceptance before activation.

Deletion removes canonical message text and append fingerprints, leaves a minimal conversation tombstone and stages one content-free `conversation.memory-source-invalidated` v1 event in the same transaction. The outbox uses the conversation ID as its future Kafka key and retains the event ID across relay retries. Memory updates remain gated on explicit projection consent and an approved content transfer policy.

Live acceptance requires isolated Flyway application and least-privilege grants, real PostgreSQL concurrency, rollback and restore checks, durable outbox relay and consumer invalidation, protected BFF/service trust and workflow tests. Default routes remain health-only. [Acceptance roadmap](../../docs/implementation-acceptance-roadmap.md#phase-5-assistant-and-conversation) · [Kafka contract](../../docs/kafka-event-contracts.md)

### Offline validation

On the temporary laptop on 2 December 2026, the preflight sample showed 1,644 MiB available, 70% commit and zero pages input/s. The sequential Java 21 run used the [cached Maven invocation](../../docs/identity-session-foundation.md#offline-validation) with `backend/assistant-conversation/pom.xml` as the project. Maven exited 0 with 15 passing tests and zero failures, errors or skips. Eight tests exercised the domain and JDBC boundary with synthetic stores. Seven exercised the normal health-only entry point, including denied conversation routes and absence of database and Kafka beans. The test JVM exited and its loopback listener closed.

From PowerShell at the repository root, `.\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe -B scripts/tests/test_foundation_contracts.py` exited 0 with six checks passed. A separate standard-library JSON sanity check confirmed the deletion schema's event type and content-free payload fields.
