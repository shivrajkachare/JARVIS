# JARVIS infrastructure scripts

Use Windows PowerShell 5.1, Java 21, the Kafka 4.4.0 distribution, the POC Python 3.12 environment with confluent-kafka, and PostgreSQL 18. The scripts use the committed POC properties and existing KRaft storage. They require sufficient access to verify process command lines, process creation times and service ancestry. Use an owner-approved, trusted checkout and service configuration. Run from the checkout's root. The scripts also resolve paths relative to the checkout when invoked from another directory.

## Read-only status and dry runs

CMD:

```cmd
cd /d D:\JARVIS
powershell.exe -NoProfile -File scripts\status-infrastructure.ps1
echo %ERRORLEVEL%
powershell.exe -NoProfile -File scripts\start-infrastructure.ps1
powershell.exe -NoProfile -File scripts\stop-infrastructure.ps1
```

PowerShell:

```powershell
Set-Location D:\JARVIS
.\scripts\status-infrastructure.ps1
$LASTEXITCODE
.\scripts\start-infrastructure.ps1
.\scripts\stop-infrastructure.ps1
```

If the machine's existing policy blocks script files and its owner permits a session-scoped policy, launch each file using `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File` followed by its path. Preserve Group Policy and other security controls. Startup and shutdown default to dry runs. `-Apply` is required for a lifecycle action and requires separate explicit approval for the selected instances. PostgreSQL additionally requires the account's existing permissions to control the named service. The scripts never elevate themselves.

Status exit 0 means both components are verified running and protocol-ready. Exit 1 means one or more components are stopped, unhealthy, transitioning, conflicting, or unknown. For start and stop, exit 0 means the plan or requested operation completed, including an idempotent no-op. Exit 2 means an operation or safety check failed. PowerShell can report a separate launch or argument error before script exit codes apply.

A listening port, PID and responding protocol are reported independently of process identity. Kafka process identification checks the exact configuration and command line. PostgreSQL checks its registered launcher and listener ancestry, including the Windows command shell used by pg_ctl. Permission or inventory gaps can result in `Unknown` even when both protocols are ready. Startup refuses unknown ownership and conflicts. PostgreSQL readiness indicates an accepting server and does not test authentication.

The PostgreSQL service PID normally belongs to `pg_ctl.exe runservice`, while the listener belongs to its `postgres.exe` descendant. The verifier requires the full executable paths and creation times in addition to ancestry. It can use CIM to supply fields missing from `Get-Process` and treats conflicting snapshots as unknown. A verified external service remains external unless the recorded launch identity also matches.

On the temporary laptop, the maintainer's non-elevated session observed service PID 5620 and listener PID 6932. CIM reported the creation dates and confirmed that PID 6932 was a direct child of 5620. Both `Get-Process.Path` and `Win32_Process.ExecutablePath` were unavailable for both processes. The registered service path, names, and ancestry do not establish the live executable paths. The script therefore reports PostgreSQL `Unknown | protocol Ready | identity Unknown | ownership False`. Status exits 1 in this case. The working set can still be visible.

## Configuration

Use `-ConfigPath` with a JSON object to override defaults and `-TimeoutSeconds` to set the per-stage wait (1 to 300 seconds, default 45). Each wait uses bounded subprocess and CIM operations, so a final observation may overlap the wait deadline. Status uses bounded probe timeouts independently of the per-stage wait. Paths in the JSON can be absolute local paths or repository-relative.

| Key | Default |
| --- | --- |
| `KafkaHome` | `tools\kafka\kafka_2.13-4.4.0` on the repository drive |
| `KafkaConfig` | `infrastructure\kafka-poc\config\server.properties` |
| `KafkaStorage` | `tools\kafka\data` on the repository drive |
| `KafkaPython` | POC `python-client\.venv\Scripts\python.exe` |
| `KafkaBrokerPort`, `KafkaControllerPort` | `9092`, `9093` |
| `KafkaMinMiB`, `KafkaMaxMiB` | `256`, `512`, applied only to the broker JVM |
| `Java` | JDK at `JAVA_HOME`, then `java.exe` on PATH |
| `PostgresBin`, `PostgresService`, `PostgresPort` | `%ProgramFiles%\PostgreSQL\18\bin`, `postgresql-x64-18`, `5432` |

Kafka startup supports one data directory and an optional separate metadata directory. Use plain `key=value` properties and forward-slash absolute storage paths. The configuration must independently declare the same storage, ports and IPv4 loopback listeners as the profile. The script validates KRaft metadata without printing it. It applies the Java heap only to its broker JVM. PostgreSQL uses the existing service and configuration. Keep the settings profile the same for both launch and shutdown.

## Ownership and recovery

