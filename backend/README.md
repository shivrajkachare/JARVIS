# Java application foundation

| Deployment | Default listener | Ownership |
| --- | --- | --- |
| [Identity and Security](identity-security/README.md) | `127.0.0.1:8101` | Identity, authentication, platform permissions and security audit |
| [Assistant and Conversation](assistant-conversation/README.md) | `127.0.0.1:8102` | Conversations, canonical messages and AI orchestration |
| [Task and Automation](task-automation/README.md) | `127.0.0.1:8103` | Scheduling, approvals, execution claims and task audit |

The backend POM is both the Maven parent and reactor aggregator. It inherits Spring Boot’s dependency and plugin management, sets Java 21 and limits the test heap. Each child resolves the parent from the checkout and produces its own executable JAR. No child depends on another child’s application code. Build one child by passing its POM or build the reactor by passing the backend POM. Child builds do not require an installed parent artifact.

## Build

Run from `D:\JARVIS` in PowerShell with Java 21. The backend Maven Wrapper pins Maven 3.10.2 and uses Maven Central by default.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx256m'
.\backend\mvnw.cmd -v
.\backend\mvnw.cmd -B -ntp -f backend/identity-security/pom.xml package
.\backend\mvnw.cmd -B -ntp -f backend/assistant-conversation/pom.xml package
.\backend\mvnw.cmd -B -ntp -f backend/task-automation/pom.xml package
.\backend\mvnw.cmd -B -ntp -f backend/pom.xml package
```

Run commands sequentially. Maven downloads missing build dependencies on first use. Outputs go to each child’s ignored `target/` directory. See the service guides to launch a single JAR.

## Configuration and security

- `SERVER_ADDRESS` must resolve in Spring configuration to the literal `127.0.0.1`. `SERVER_PORT` overrides the service default. Component tests use `server.port=0`.
- `JARVIS_ENVIRONMENT` defaults to `local-foundation`. Other values fail startup. The local health listener is for synthetic development use. Authenticated profiles require verified trust and service credentials.
- `GET /health/live` and `GET /api/v1/health` return minimal liveness. `GET /health/ready` returns 503 because dependency readiness has not been established and protected operations are unavailable. There are no dependency probes or administrative endpoints.
- Spring Security denies other routes and methods. The foundations have no generated users, login flow, token issuer or protected business operations. Framework lifecycle logs use SLF4J and Spring Boot’s logging provider. Minimal health and denied route responses use locally generated request IDs. Full structured logging and durable audit conformance require the integrated workflows.
- Assistant and Task declare Spring Kafka 4.2.0 and its managed Kafka client 4.4.0. `KAFKA_BOOTSTRAP_SERVERS` is reserved for the future authenticated profile. Kafka auto-configuration is excluded. There are no producer, listener or admin beans.
- PostgreSQL and Flyway are deferred until authenticated, service-owned data access is available. Preserve separate Identity, Assistant, Task and AI logical databases, owner-scoped migrations and verified TLS.

See the [Phase 3.13 validation summary](../docs/java-foundation.md), [security and configuration](../docs/security-and-configuration.md), [data ownership](../docs/data-ownership.md) and [Kafka contracts](../docs/kafka-event-contracts.md).
