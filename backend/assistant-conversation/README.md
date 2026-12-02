# assistant-conversation

Owns future conversations, canonical messages and coordination with AI Intelligence. Phase 3.13 provides the executable service and the local health contract.

From `D:\JARVIS` in PowerShell, use the backend wrapper and Java 21.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx256m'
.\backend\mvnw.cmd -B -ntp -f backend/assistant-conversation/pom.xml package
java -Xms64m -Xmx256m -jar backend/assistant-conversation/target/assistant-conversation-0.0.1-SNAPSHOT.jar
```

The default listener is `127.0.0.1:8102`. Override `SERVER_PORT` in the local process if needed. Stop a manually launched instance with Ctrl+C. The build runs tests on an OS-assigned loopback port. Use the same Maven command with `test` for a test-only run.

`GET /health/live` and `GET /api/v1/health` report liveness. `GET /health/ready` returns 503 while the protected workload is unavailable. The local foundation denies other routes and has no default users. An authenticated environment or a different bind address is rejected during startup.

Spring Kafka is declared for this service’s event responsibilities. The foundation excludes Kafka auto-configuration, so it starts without broker access. This phase has no PostgreSQL client or migration execution. See the [backend guide](../README.md) for configuration and runtime acceptance gates.