An applied lifecycle action uses a named mutex to serialize JARVIS invocations and records process identity in `tmp\infrastructure\ownership.json`. The ignored directory also holds broker logs, per-launch shutdown requests and recovery copies of the ownership record. Keep it accessible only to the trusted checkout operators. The mutex does not coordinate changes made by external tools. Reserve an exclusive maintenance window for live operations.

Shutdown targets only instances recorded by this checkout. Kafka must match the recorded JVM identity, command line and configuration. A private shutdown request invokes the Kafka JVM's shutdown hook. The script requires an owned listener before making the first request, since an early JVM startup failure may occur before Kafka installs the hook. PostgreSQL uses the Service Control Manager's normal stop operation after checking the exact recorded service process. Both operations verify exit and closed ports. Shared instances stay under their owner's lifecycle mechanism and require separate authorization to stop.

On partial startup or shutdown failure, run status. Known ownership records are retained for an explicitly authorized graceful stop. If a launch was interrupted before ownership could be proved, the pending record blocks further lifecycle changes. Have the host owner reconcile live identities and retain a copy of the record before any manual recovery. Keep broker logs private. Leave storage and configuration in place. There is no automatic rollback that takes another service down or force-terminates a broker.

## Validation and proposed live test

Safe simulation tests:

```powershell
powershell.exe -NoProfile -File scripts/tests/test-infrastructure.ps1
```

The simulations use the installed POC files for preflight checks and substitute process inventory, ownership writes and lifecycle controls. Exit 0 means all assertions passed.

A live lifecycle test requires a separate approved window and a **dedicated stopped PostgreSQL service and previously initialized disposable Kafka data copy**. Have the owner prepare and verify these resources and their separate loopback ports and paths, then put those overrides in `tmp\infrastructure-test.json`. Preserve the backup copy. Ensure the default POC broker is absent in the test environment, since startup conservatively refuses other Kafka JVMs even on different ports. Prefer an independent permitted host over interrupting the existing POC. Run the commands in Windows PowerShell from the repository root, under the approved execution policy.

A non-elevated test is conditional on an already provisioned service and an account that already has permission to query, start, and stop that service. The same account must be able to read the full executable paths, creation times, and ancestry for the service and listener, and inspect local Java process command lines. Service-control permission alone does not establish identity access. The current temporary host has the existing Kafka broker and no identified dedicated PostgreSQL test service. Its current operator context also lacks the required PostgreSQL paths. Changing only the ports does not make this host eligible.

Use a dedicated checkout or host with no existing JARVIS ownership record. Keep Kafka data and PostgreSQL data separate from their source instances. The test account needs read/write access to the copied Kafka storage and checkout's `tmp\infrastructure` directory, and the PostgreSQL service account needs access to its own data directory. Use Java 21, Kafka 4.4.0, the POC Python 3.12 environment, PostgreSQL 18 and `pg_isready`. Measure free disk before copying, allowing for the data copy, retained backup, and runtime growth. Run services sequentially with unrelated workloads closed where practical, and use the default Kafka 256/512 MiB heap. Record idle and peak available RAM, CPU, and disk space. Use 2 GiB available at idle and 1 GiB during the run as planning thresholds, and pause if paging, low disk or timeouts threaten the test.

```powershell
.\scripts\status-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
.\scripts\start-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
# Only after the owner authorizes starting both recorded test instances:
.\scripts\start-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json -Apply
.\scripts\status-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
.\scripts\start-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
# Only after the owner also authorizes repeating startup for these instances:
.\scripts\start-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json -Apply
.\scripts\status-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
.\scripts\stop-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
# Only after the owner authorizes stopping both recorded test instances:
.\scripts\stop-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json -Apply
.\scripts\status-infrastructure.ps1 -ConfigPath tmp\infrastructure-test.json
```

Expect initial status exit 1 with both instances stopped and first startup exit 0 with both instances verified, protocol-ready and owned. Require the repeated applied startup to return 0 with unchanged ownership records, process IDs and creation times. Confirm exactly one broker JVM and one PostgreSQL service-wrapper/postmaster pair for the test installation and no additional listeners. Require graceful shutdown exit 0 and final status exit 1 with both test instances stopped, targeted processes gone and no test listeners. Repeat the authorized start and shutdown if testing restart persistence, and verify a pre-existing disposable test record or topic through approved read-only inspection. Confirm configuration and original-source metadata hashes throughout. The copy will receive normal database and Kafka writes during startup. If a step fails, stop the test, retain the logs and records, and use the recorded graceful shutdown path only with authorization. If ownership is ambiguous, have the host owner resolve it. Preserve the backup and use a separate verified copy for any retry. Do not format storage or force-stop a process as rollback.
