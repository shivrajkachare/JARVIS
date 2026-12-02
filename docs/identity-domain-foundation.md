# Phase 4.1 Identity domain foundation

Phase 4.1 is finalized within the Identity domain and startup configuration scope. The isolated validation ran on the temporary laptop. Final review reused that evidence. The service remains in the health-only foundation mode.

## Implemented source

| Class | Responsibility |
| --- | --- |
| `IdentityAccount` | Immutable user identity and account status with a stable RFC variant UUIDv4 and explicit role assignments |
| `AccountProvisioning` | Pure domain policy for preparing a role-free pending account after separately verified operator authorization |
| `AccessPolicy` | Explicit permission catalog, role definitions, default-deny evaluation and bounded role assignment |
| `IdentityRuntimeSettings` | Typed startup validation of the supported foundation mode and IPv4 loopback binding |

Pending accounts may activate or be disabled. Active accounts can be disabled. Disablement removes assigned roles. The current model has no reactivation transition, pending a reviewed recovery policy. Provisioning and lifecycle methods operate on snapshots inside the Java service. Before persistence or exposure, the application layer must establish actor authority, enforce uniqueness and concurrent transitions, and write required audit evidence atomically. The provisioning enum expresses the trusted caller's authorization decision. It must never be taken from request input or used to prove operator identity.

Roles and permissions are explicitly defined by the trusted caller. The policy rejects role definitions containing unknown permissions. Missing, unknown, inactive or inconsistent account state denies the request. An active actor with the explicit assignment permission can assign only a known role to another active account. The actor must already hold every permission in that role. Duplicate grants, self-grants and grants that delegate role-assignment authority fail. No account receives permissions by default. The production permission catalog, initial privileged policy seeding, recovery and future revocation remain open design or implementation work. No role catalog is configured in the service.

The delegation bound applies to the policy and account snapshots supplied to the evaluator. A stored role assignment could convey additional authority if a later catalog revision expanded that role. Production catalog changes must have separate authorization and audit, with existing assignments reviewed before privilege expansion. Runtime mutations must verify the actor independently and evaluate fresh actor, target and catalog state inside the transaction that writes the change and its required audit record. An old active snapshot cannot prove current authority. The reviewed domain exposes no role-editing operation or runtime mutation route.

The health and security chains retain the existing GET health routes and deny-by-default behavior. Startup still accepts only `local-foundation` on literal `127.0.0.1`. Spring retains its existing port configuration. Unsupported or absent explicit settings fail validation. No credential, session, database, Kafka client, task approval or business endpoint was added. Future authenticated mode requires implemented persistence and verified trust, never implicit fallback.

## Resource gate and validation

The prior independent Identity build started with 670 MiB available and used 256 MiB maximum heaps for Maven and the test JVM. The isolated preflight required both samples to show at least 640 MiB available, no more than 50 pages input per second, and commit usage below 85%. The retry used the same thresholds and targeted a single module with 192 MiB maximum heaps.

| Sample on 2 December 2026, local time | Available RAM | Pages input/s | Commit usage |
| --- | ---: | ---: | ---: |
| 11:31:48 | 639 MiB of 7,522 MiB visible | 405 | 73% |
| 11:34:04 | 334 MiB | 0 | 70% |
| 11:34:09 | 334 MiB | 0 | 70% |

D: had 82.61 GiB free at the initial sample. Read-only queries used `Win32_OperatingSystem` and `Win32_PerfFormattedData_PerfOS_Memory`. The gate returned exit 9 and did not invoke Maven.

After the restart, the maintainer reported 2,014.96 MiB available before Codex startup. The restricted shell denied the first CIM query (exit 1). The approved read-only retry measured the following on the temporary laptop and passed (exit 0).

| Sample on 2 December 2026, local time | Available RAM | Pages input/s | Commit usage |
| --- | ---: | ---: | ---: |
| 11:52:39 | 1,339.66 MiB | 0 | 62% |
| 11:52:44 | 1,340.78 MiB | 0 | 61% |

The following ran from `D:\JARVIS` in PowerShell using the approved cache path. The preflight confirmed that the pinned Maven distribution was already cached.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
.\backend\mvnw.cmd -o -B -ntp -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' test
```

Maven 3.10.2 compiled seven production sources and three test sources for Java 21. Surefire passed all 17 tests in the 8 domain, 2 settings and 7 foundation cases, with zero failures, errors or skips. Maven exited 0. The review of provisioning authority, account transitions, role delegation and the startup and HTTP deny controls required no source corrections.

`py -3.12 -B scripts/tests/test_foundation_contracts.py` ran from the repository root using the approved launcher path and exited 0 with six passing checks. The restricted shell's initial launcher attempt could not start Python.

Before and after the build, `Get-Process java,javaw` and `netstat -ano -p tcp` showed zero Java processes outside the test run. The test JVM (PID 8124) exited and its listener on port 51303 was gone. Kafka ports 9092 and 9093 had no listeners. The existing PostgreSQL listener on port 5432 had the same PID before and after, and PostgreSQL received no commands. All ten Phase 4.1 files remained unstaged. This retry updated only `AGENTS.md` and this document among repository source files. Maven wrote ignored output under `backend/identity-security/target/`.

## Final review and later acceptance

The Java tests cover identity validation, lifecycle transitions, known and unknown policy definitions, immutable assignments, least privilege, escalation prevention and safe configuration. The loopback regression confirmed health and deny behavior with the new startup contract. Client registration, session and audit invariants, protected secret references and operational provisioning remain in the broader roadmap. REST-04/05 and SAFE-01/02/04 remain deferred as applicable to current authority, policy and audit. PG-01/02/04 require owned PostgreSQL implementation and isolated authorization. PROC-03 and Phase 3.5 lifecycle acceptance remain open.
