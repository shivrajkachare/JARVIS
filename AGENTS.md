# JARVIS agent instructions

**Identity PostgreSQL V1 owner acceptance.** Use the [owner-run acceptance runner](docs/identity-postgres-acceptance.md#resume-v1-as-the-private-checkout-owner) from the approved private checkout. The owner confirmed base revision eb948a37ae9257008ea63c36619a5430e5f27218, a passing empty-root guard, 1,584/1,572 MiB available, zero pages input/s and 71% commit. Transfer and independently verify the reviewed runner revision before executing. Offline runner validation is separate from live PostgreSQL V1 acceptance. Keep the pending Task/Desktop changes outside the runner delivery.

## 1. Project overview

JARVIS is a personal AI operating system for AI conversations, voice interaction, personal memory and retrieval, task and workflow automation, controlled desktop operations, and secure access to external services through web and future Android clients. Build for security, maintainability, and resource-constrained hardware.

| Path | Purpose |
| --- | --- |
| `backend/` | Java Spring Boot application services |
| `python-services/` | Python AI and specialized application services |
| `frontend/` | Next.js web application |
| `mobile/` | Future React Native and Expo Android application |
| `infrastructure/` | Infrastructure and deployment configuration, including the existing Kafka POC |
| `docs/` | Architecture and technical documentation |
| `scripts/` | Project utilities |

Read the [project README](README.md), [architecture overview v0.3](docs/architecture-overview.md), and [Kafka POC README](infrastructure/kafka-poc/README.md) before changing related code. The architecture is finalized. The Kafka proof of concept is complete on the temporary laptop. Core application implementation has not started. The Phase 3.1 checkout was clean on `main` at `fea01ad86eb65b09aac34ffd030fe99c1644cb60` and matched the locally cached `origin/main`. Live GitHub state was outside the inventory.

**Historical Kafka POC evidence.** Kafka 4.4.0 KRaft supported bidirectional Java and Python producer/consumer communication. Three Java tests and one Python test passed. The benchmark sent and received all 100 messages. Broker restart, recovery, and message persistence were validated. Initial CPU and RAM benchmarking and a preliminary infrastructure security review were completed on the temporary laptop. The measured Kafka working-set peak was about 451 MB. The single-broker setup has no replica redundancy. See the POC README for workload details and limitations.

**Phase 3.1 read-only inventory, 1 December 2026.**

| Area | Verified result on the temporary laptop |
| --- | --- |
| Java | Eclipse Temurin and `javac` 21.0.13.1 x64. `JAVA_HOME` was `C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot`, and `java.exe` resolved to its `bin` directory. |
| Python | Python 3.12.10 x64 and pip 25.0.1 via `py -3.12` and the existing POC virtual environment. The virtual environment had `confluent-kafka` 2.16.2 and passed `pip check`. Bare `python` selected 3.15.2 with pip 26.2.2. |
| Node.js and Git | Node.js 26.14.0, npm 11.21.3, and Git 2.56.1.windows.1. |
| Java build | Cached Maven 3.10.2 ran with Java 21. The POC wrapper config was version 3.3.4, `only-script`, pinned to Maven 3.10.2. Global Maven was absent from PATH. POC Spring Boot and Spring Kafka were 4.2.0, with Java Kafka client 4.4.0. |
| PostgreSQL | PostgreSQL 18.7 service was running. It listened on `0.0.0.0:5432`, and `pg_isready` verified local connection readiness. Application-role authentication and remote reachability remain unverified. Standard installation paths lacked `vector.control` and `vector.dll`. |
| Kafka | The running 4.4.0 broker used the POC configuration and listened on `127.0.0.1:9092` for clients and `127.0.0.1:9093` for the KRaft controller. A read-only Python AdminClient probe exited 0. The existing `jarvis.poc.test` topic had one partition, with broker 1 as leader and sole in-sync replica. |
| Optional tools | Docker, GitHub CLI, and Ollama were absent from PATH and the standard paths checked. Codex CLI 0.172.0 ran through `codex.cmd`. PowerShell blocked the `codex.ps1` launcher. |

The Phase 3.1 Kafka probe checked live metadata. The test suite, restart and persistence tests, and benchmark results above come from the earlier POC.

## 2. Mandatory architecture

- Use a hybrid Java 21 and Python 3.12 microservices architecture with independently deployable services. Use Spring Boot for Java services. Do not implement a modular monolith.
- Include Apache Kafka from the first application implementation. Use KRaft without ZooKeeper.
- Use REST for synchronous communication and Kafka for asynchronous communication. Document and version REST and event contracts.
- Use PostgreSQL as the primary database with explicit service data ownership. Plan pgvector integration subject to compatibility and feasibility testing.
- Use Next.js, React, and TypeScript for the web application. Use React Native and Expo for the future Android application.
- Use Groq as the primary cloud AI provider. Ollama is optional and requires hardware feasibility validation.

## 3. Service ownership

| Runtime | Service | Ownership |
| --- | --- | --- |
| Java | Identity and Security Service | Identity, authentication, authorization, roles, and permissions |
| Java | Assistant and Conversation Service | Core assistant REST APIs, conversation and message management and persistence, and coordination with AI Intelligence |
| Java | Task and Automation Service | Task management, scheduling, business workflows, sensitive-action approvals, and execution audit records |
| Python | AI Intelligence Service | LLM integration, reasoning, agents, RAG, embeddings, semantic retrieval, memory processing, OCR, and vision |
| Python | Voice Processing Service | Audio processing, Whisper speech recognition, and Piper speech synthesis |
| Python | Desktop Automation Service | Controlled desktop and application automation after Java validates permissions and required approvals |

Java remains the authority for authentication, authorization, core application APIs, business rules, sensitive-action permissions and approvals, and audit logging. Python must not independently authorize sensitive actions. Kafka delivery and AI output confer no authority. Retain the approval checks and audit trail for restricted operations.

Do not introduce a separate Memory Service initially. The Assistant and Conversation Service owns conversation persistence, and the AI Intelligence Service owns AI memory processing and semantic retrieval.

## 4. Hardware constraints

| Machine | Specifications and validation status |
| --- | --- |
| Temporary development laptop | Verified HP Pavilion Gaming Laptop 15-ec2xxx, Windows 11 Home Single Language x64 build 22631, AMD Ryzen 5 5600H with 6 cores and 12 threads, GTX 1650 and integrated Radeon detected. The project records 4 GB of GTX 1650 VRAM and a 512 GB SSD. The inventory measured 7.35 GiB of Windows-visible RAM from a nominal 8 GB, 614 MiB available at the sample, 61.9 GiB free on C:, and 81.9 GiB free on D:. The Kafka POC and Phase 3.1 inventory were completed on this machine. |
| Permanent target laptop | Stated HP 15q-ds0017TU, Windows 10, Intel Core i3-7020U (7th generation, 2 cores and 4 threads), 8 GB RAM, Intel HD 620 integrated graphics, and SSD. Exact Windows edition, build, security servicing or ESU status, free disk space, runtime compatibility, and workload resource consumption remain independently unverified. |

Design for the permanent laptop. Prefer cloud AI and lightweight development processes. Avoid unnecessary background services, heavy local models, and Android emulators. Use a physical Android device when Android testing is needed. Benchmark actual startup and representative workloads on the permanent laptop before marking compatibility complete. Record idle and peak memory and CPU usage, and verify Windows security servicing on each host before sensitive use.

## 5. Development rules

**Authenticated Kafka deletion foundation.** Assistant has an explicit mTLS producer factory, and AI Intelligence has an unbound dedicated deletion consumer with manual acknowledged offsets and AI-owned V4 quarantine. Initial offsets require approved provisioning. Keep the worker stopped after an invalid record or unresolved commit until recovery is reviewed. AI provider dispatch now requires a one-time durable transition. Preserve the separate Identity runner and Task/Desktop delivery groups. See the [offline Kafka checkpoint](docs/implementation-acceptance-roadmap.md#offline-authenticated-kafka-deletion-checkpoint).

- Prioritize functional implementation, correctness, security and fault tolerance. Defer detailed performance tuning until representative workflows exist. Group related work where safe and keep independent source development moving when another integration environment is unavailable.
- Use sequential, bounded builds and tests with conservative JVM settings. Prefer at least 640 MiB available RAM. From 512 to 639 MiB, run only conditional lightweight operations when monitoring and safe recovery are possible. Below 512 MiB, limit work to source and lightweight static validation. Keep commit usage below 85% for isolated execution.
- Treat 50 pages input/s as an assessment trigger for isolated development. Compare repeated samples and available headroom, and avoid expensive runs during sustained severe paging. Recheck after conditions change. If cancellation is necessary, stop only owned test processes gracefully. These experimental thresholds are not capacity guarantees. Preserve strict live infrastructure, fault injection, combined workload, final and permanent-laptop acceptance gates. See [runtime profiles](docs/runtime-profiles.md).

- Understand and analyze the requirements before implementation. Inspect existing code and documentation before making changes.
- Preserve finalized architecture decisions. Surface potential changes for user review and never change a finalized decision silently.
- Verify command syntax, prerequisites, and technology and dependency compatibility before execution. Identify technical limitations before implementation.
- Write simple, clean, maintainable, resource-efficient code. Follow Java, Spring Boot, Python, and microservices best practices and avoid unnecessary complexity and dependencies.
- Execute authorized commands directly when possible. Explicitly select Python 3.12 using `py -3.12` or the appropriate Python 3.12 virtual environment.
- Explain important concepts and project-specific tradeoffs to support the user's learning in Java, Spring Boot, microservices, Apache Kafka, and Python AI.

## 6. Testing rules

- Test every implementation through its normal entry points. Cover positive, negative, boundary, and failure scenarios where applicable.
- Validate integration between Java, Python, Kafka, and PostgreSQL for workflows that span those components.
- Report actual commands, observed results, and exit codes. Distinguish newly executed checks from historical tests and identify any unavailable evidence. Never claim success without supporting evidence.
- Measure resource usage where relevant and record the host, workload, and measurement conditions. Verify compatibility independently on the permanent target.

## 7. Security and permission rules

- Never expose credentials, passwords, API keys, or tokens in output, source, logs, events, or reports. Never commit secrets.
- Never reformat existing Kafka storage or delete existing Kafka data. Preserve broker storage during upgrades and migration. Git does not contain the broker data.
- Do not install software, delete files, change system settings, commit, or push without explicit user authorization.
- Restrict project changes to `D:\JARVIS`. Do not modify files outside the project without explicit authorization.
- Apply least privilege to accounts, services, and integrations. Do not bypass sandbox or approval restrictions.
- Respect the temporary laptop owner's privacy and existing configuration. Keep the plaintext Kafka POC loopback-only and verify intended PostgreSQL bindings without changing the owner's configuration.

## 8. Communication and progress tracking

For each development task report completed activities, current activity, failed or blocked activities, pending activities, validation results, and the next recommended step. Include a progress percentage based on actual completed milestones within the stated scope. Give the completed count and total, and keep work pending if validation is still required.

When asking the user to execute a command, give the shell or interface (CMD, PowerShell, Git Bash, or Codex), the working directory and exact command, the required approval option if applicable, the expected output, and the steps to validate the result.

## 9. Current roadmap

### Phase 3 — Application Foundation Design and Migration Readiness

| Milestone | Scope | Status |
| --- | --- | --- |
| 3.1 | Development environment inventory | Completed on the temporary laptop |
| 3.2 | Dependency and version compatibility validation | Assessment completed. Permanent-laptop runtime validation pending. |
| 3.3 | Permanent laptop migration checklist | Checklist completed. Migration execution pending. |
| 3.4 | Automated environment verification script | Completed on the temporary laptop with the PostgreSQL configuration hash limitation documented below. Permanent-laptop execution pending. |
| 3.5 | Infrastructure startup and shutdown scripts | Implementation and simulation complete. Isolated live lifecycle acceptance and permanent-laptop validation pending. |
| 3.6 | Microservice boundaries and naming | Design and final review complete. See [service boundaries](docs/service-boundaries.md). |
| 3.7 | Service port allocation | Design and final review complete. Application listener and permanent-laptop runtime validation pending. See [service ports](docs/service-ports.md). |
| 3.8 | PostgreSQL data ownership | Design and final review complete. Database integration and permanent-laptop validation pending. See [data ownership](docs/data-ownership.md). |
| 3.9 | REST API conventions | Design and final review complete. Runtime contract validation pending. See [REST API conventions](docs/rest-api-conventions.md). |
| 3.10 | Kafka event contracts and topic strategy | Design and final review complete. Runtime integration and permanent-laptop validation pending. See [Kafka event contracts](docs/kafka-event-contracts.md). |
| 3.11 | Error handling and logging | Design and final review complete. Runtime conformance, redaction and fault-injection tests pending. See [error handling and logging](docs/error-handling-and-logging.md). |
| 3.12 | Security and configuration management | Design and final review complete. Security implementation and runtime integration validation pending. See [security and configuration](docs/security-and-configuration.md). |
| 3.13 | Java application foundation | Foundation implementation, local validation and final review complete. Full authentication, authenticated Kafka and PostgreSQL integration, and permanent-laptop validation remain pending. See the [Java foundation validation summary](docs/java-foundation.md). |
| 3.14 | Python application foundation | Implementation, isolated validation and foundation final review complete on the temporary laptop. Authenticated integration, business workflows and permanent-laptop validation remain pending. See the [Python foundation validation summary](docs/python-foundation.md). |
| 3.15 | Resource-efficient runtime profiles | Design, static validation and final review complete. Runtime orchestration implementation and combined-workload acceptance on the permanent laptop remain pending. See [runtime profiles](docs/runtime-profiles.md). |
| 3.16 | Foundation integration testing | Partial. Preparation and six offline contract checks reviewed and synchronized. Updated Java artifact smoke, authenticated REST/Kafka/PostgreSQL, isolated lifecycle and permanent-laptop acceptance remain pending. See [foundation integration tests](docs/foundation-integration-tests.md). |
| 3.17 | Documentation and GitHub synchronization | Pending |

**Phase 3.4 validation evidence.** The maintainer ran `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File D:\JARVIS\scripts\verify-environment.ps1` directly on the temporary laptop. The process-scoped policy allowed the normal file entry point and the script returned exit 0. Of 40 checks, 30 passed, zero failed, three warned, five were optional and two were skipped. Live hardware inventory reported the HP Pavilion Gaming Laptop 15-ec2xxx, Windows 11 Home Single Language build 22631, AMD Ryzen 5 5600H with six physical cores and 12 logical processors, NVIDIA GTX 1650 and AMD Radeon graphics, 7.35 GiB visible RAM with 1,331 MiB available, and 50.31 GiB free on C: and 81.89 GiB on D:. The warnings covered available RAM below the planning target, the working-tree change and PostgreSQL non-loopback listener bindings.

The Windows PowerShell 5.1 parser reported zero errors. Earlier simulated logic tests verified exit 1 for missing mandatory dependencies, exit 0 with stopped-service warnings, and exit 2 on an unexpected inventory failure. Read-only snapshots matched for the Kafka configuration, Kafka storage metadata, Git index, listener bindings, PostgreSQL service status and PowerShell policy scopes. PostgreSQL's registered data directory was confirmed, but direct hash reads of `postgresql.conf` and `pg_hba.conf` returned permission denied. A before/after hash comparison of those files remains unverified. The verifier checks listener scope and readiness without reading or modifying PostgreSQL configuration. The permanent laptop still requires an independent run and the migration acceptance checks.

The [approved incremental implementation and acceptance roadmap](docs/implementation-acceptance-roadmap.md) allows offline Phase 4 work while Phase 3 acceptance remains open. Existing milestone statuses and acceptance gates still apply. Infrastructure, credential provisioning and operational acceptance require separate authorization.

Phase 4.1 is finalized within the Identity domain and startup configuration scope. Final review reused the offline Java 21 build, 17 passing Identity tests and six passing foundation contract checks from the isolated run. Test process and listener cleanup were verified. See the [Identity domain foundation](docs/identity-domain-foundation.md).

Phase 4.2 offline implementation and final review are complete for Identity JDBC persistence, required success audit and the versioned PostgreSQL migration. Production authority wiring, failed-attempt audit handling and live PostgreSQL acceptance remain open. See [Identity persistence](docs/identity-persistence.md).

The Identity-only PostgreSQL acceptance harness compiled and rejected explicit selection with opt-in disabled before database access. Broad inherited workspace access and the current PowerShell script policy still block live provisioning. A reviewed private location, permitted execution context and the strict live resource gate are required. See [isolated Identity PostgreSQL acceptance](docs/identity-postgres-acceptance.md).

Phase 4.3 offline review is complete for the unbound JDBC credential adapter, audited pending-account provisioning, durable one-time bootstrap design and V2 migration source. The prior 41 offline Identity tests and six foundation contract checks cover this source baseline. Live V1-to-V2 migration, grants, PostgreSQL locking and audit durability remain unverified. Production operator verification, credential wiring, failed-attempt audit, recovery and password replacement with atomic session invalidation, end-to-end timing and authentication endpoint acceptance remain open. See [Identity credential foundation](docs/identity-credential-foundation.md).

Phase 4.4 offline implementation, validation and final review are complete. The unbound Spring Security foundation covers confidential BFF registration, Authorization Code with S256 PKCE, audited single-use redemption contract, scoped RS256 JWT access tokens and explicit local key trust. The review reused the 49 Identity tests and six offline contract checks. Actual OAuth endpoints, protected BFF browser integration, operator-provisioned trust and live integration remain open. See [Identity OAuth foundation](docs/identity-oauth-foundation.md).

Phase 4.5 offline implementation and validation are complete for Identity code and session storage, refresh rotation and reuse detection, revocation and current authorization. The offline run passed 55 Identity tests and six foundation contract checks. PostgreSQL migration, grants, concurrency, audit durability and restore acceptance remain gated. See [Identity session foundation](docs/identity-session-foundation.md).

Phase 4.6 offline implementation and validation cover service identity, delegation and protected caller contracts. The offline checks passed 57 Identity tests, four Python delegation checks and six foundation contract checks. Live mutual TLS, trust provisioning, durable replay and audit storage, and authenticated workflow acceptance remain gated. See [service delegation foundation](docs/service-delegation-foundation.md).

Phases 5.1–5.6 and 6.1–6.5, plus the Phase 6.6 native mTLS and offline Kafka deletion consumer checkpoints, were reviewed and synchronized. The lightweight Java HTTPS fixture compiled and 10 focused Assistant tests passed. Preflight blocked the network run at 1,100–1,107 MiB against the approved 1,536 MiB startup gate. Isolated PostgreSQL, authenticated Kafka, approved Groq and permanent-host acceptance remain open. See [Phase 6.6 follow-up](docs/implementation-acceptance-roadmap.md#phase-66-https-and-postgresql-readiness).

Track these confirmed open activities regardless of milestone numbering:

- Complete separately authorized isolated infrastructure lifecycle acceptance on an eligible environment before final foundation acceptance in Phases 3.16–3.17. The temporary laptop is ineligible for the isolated run. PostgreSQL protocol readiness was verified, and unavailable executable paths correctly leave process identity unknown. See [infrastructure validation and recovery](scripts/infrastructure.md#validation-and-proposed-live-test).
- Independently validate permanent-laptop compatibility, Windows servicing, and resource consumption.
- Validate pgvector compatibility with the target PostgreSQL installation.
- Verify authenticated PostgreSQL access using least-privilege application roles.
- Integrate and validate Groq.
- Implement the first authorized business workflows against the finalized service boundaries, data ownership, and versioned REST and Kafka contracts. The Java foundation provides the application entry points and local health behavior.

### Future integration backlog

**Intelligent Job Search, Application and Professional Networking Assistant.** Evaluate Naukri.com and LinkedIn in [Phase 12](docs/implementation-acceptance-roadmap.md#phase-12-job-application-and-professional-networking-assistance). Plan configurable search preferences, scheduled job discovery and matching, truthful resume and application preparation, duplicate prevention, permitted profile updates, recruiter and relevant contact discovery, personalized connection invitation and referral-request drafts, application and networking follow-up tracking, interview reminders, daily reporting and future dashboard integration.

Use Java Task and Automation for scheduling, duplicate prevention, approvals and audit, Assistant and Conversation for user-facing coordination, and AI Intelligence for matching and drafts. Preserve the existing six services. Verify each platform's terms, permitted integration methods and account authorization before implementation. External submissions, profile changes, invitations and referral messages require fresh Java authorization and recorded approval for any JARVIS execution. When automation is prohibited or permission is unverified, prepare drafts for the user to submit manually. Never bypass CAPTCHA, access controls or platform restrictions.

Latest Phase 6.6 checkpoint: the reviewed HTTPS fixture/readiness commit `0ac63df222c12b3b19d08fb3a8c4253c55687053` was pushed and independently verified as `origin/main`. Actual Java-to-Python HTTPS remains pending. Fresh Windows performance-counter and CIM sampling returned no usable resource value, so the approved two-process profile did not start. The Assistant has an offline Identity assertion verifier source and focused JUnit source; Java 21 `javac` compiled them against cached jars. Maven execution was blocked because the local Maven repository lacks the Spring Boot 4.2.0 parent POM. Route controllers now pass fixed operation/resource scope to the verifier port; no production peer-source or trust bean is wired, so protected routes remain disabled. See the Phase 6.6 checkpoint in the acceptance roadmap.

**Phase 6.6 caller assertion validation update (2 December 2026).** The Boot 4.2.0 parent and Assistant dependencies were resolved from the configured Maven Central mirror into the ignored project-local `backend/assistant-conversation/target/maven-repository`; no global install or version override was used. The full bounded offline Assistant Maven suite passed 37 tests, including caller assertion, controller, workflow, generation, JDBC, outbox and health-only checks. The six foundation checks passed. Existing Identity delegation tests cover current-session logout/revocation and authorization loss; Identity code was unchanged. The new Assistant caller verifier is still unbound to production TLS/trust/replay adapters, so authenticated routes remain disabled. A pre-run Win32 memory sample showed 1,121 MiB available and 71% commit; test peak and paging rate were not measured. The Java/Python HTTPS acceptance remains pending.

### Phase 11 — Basic web interface (offline foundation)

Keep fixture mode explicitly labeled and in-memory only. Backend mode must remain same-origin and fail closed until the verified BFF session, CSRF controls, Identity handoff, trusted service identity and protected Assistant routes pass acceptance. Never accept browser-supplied identity, expose credentials to client bundles or store real tokens in browser storage. Preserve Java authorization as the final authority. See [frontend README](frontend/README.md) and the [implementation acceptance roadmap](docs/implementation-acceptance-roadmap.md#phase-11-basic-web-interface).

Phase 11.1–11.3 offline frontend implementation: Next.js 16.4.6 / React 19.3.1 pinned with a lockfile; strict typecheck, lint and four fixture/API tests passed after final review. The updated source passed the production build and loopback smoke during Phase 11.4 validation after paging settled. Fixture UI is disabled in production. Backend conversation route stays same-origin and returns fail-closed `503`; no verified BFF authentication is wired. See the frontend README and Phase 11 roadmap.

Phase 11.4 offline BFF security handlers and adapters passed final offline review. Use controlled fixtures for PKCE, one-use callback state, server sessions, CSRF, refresh, logout and scoped Assistant list assertions. The shipped routes remain disabled until accepted Java bindings, provisioned HTTPS/mTLS trust and durable session, replay and audit acceptance. See the frontend README and Phase 11 roadmap.

Identity HTTP and Assistant ingress offline checkpoint. The Java handlers reuse audited OAuth, session, revocation and delegation services. Assistant adds direct connector certificate validation, Identity freshness verification and an atomic JDBC replay/audit claim with V4 migration source. Runtime routes remain disabled. Accept the protected browser login, durable stores and audit, mTLS, PostgreSQL, Kafka and the AI provider before enabling the authenticated conversation workflow. See the first authenticated conversation checkpoint in the acceptance roadmap.

Browser login and authenticated conversation offline checkpoint. Identity owns the credential form, OAuth approval, required failed-attempt and issuance audit, and V5 browser flow/session records. The BFF uses an encrypted, atomically claimed storage adapter over Identity mTLS. Offline chat uses the existing Assistant list, create, history and append contracts. Production authentication, protected connectors and first AI reply acceptance remain gated. See the first authenticated conversation checkpoint in the roadmap.

Authenticated turn checkpoint. Assistant commits the user message before attempting generation, uses the committed message ID for deduplication, and rechecks disclosure and Identity authority before persisting replies. Protected runtime assembly remains explicit and disabled in shipped profiles. See the first authenticated conversation checkpoint for validation and live gates.

The approved lightweight Java-to-Python HTTPS fixture passed all eight synthetic mTLS cases. The Identity PostgreSQL isolation preflight still rejects the workspace disposable path ACL. Live PostgreSQL, authenticated Kafka and full browser-turn acceptance remain open.

The maintainer passed isolated live Groq acceptance through the existing adapter with GPT-OSS 20B in 996 ms (91 prompt, 15 completion, 106 total tokens). Production provider and full browser-turn acceptance remain gated. See the first authenticated conversation checkpoint.

PostgreSQL readiness recheck. The non-admin runner could not establish trusted control of the proposed disposable directory ancestors. The read-only guard exited 1 on the parent ACL, and the directory remains absent. Independent port, binary, disk and resource checks completed. Use an eligible checkout and obtain a passing private-root guard before approving isolated PostgreSQL startup or migrations. See the first authenticated conversation checkpoint.

Phase 8.1 and 8.2 have an offline Java Task domain, revision-bound decisions, required audit and a Task-owned JDBC/V1 persistence foundation. Existing protected routes remain disabled. No action execution authority is granted by AI proposals or historical receipts. The alternate Identity PostgreSQL checkout under the runner-owned Documents folder awaits separate private provisioning approval. See the acceptance roadmap.

Phase 8.3 and 8.4 add offline Task REST and scheduler foundations. Protected ingress and dispatch remain disabled. The approved private checkout and Identity disposable root passed ownership, protected ACL and read-only guard checks. One resource sample exceeded the strict live paging threshold. Live database provisioning and migrations still require separate approval and a fresh gate. See the acceptance roadmap.

Phase 8.5-8.6 Task execution/outbox/inbox foundation is committed locally as `e5b486f`; follow-up actor-bound reconciliation audit and revision-bounded claim expiry is committed as `eb948a3`. The full Task suite passes 33 tests. Runtime action execution and authenticated Kafka remain gated. Push is pending because GitHub was unreachable. See the acceptance roadmap.

The PostgreSQL process identity guard correction is committed locally as `b99aed5`. Windows-native wide argument parsing and canonical path comparison pass one valid and five rejecting cases; executable, exact data directory, owner SID, PID-file path/port, process creation time and sole loopback listener checks remain required. The approved private checkout is still detached at `d1fb641`, but its owner/allowed SID is `...-1003`, not the non-elevated runner `...-1007`. The elevated empty-root check passed; the actual runner access/ownership check failed. No local Git transfer, PostgreSQL start or SQL was performed. GitHub is unreachable; push and Identity V1 acceptance remain pending.

Phase 10 offline Desktop Automation now has strict request/result and claim-response contracts, the documented Task claim route adapter port, fixture-only action allowlisting, a SQLite journal requiring an injected private ACL verifier, version-0 journal upgrade, durable rejection quarantine, request offset semantics and stable retryable result publication. A fresh Java claim is persisted with exact task, worker, revision, action and expiry bindings; only that persisted claim can open the journal effect fence. Generic transitions cannot start or reconcile an action, and uncertain outcomes remain held. Java exposes a conditional claim route and owner-authorized reconciliation remains internal to the Task domain. The full offline suites pass 44 Python, 33 Task and six foundation tests. No Windows ACL verifier, production mTLS client, reconciliation HTTP contract, Kafka consumer/producer, or desktop effect is wired. Stage D changes remain uncommitted for maintainer review.

**Restart stabilization, 3 December 2026.** Local HEAD and cached `origin/main` are `eb948a37ae9257008ea63c36619a5430e5f27218`, and the remote-tracking reflog records an update by push. Live GitHub verification failed to connect on 443. The pending Task/Desktop review isolated the worker verifier from browser Task ingress, enforced attempt IDs independently at both journal boundaries, closed SQLite connections explicitly, and confirmed audit failure rolls back reservation without committing a Kafka offset. The bounded Maven suite passed 33 tests and the Desktop Python 3.12 suite passed 45, both exit 0. Six foundation and six process-identity checks are historical evidence for unchanged inputs. The sandbox denied `.git/index.lock`, so the reviewed changes remain in the working tree.

The command runner is the medium-integrity local Windows account `CodexSandboxOffline` (SID ending `1007`). The authorized non-admin account is SID `1003`. The runner received access denied reading the existing private checkout ACL and Git metadata. Identity V1 did not start. Use the [manual private-checkout procedure](docs/identity-postgres-acceptance.md#resume-v1-as-the-private-checkout-owner) as the authorized owner. Identity V2–V5, Assistant and AI PostgreSQL acceptance, authenticated Kafka, operational trust, the first authenticated browser turn and permanent-laptop acceptance remain pending.
