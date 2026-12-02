# identity-security

Owns user identity, authentication, platform permissions and security audit. The executable service currently provides the local health contract. The domain and JDBC persistence foundation is implemented for offline validation.

From `D:\JARVIS` in PowerShell, use the backend wrapper and Java 21.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx256m'
.\backend\mvnw.cmd -B -ntp -f backend/identity-security/pom.xml package
java -Xms64m -Xmx256m -jar backend/identity-security/target/identity-security-0.0.1-SNAPSHOT.jar
```

The default listener is `127.0.0.1:8101`. Override `SERVER_PORT` in the local process if needed. Stop a manually launched instance with Ctrl+C. The build runs tests on an OS-assigned loopback port. Use the same Maven command with `test` for a test-only run.

`GET /health/live` and `GET /api/v1/health` report liveness. `GET /health/ready` returns 503 while the protected workload is unavailable. The local foundation denies other routes and has no default users. An authenticated environment or a different bind address is rejected during startup.

Identity has no initial application-topic access or Kafka client dependency. PostgreSQL JDBC is available to the internal persistence adapter. The health-only application wires no DataSource and runs no migrations. The Flyway deployment profile is opt-in and has no bound Maven goal. See [Identity persistence](../../docs/identity-persistence.md) for the schema, offline tests and pending live checks, and the [backend guide](../README.md) for runtime acceptance gates.
