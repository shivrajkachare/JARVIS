# task-automation

Owns future schedules, approvals, execution claims and task audit. Phase 3.13 provides the executable service and the local health contract.

From `D:\JARVIS` in PowerShell, use the backend wrapper and Java 21.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx256m'
.\backend\mvnw.cmd -B -ntp -f backend/task-automation/pom.xml package
java -Xms64m -Xmx256m -jar backend/task-automation/target/task-automation-0.0.1-SNAPSHOT.jar
```

The default listener is `127.0.0.1:8103`. Override `SERVER_PORT` in the local process if needed. Stop a manually launched instance with Ctrl+C. The build runs tests on an OS-assigned loopback port. Use the same Maven command with `test` for a test-only run.

`GET /health/live` and `GET /api/v1/health` report liveness. `GET /health/ready` returns 503 while the protected workload is unavailable. The local foundation denies other routes and has no default users. An authenticated environment or a different bind address is rejected during startup.

Spring Kafka is declared for this service’s event responsibilities. The foundation excludes Kafka auto-configuration, so it starts without broker access. This phase has no PostgreSQL client or migration execution. See the [backend guide](../README.md) for configuration and runtime acceptance gates.

## Task REST v1 and scheduling foundation

The default runtime denies protected routes. Offline controller fixtures supply a verified principal with a subject, one operation scope, a resource UUID and a deadline. A later accepted connector and security chain must establish that principal, including trust, freshness and replay checks.

| Method and path | Scope | Request and result |
| --- | --- | --- |
| POST /api/v1/tasks | task.create | JSON with operation, target UUID, parametersDigest and UTC expiresAt. Returns 201 with the task receipt and Location. |
| GET /api/v1/tasks | task.list | Optional after UUID and limit from 1 to 100, default 25. Returns an owner-scoped array in task UUID order. Use the last returned ID as after for the next page. |
| GET /api/v1/tasks/{id} | task.read | Returns the task, effective state and a quoted revision ETag. |
| POST /api/v1/tasks/{id}/decision | task.decide | JSON with decision APPROVE and an approvalExpiresAt, or REJECT with an omitted/null expiry. Returns the command receipt. |
| POST /api/v1/tasks/{id}/revocation | task.revoke | Returns the revocation receipt. |
| DELETE /api/v1/tasks/{id} | task.cancel | Transitions the task to CANCELLED and returns the command receipt. |

Collection requests use X-Delegation-Resource to identify the resource bound by the verified principal. Mutations require Idempotency-Key. Decision, revocation and cancellation also require If-Match with the quoted action revision. Errors use Problem Details with request and correlation IDs. Ownership comes from the verified principal. Historical receipts remain informational.

The internal scheduler stores one specification per owner, task and action revision. It supports one-time and daily local-time schedules with named zones. An overlap uses the earlier offset and a gap shifts the occurrence forward by the gap. Durable timestamps are UTC, and missed daily occurrences do not accumulate. Pre-dispatch claims use a 30-second lease and a stable occurrence time. The service rechecks current authority and approval while locking the task before marking dispatch started. Known non-delivery can be retried up to three total attempts. Expired dispatching claims and uncertain outcomes are held for reconciliation. V2 is migration source and has not run.
