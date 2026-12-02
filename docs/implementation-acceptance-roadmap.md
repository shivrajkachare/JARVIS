# Approved incremental implementation and acceptance roadmap

The approved sequence preserves the approved milestone numbering and requirements. Phase 3.16 is partial. Phase 3.5 still requires isolated live lifecycle acceptance, and Phase 3.17 remains pending. No Phase 4 implementation or live acceptance was performed here. [Current acceptance cases](foundation-integration-tests.md) · [Runtime profile design](runtime-profiles.md)

## Approved sequencing decision

Phase 3.16 requires actual protected routes, identity and delegation, migration and transaction behavior, durable event processing, claims and memory barriers. Those capabilities are outside the six health-only foundations. If all Phase 3 acceptance is treated as a prerequisite for implementing any Phase 4 code, the roadmap deadlocks. Likewise, the Phase 3.15 profile design alone cannot satisfy the permanent-laptop runtime orchestration gate.

The maintainer approved narrowly scoped offline implementation behind disabled authenticated profiles while Phase 3 remains open. Keep every existing case attached to its acceptance gate. Foundational integrations can run as soon as their owners, drivers, test credentials and isolated resources are available. Defer only the specific unexecutable tests, with their existing identifiers and dependencies intact.

| Gate | Evidence required | What it permits |
| --- | --- | --- |
| Foundation implementation | Six independent service shells and safe defaults. Existing Java and Python component evidence | Contracts, domain code and fixtures can be developed locally |
| Foundation contract validation | Six static checks, previous component and process evidence, and final corrected Java artifact smoke | Confidence in the foundation contract. Authenticated workloads remain gated |
| Infrastructure lifecycle acceptance | LIFE-01 and LIFE-02 on eligible isolated resources, under the existing Phase 3.5 procedure | Confirms ownership, recovery and operator procedures. Authenticated application use has its own gates |
| Security implementation acceptance | Numbered Identity work below, verified trust, durable state, protocol negatives and relevant consumer enforcement | Enables approved synthetic protected slices once their own gates pass |
| Incremental service integration | Apply original case IDs to each implemented protected slice with its actual dependencies | Evidence for the tested slice only. Preserve outstanding variants of shared cases |
| Final foundation acceptance | Mandatory Phase 3.5, all applicable Phase 3.16 cases, permanent target evidence, then Phase 3.17 documentation and synchronization | Accept the foundation against its defined scope |
| Final application acceptance | Feature-specific end-to-end, negative, recovery and deployment/security review using the real feature boundary | Consider operational rollout only after applicable approvals. Real sensitive actions remain subject to Java authority, fresh claims and audit |

Approved incremental order: develop Identity offline while the host owner locates eligible infrastructure. Run PROC-03 once one isolated JVM has adequate headroom and permission. Run LIFE-01 then LIFE-02 independently of application code. In parallel with controlled Identity acceptance, prepare the isolated PostgreSQL and authenticated Kafka tests. Implement and validate the protected conversation/memory and task/desktop slices incrementally. Validate voice as its own optional path and orchestration on the permanent target after the corresponding slices are implemented. Reconcile all gates before final foundation acceptance.

## Classification of the 27 deferred cases

Codes mark cumulative prerequisites. **E** is an eligible isolated test environment. **L** additionally requires the mandatory Phase 3.5 lifecycle procedure and authority when an infrastructure lifecycle operation is part of the case. **S** is provisioned test trust. **I** is implemented Identity and Security. **A** is Assistant. **M** is AI Intelligence or memory. **V** is Voice. **T** is Task. **D** is Desktop. **O** is runtime orchestration. **P** is permanent-laptop validation. **DB** is isolated PostgreSQL. **K** is authenticated Kafka. The original matrix still governs procedures, permissions and cleanup.

No member of the 27-case matrix can execute on the current foundation with resource headroom alone. **PROC-03** is a separate outstanding check, executable on the existing foundation with corrected JARs, verified free loopback ports, sufficient headroom for one JVM and approval for one-at-a-time startup and cleanup. It is not counted among the 27.

| Case | Categories | Earliest executable checkpoint and scope |
| --- | --- | --- |
| REST-01 | E, S, I, A, T, DB | 4.6 plus protected Assistant and Task policy clients and Task routes. First Java policy hop may run earlier independently |
| REST-02 | E, S, I, A, M, V, T, D, DB | 4.6 plus each implemented call edge. Complete after generation, transcription and outbound Desktop claim paths all pass |
| REST-03 | E, S, I, A, M, V, T, D | 4.6 with the first protected peers. Repeat for each applicable transport and receiver, including Python and Next.js as applicable |
| REST-04 | E, S, I, A, T, DB | Identity issuer and verifier negatives at 4.4. Full case at 4.6 with protected callers, session state and current revoked-grant checks |
| REST-05 | E, S, I, A, T, DB | 4.6 plus authorized Assistant and Task owned-resource routes. Cover both owners |
| REST-06 | E, S, I, A, M, V, T | 4.6 plus the first outbound client with deadline and retry behavior. Repeat by implemented edge using inert dependency faults |
| REST-07 | E, S, I, A, T, DB | 4.6 plus durable idempotency on Assistant and Task mutation routes. Exercise each owner |
| KAF-01 | E, S, I, A, M, T, D, DB, K | Protected conversation outbox and projection for the first direction. Complete after Task dispatch and Desktop journal/results pass |
| KAF-02 | E, S, K | Authenticated broker and ACL fixture available. Approved test principals and synthetic records suffice before application code. Service behavior is covered by KAF-01 |
| KAF-03 | E, S, I, A, M, T, D, DB, K | First implemented durable outbox/consumer pair. Repeat across conversation, dispatch and result paths |
| KAF-04 | E, S, I, A, M, T, D, DB, K | First durable consumer with checkpoint and dedupe. Complete after exercising AI, Task and Desktop consumption |
| KAF-05 | E, L, S, I, A, M, T, D, DB, K | After LIFE-01/02 and an authorized outage window. Run against each implemented durable transport path |
| KAF-06 | E, S, I, A, M, T, D, DB, K | First implemented quarantine and replay path. Repeat across consumer owners with deletion and execution safety checks |
| PG-01 | E, S, I, A, T, M, DB | 4.2 for Identity. Add Assistant, Task and AI owner-specific connections before closing the case |
| PG-02 | E, S, I, A, T, M, DB | 4.2 for Identity Flyway and role negatives. Complete after each owner migration, including the reviewed AI migration path |
| PG-03 | E, S, I, A, T, M, DB | First implemented Assistant, Task or AI durable transaction. Complete atomicity coverage for all three |
| PG-04 | E, S, I, A, T, M, DB | 4.2/4.5 for Identity restore and newer revocations. Complete once the other durable stores and replay barriers can be reconciled |
| PG-05 | E, S, M, DB, P | If vector retrieval is selected, after the AI extension migration and isolated target compatibility/restore are ready |
| SAFE-01 | E, S, I, T, DB | 4.6 plus immutable Task approvals and claim-state validation. An inert claimant is sufficient |
| SAFE-02 | E, S, I, T, D, DB | 4.6 plus the Task claim and Desktop final-begin flow with a synthetic worker and inert effect adapter |
| SAFE-03 | E, S, I, T, D, DB, K | Task dispatch plus Desktop journal, inert effect boundary, results and Task reconciliation implemented |
| SAFE-04 | E, S, I, T, D, DB | Identity audit fault at 4.2/4.5. Full case after Task durable audit and Desktop pre-/post-effect journal boundaries exist |
| SAFE-05 | E, S, I, A, M, DB, K | Authorized memory event flow with durable deletion barriers, restart and restore fixtures |
| SAFE-06 | E, S, I, A, M, DB | 4.6 plus Assistant revision/consent checks and AI retrieval or provider fixture. Race revocation between retrieval and disclosure |
| LIFE-01 | E, L | As soon as a test host passes the Phase 3.5 preflight and the owner separately authorizes lifecycle operations |
| LIFE-02 | E, L | After LIFE-01 establishes ownership, with a separate approved recovery and persistence window |
| RUN-01 | E, L, S, I, A, M, V, T, D, O, P; DB, K by slice | After LIFE-01/02 and implementation of each selected workflow and its ownership-aware orchestration. Verify each approved target profile separately |

## Eligible environment for Phase 3.5

| Requirement | Minimum and acceptance evidence |
| --- | --- |
| Host and resources | Authorized Windows host or isolated environment with Windows PowerShell 5.1, Java 21, Kafka 4.4.0, the approved Python 3.12 probe environment with confluent-kafka, PostgreSQL 18 and `pg_isready`. Plan for **2 GiB available at idle and at least 1 GiB during the run**, with paging, CPU and timeout monitoring. Disk must hold the independent broker and database data, retained backup/recovery copies and expected growth. Set a measured free-space floor before copying |
| Broker | No other Kafka JVM, including the existing POC broker, even on a different port. Use a previously initialized disposable Kafka storage copy and separate backup. Match configuration and storage identity to that copy. Reserve collision-free IPv4 loopback broker and controller ports |
| PostgreSQL | Dedicated stopped test service, distinct service registration and test data directory, correct service identity and separate loopback port. Existing service and data remain under their owner's control |
| Ownership and control | Existing non-elevated account authority to query, start and stop the exact test service and to see executable paths, creation times, command lines and listener ancestry. Reserve a checkout with no stale ownership state and check parent/child lineage and config identity. An accepting protocol or PID alone is insufficient |
| Isolation and cleanup | Confirm source and test paths are distinct. Retain a source metadata/config baseline and recoverable copies. Use the approved status and dry-run commands first. Verify repeated start keeps the same owned instances, graceful shutdown releases process and listeners, and restart proves persistence. Preserve ownership and logs on ambiguity. Only the owner reconciles unknown instances. No forced stop or source storage changes |

**Established blockers:** The temporary laptop remains ineligible. It has no identified dedicated PostgreSQL test service, the operating account lacks the required executable path visibility, and the existing PostgreSQL bind limitations remain documented. Kafka being stopped in the last verified state does not remove those blockers or qualify the host. The last resource sample was 691 MiB available, below the combined planning threshold. The PostgreSQL identity investigation was not repeated.

**Verify on a candidate:** Authorizations and support, currently running broker processes, visibility before and during startup, free ports, actual RAM/paging/disk budget, dedicated data copies, and safe rollback. The permanent laptop is a capacity target and is not yet qualified as a lifecycle test host. Prefer an independently permitted environment. [Existing isolated procedure](../scripts/infrastructure.md#validation-and-proposed-live-test)

## Approved Phase 4 Identity and Security sequence

The Java shell currently has a deny-by-default security chain and health endpoints. It issues no tokens and has no database client. Keep its synthetic foundation profile isolated. The implementation profile stays closed until its required configuration and verified trust are present. Use the existing Identity deployment as the OAuth authorization server. Select compatible supported Spring Security OAuth authorization-server/resource-server modules, PostgreSQL JDBC and Flyway components, and a maintained Argon2 provider only after review. Dependency selection and approval remain separate.

| Checkpoint | Depends on | Scope and offline evidence | Additional requirements and acceptance linkage |
| --- | --- | --- | --- |
| **4.1 Domain, authorization policy and configuration contract** | Approved sequencing and task-specific authorization | Model account states, controlled one-time maintainer provisioning, registered clients, roles/permissions, deny-by-default policy, session and audit invariants. Design typed configuration, protected secret references and fail-closed startup. Test with fakes, synthetic settings and an injected clock | Decisions on account lifecycle, least privilege and audit retention. No live dependencies to develop |
| **4.2 Owned persistence, migration and audit** | 4.1 | Design Identity-owned tables, transaction boundaries, audit append path and rollback fixtures. Unit-test repository contracts and audit failure behavior | Reviewed JDBC/Flyway, isolated PostgreSQL, verified TLS and independent owner, migration, runtime and backup roles. Validate Identity portion of PG-01/02/04 and pre-effect audit failure for SAFE-04. Audit durability and migration behavior require real PostgreSQL |
| **4.3 Controlled provisioning and password verification** | 4.1 for isolated development, 4.2 for persistence acceptance | Implement controlled bootstrap/recovery, generic login failures, bounded throttling and verification, per-password Argon2id salts, reviewed work factors and rehash on successful sign-in. Test invalid, disabled, repeated and contention cases | Reviewed encoder/provider and isolated store for audit/provisioning. Start at the documented 19 MiB, two iterations, parallelism one, then benchmark without reducing the security baseline |
| **4.4 OAuth authorization and access-token validation** | 4.1 and 4.3, plus 4.2 for durable flow | Implement Authorization Code with PKCE S256, exact redirects, client registration, state and one-time code binding. Next.js confidential client, future mobile public client. Reject implicit and password grants. Use scoped asymmetric RS256 access tokens, explicit token type, algorithm allowlist and exact issuer/audience. Test invalid code, verifier, redirect, token signature, issuer, audience, timing and scope | Review supported OAuth modules and protect signing material. Separately authorize disposable keys, issuer/callback setup and approved HTTPS. Run token-validation portion of REST-04. Browser/client acceptance also requires implemented Next.js session and callback behavior |
| **4.5 Refresh families, revocation and current policy** | 4.2 and 4.4 | Implement opaque refresh credentials with protected digests, one-time rotation, atomic reuse detection, logout, recovery invalidation, bounded session lifetimes and roles/permissions with current resource policy. Test race, expiry, lost response and failure with controlled clocks and stores | Real PostgreSQL concurrency, audit and restore checks. Verify reuse revokes the family and privileged requests require current authorization even with an unexpired JWT. Finish Identity-specific PG-04 and REST-04 evidence |
| **4.6 Verified peer identity and delegation** | 4.4 and 4.5 | Enforce mTLS and explicit route allowlists, peer-bound scoped delegation and freshness at Java authorization boundaries. Exercise negative policy and trust-configuration cases with in-process fixtures | Provision trust out of band. Prove verified distinctions between peers in Java, Python and Next.js at applicable boundaries. Test forged forwarded identity, incorrect SAN/chain, replay and stale trust. Run REST-03 and enable REST-01/02/04/05/06/07 and SAFE cases only as their downstream components become available |

For 4.4 and 4.6, validate cold start with trust distributed out of band, bounded key overlap, key retirement, stale trust rejection and recovery after revocation. For 4.4 browser acceptance, verify Next.js keeps tokens server-side and uses protected cookies, CSRF controls and session-bound callbacks. Test applicable mobile behavior when mobile exists. Retain the foundation profile while these protected flows are unavailable.

Pair 4.1 with the offline transaction and audit design from 4.2. Pair 4.2 database acceptance with 4.3 provisioning once the same dedicated store and security fixtures are authorized. Pair 4.4 and 4.5 implementation where one coherent session/token model avoids rework, while recording OAuth negatives and refresh concurrency as separate gates. Develop 4.6 configuration and verification in parallel once the delegation contract is agreed. Keep live mTLS cross-runtime proof independent. Credential provisioning, migration and lifecycle windows require separate authorization from offline implementation. Preserve offline trust bootstrap and the acyclic REST graph. [Security design](security-and-configuration.md) · [Java foundation](java-foundation.md) · [Service boundaries](service-boundaries.md)

## Phase 5 Assistant and Conversation

| Milestone | Offline scope | Acceptance still required |
| --- | --- | --- |
| 5.1 Conversation and message domain | Owner-scoped conversations, lifecycle, role-specific message authorization, bounded content, ordered history, pagination and idempotency contracts | Protected ingress and verified user/service context. Apply REST-01/03/04/05/07 at the implemented boundaries |
| 5.2 Assistant-owned persistence and outbox | JDBC transactions, versioned PostgreSQL migration source, durable idempotency and content-free deletion invalidation outbox | Isolated Flyway, grants, rollback, replay, restore and concurrency checks under PG-01/02/03/04. Deliver and consume the outbox under KAF-01/03/04 and preserve outage and reconciliation gates |
| 5.3 Assistant REST foundation | Owner-scoped conversation and message routes, bounded cursors, validated idempotent mutations and safe problem responses | Verified Identity/BFF ingress, cursor key provisioning, REST-01/03/04/05/07 and Assistant persistence acceptance |
| 5.4 Assistant-to-AI communication | Versioned single-turn generation, scoped grant and mTLS transport contracts, bounded retry and atomic response deduplication | Protected Python receiver and durable grant and operation replay, live REST-02/03/06, disclosure race and fault acceptance, and Phase 6 provider integration |
| 5.5 Kafka outbox relay | Leased and fenced claims, acknowledged publication, bounded retry and producer-side quarantine in Assistant-owned storage | Apply V3 in isolated PostgreSQL, verify real concurrency and recovery, then exercise authenticated Kafka delivery, consumer deduplication and reconciliation under KAF-01–06 as applicable |
| 5.6 Offline conversation workflow | Verified-principal REST fixture through persisted turn, controlled AI HTTP application boundary, canonical reply and deletion outbox | Deploy the protected Python receiver and provider adapter in Phase 6. Complete authenticated REST, PostgreSQL, Kafka, disclosure and permanent-host acceptance |

These milestones prepare the protected conversation slice. Live authorization, Kafka delivery and consumer integration, provider generation and permanent-laptop workload acceptance remain open.

Offline validation for 5.5–5.6 passed 35 Assistant tests, four delegation checks and six foundation checks. The seven relay/JDBC fixture tests include the Spring Kafka producer double. Four workflow tests cover verified ingress, canonical persistence, generation failures and deletion invalidation. [Assistant validation and Phase 6 prerequisites](../backend/assistant-conversation/README.md#phase-55-and-56)

## Phase 6 AI Intelligence

| Milestone | Offline scope | Acceptance still required |
| --- | --- | --- |
| 6.1 Python generation receiver | FastAPI contract, scoped RS256 and peer verification, atomic replay audit and execution reservation through the AI-owned PostgreSQL journal | Verify the ASGI peer adapter, trust and current context policy. Accept migrations, grants, concurrency, deletion, restore and reconciliation under the relevant REST, PG and SAFE cases. |
| 6.2 AI provider abstraction and Groq | Approved single-turn provider contract, bounded Groq client and mocked transport | Authorize an isolated synthetic run after trust, durable state and provider privacy, model, quota and credential controls are accepted. Preserve Kafka and permanent-host gates. |
| 6.3 Prompt and context | Separate JARVIS instructions from one authorized turn, with bounded UTF-8 trimming and validated text output | Verify disclosure and prompt behavior under the approved synthetic provider workload. |
| 6.4 Execution reliability | Durable dispatch and completion fences, explicit reconciliation holds and deletion barrier with response purge | Accept V2, role separation, real lock/rollback behavior, authenticated deletion delivery and the protected connector before live generation. |
| 6.5 AI agents and controlled tools | Offline orchestration, pure read-only reasoning and structured user-submitted action drafts. Connector feasibility and a no-listener mTLS harness are prepared. | Review the agent and connector candidate. Preserve explicit user submission and Java Task authority for any later task flow. |
| 6.6 Protected generation integration | Partial. Native Anycorn mTLS and scoped delegation passed on isolated Windows loopback with a controlled journal and provider. | Actual Java-to-Python HTTPS awaits a passing combined resource gate. Isolated PostgreSQL, authenticated Kafka, operational trust and provider approval remain required for a synthetic Groq turn. |

The Python 3.12 offline run passed 29 AI Intelligence tests, four delegation checks and six foundation checks. The default runtime remains health-only. [Validation and live prerequisites](../python-services/ai-intelligence/README.md#phases-61-and-62)

Phase 6.3–6.4 validation passed 34 AI Intelligence tests, 10 focused Assistant tests, four delegation checks and six foundation checks. The protected ASGI connector remains a live acceptance prerequisite. [Connector review and live steps](../python-services/ai-intelligence/README.md#phases-63-and-64)

Phase 6.5 and connector preparation passed 47 AI Intelligence tests, four delegation checks and six foundation checks. The TLS harness used an in-process handshake and ASGI fixture. [Results and remaining steps](../python-services/ai-intelligence/README.md#phase-65-and-connector-preparation)

Phase 6.6 native acceptance verified a process-owned loopback listener, required client certificates, verified ASGI peer evidence, scoped RS256 delegation, replay handling, and graceful cleanup. Offline regressions passed 47 AI tests, 10 Assistant tests, four delegation checks and six foundation checks. Both combined preflight samples, 1,340 and 1,352 MiB available, were below 2,048 MiB, so the Java network run remains pending. [Native checkpoint evidence](../python-services/ai-intelligence/README.md#phase-66-native-mtls-checkpoint)

The follow-up combined gate exited 9 at 1,506–1,511 MiB available and 87–2,142 pages input/s. The isolated lightweight HTTPS profile is proposed for review. The existing Kafka deletion contract now has an offline AI consumer and V3 audit and barrier migration source. The final fixture run passed 61 AI tests, four delegation checks and six foundation checks. Authenticated Kafka offsets, rebalances, PostgreSQL durability and restore still require live evidence. [Phase 6.6 follow-up](../python-services/ai-intelligence/README.md#phase-66-offline-kafka-and-lightweight-https-assessment)

### Phase 6.6 HTTPS and PostgreSQL readiness

The maintainer approved the lightweight profile for the synthetic two-process HTTPS fixture. Cached Maven compiled the Java entry point, ran `AiGenerationTest,ConversationWorkflowTest` with 10 passes, and exited 0 before the Python preflight. The explicit `tests/java_https_acceptance.py` invocation exited 1 at the startup gate. Its two samples showed 1,107 and 1,100 MiB available, about 71% commit and 15–23 pages input/s. The preflight process peaked at 77.6 MiB working set. Both memory samples were below the approved 1,536 MiB floor. No Java client, native listener or disposable keys were started or created. Actual network results and combined working sets remain pending. [Fixture invocation](../python-services/ai-intelligence/README.md#approved-lightweight-https-fixture)

The earliest PostgreSQL acceptance step is the prepared Identity-only V1 preflight. Review an empty, named private root at `backend/identity-security/target/identity-postgres-acceptance` and the permitted execution context, then run `scripts/Test-IdentityPostgresIsolation.ps1` without `-VerifyRunning`. Confirm the root and parent cannot be substituted, verify loopback port exclusions for 15432/15433, executable ownership visibility, disk, and the existing standalone resource gate. The native TLS fixture's private ACL pattern is evidence for a possible provisioning method. The fixed database path still needs independent approval and verification.

Separate authorization must cover creating that private root, disposable key and secret custody, standalone `initdb` and loopback startup/shutdown, owner/migrator/runtime/observer and foreign negative-test roles, scoped Flyway and synthetic SQL writes, fault injection, backup/restore, and exact-root cleanup after verified shutdown. Preserve the existing PostgreSQL installation and the separate Phase 3.5 service lifecycle gate.

After preflight, run `IdentityPostgresIT` against the documented V1 target first. It covers Identity authentication and grants, required audit rollback, and concurrency. Accept Identity V2–V4 upgrades, credential/session replay and revocation separately. Then accept Assistant V1–V3 on its own database for transaction, outbox and deletion behavior, and AI V1–V3 on its own database for grant audit, fencing, receipts and terminal deletion. Keep owner, migration, runtime and audit/recovery access distinct. Verify restore does not revive revoked grants or deleted content. The Assistant and AI SQL sources still need isolated live harnesses and grants. Authenticated Kafka invalidation and approved Groq trust, account controls and credentials remain separate gates. [Identity PostgreSQL procedure](identity-postgres-acceptance.md) · [Database ownership](data-ownership.md)

## Maintainer decisions and risks

1. Confirm scope for each subsequent implementation task and authorize runtime acceptance independently. The sequencing decision grants no deployment authority.
2. Nominate the Phase 3.5 host and responsible operators. Separately approve test infrastructure provisioning, database roles and migrations, lifecycle actions, fault injection, recovery and eventual target benchmarks.
3. Approve test-key custody and operator procedures, account bootstrap and recovery, exact token lifetimes and policies, client registration and audit retention. Confirm cross-runtime authenticated peer visibility before choosing the deployment approach.
4. Keep the profile closed where trust, fresh authorization, owned state or audit cannot be verified. Resource pressure, migration compatibility and ambiguous restores remain unresolved. A restored state or lost response must not revive expired credentials, stale memory or uncertain effects. Final application acceptance also requires feature-specific permission and adapter validation before real actions.

## Phase 11 Basic web interface

This phase advances independently from live service integration. The client is a Next.js App Router application and remains a same-origin server-side BFF boundary; frontend checks never substitute for Identity or Assistant authorization.

| Milestone | Offline scope | Acceptance still required |
| --- | --- | --- |
| 11.1 Frontend foundation | Strict TypeScript, pinned dependencies and lockfile, app structure, server-only mode configuration, lightweight API adapter and fail-closed BFF route | Review dependency supply chain, production configuration, security headers and deployment profile |
| 11.2 Basic JARVIS interface | Responsive dark chat shell, accessible navigation, history, empty/loading/error states and composer | Browser accessibility, responsive and cross-browser checks on supported hosts |
| 11.3 Fixture conversation flow | Synthetic in-memory conversation selection and deterministic labeled sample replies; no external provider or persistence | Keep fixture and authenticated modes distinct. Verify no fixture behavior or sample data leaks into production mode |
| 11.4 Authenticated BFF integration | Offline security handlers and transport adapters passed final offline review. Production activation remains disabled. | Requires Identity OAuth/PKCE client registration, protected callback/session cookies, CSRF defenses, verified BFF service identity and scoped caller assertion, direct trusted TLS peer extraction, durable replay/audit, protected Assistant ingress and accepted owned databases. Verify Java-to-Python HTTPS, authenticated Kafka deletion invalidation and provider approval for the full conversation workflow |

Phase 11.1–11.3 are implemented offline. Strict TypeScript, ESLint and four Node tests passed after final review. After paging settled, the combined Phase 11.1 through 11.4 production build and loopback smoke passed. Production authentication and backend forwarding remain disabled. Missing/unknown mode disables messaging; fixture mode is limited to non-production; explicitly configured backend mode returns a safe `503` until 11.4 acceptance. The homepage resolves mode at request time and is uncached. See [frontend README](../frontend/README.md).

Phase 11.4 fixture coverage exercises S256, one-time callback state, opaque sessions, CSRF, rotation, logout and scoped Assistant list assertions. Identity still owns authorization and replay decisions. Activation requires accepted Java authorization, token, logout and delegation bindings, registered HTTPS callback and client, provisioned mTLS, and durable session, replay and audit acceptance. The 13 frontend tests, typecheck and lint passed. Production smoke confirmed that fixture mode stayed off and all six auth and conversation route/method combinations returned 503. Phase 11.5 has not started.


### First authenticated conversation checkpoint

Focused offline validation passed 32 Identity tests, 23 Assistant tests and 15 frontend tests. The Java checks used the recovered project-local Maven caches and ran sequentially. Servlet certificate and JDBC fixtures exercised the ingress; live connector and PostgreSQL acceptance remain pending.

The unbound Java Identity HTTP adapter reuses audited code exchange, refresh rotation, logout, administrative revocation, current session checks and scoped assertion issuance. Browser authorization requires a fresh credential proof and a trusted, CSRF-protected approval bound to the OAuth request. The BFF callback accepts Java's padded codes. The contract below is available for offline review. Shipped profiles still deny protected routes.

| Caller | Identity endpoint | Contract |
| --- | --- | --- |
| Browser | GET /oauth2/authorize | Code response, client, exact callback, scope, audience, state and S256 challenge. A trusted Identity login interaction approves the exact request. Success redirects with code, state and issuer. |
| BFF mTLS | POST /oauth2/token | Client Basic authentication and OAuth form for code/verifier/callback or refresh. Returns a bearer token pair and expires_in. |
| BFF mTLS | POST /api/v1/auth/session/current, /logout, /revoke | Bearer session token. Current takes operation; logout revokes its own session; revoke requires administrative permission and a subject/session form. |
| BFF mTLS | POST /api/v1/auth/assistant-assertions | Bearer session token, operation and resource form. Identity fixes actor and destination and audits issuance before returning the assertion. |
| Assistant mTLS | POST /api/v1/auth/assistant-assertions/current | Form with operation, client, subject, session and expiry from Assistant's verified assertion. Returns 204 only while Identity still permits the scoped session. |

Assistant reads client certificates from the direct servlet connector, validates its pinned CA trust and exact BFF service SAN, and binds the leaf fingerprint to the signed assertion. After signature, scope, resource and current authorization checks, Assistant claims replay and appends safe audit metadata in one PostgreSQL insert. The V4 migration is source only. The protected connector, trust and adapters remain unbound.

The offline browser login now serves labeled Identity-owned credential inputs from /oauth2/authorize. A one-use session interaction binds exact-origin CSRF and the registered request to an audited credential proof. Identity V5 adds failed-attempt and assertion-issuance audits, single-use BFF flow records and atomic session claims. Next.js encrypts payloads and uses Identity's mTLS browser-state endpoint. Identity owns the tables and database access. An ambiguous claim or refresh closes that session until expiry. Review retention, cleanup and restore behavior before activation.

The offline BFF covers conversation list/create and message history/append through the existing Assistant REST routes. Each call requests a new operation- and resource-bound grant. Writes require origin, CSRF and a stable idempotency key. The UI renders validated history and distinguishes expired sessions and service failures. The append route persists the user message. Wiring the existing Assistant generation service into a supported user turn and accepting the AI provider remain necessary for the first reply.

Remaining live gates include Identity browser connector and throttling/audit, exact registered HTTPS callback and confidential client, accepted BFF store and encryption key custody, workload mTLS and signing trust, PostgreSQL V5 and Assistant V4 grants, atomicity, rollback and restore, authenticated Assistant-to-AI HTTPS, Kafka and approved Groq. Production routes remain closed. The focused offline run passed 34 Identity, 23 Assistant and 17 frontend tests. Typecheck, lint and the production build passed. Loopback smoke confirmed six protected route/method combinations remained closed.

## Phase 12 Job application and professional networking assistance

Evaluate Naukri.com and LinkedIn. Use scheduled job discovery, job matching, truthful resume tailoring and application preparation to support user-approved applications. Add recruiter and relevant contact discovery, personalized connection invitation drafts and referral-request assistance. Track duplicate applications, submissions, invitations, referrals, responses and interviews. Report daily discoveries, activity and follow-ups.

Verify platform terms, authorized access methods and account consent before building any direct or desktop integration. Provide a review and manual submission path for applications, invitations and referral requests whenever automation is prohibited or permission is unverified. Use the existing service boundaries. Java owns scheduling, authorization, approvals and audit. Python supports matching and drafting. Before any approved external execution, validate platform permission, fresh Java authority, recorded approval, duplicate prevention and recovery after an uncertain outcome.

The HTTPS fixture/readiness commit `0ac63df222c12b3b19d08fb3a8c4253c55687053` was pushed and independently verified at `origin/main`. A fresh resource check returned no usable values from Windows performance counters or CIM, so the approved HTTPS profile was not started. Actual cross-runtime HTTPS remains pending.

Stage C adds an offline Assistant-side verifier for Identity's scoped BFF assertion. It pins RS256 keys and requires Identity issuer, Assistant audience, the `nextjs-bff` actor, exact operation and resource, client allowlist, BFF certificate thumbprint and an at-most-60-second lifetime. One-use assertion consumption and required audit are delegated to a fail-closed port. It does not use request headers as peer identity and is not wired into production ingress. Existing Identity delegation tests cover session revocation, permission loss, wrong route/audience, expiry, replay and missing trust. Java 21 `javac` compiled the verifier and focused test source against cached jars. Maven execution was blocked because the local Maven repository lacks the Spring Boot 4.2.0 parent POM and dependency resolution was unavailable; no new JUnit execution is claimed. Remaining work is a directly owned Assistant TLS peer adapter, route-specific controller scope/resource handoff and durable replay/audit acceptance. Health-only runtime behavior remains in force.

**Caller assertion validation update.** Maven Central resolved the missing Boot 4.2.0 parent and dependencies into the ignored Assistant `target/maven-repository`. The bounded offline full Assistant suite passed 37 tests (zero failures/errors/skips); `CallerAssertionVerifierTest` passed 2, and the controller, workflow, AI generation, JDBC/outbox and health-only regressions passed. The six foundation checks passed. Existing Identity tests cover revoked-session and permission-loss rejection; Identity sources were unchanged. The connector peer source and durable replay/audit implementation are still unbound, and production ingress remains disabled. A read-only Win32 pre-run sample reported 1,121 MiB available and 71% commit. It did not measure test peak memory or paging. Actual Java-to-Python HTTPS remains pending.

The route-level Assistant assertion handoff is now implemented: every controller operation supplies a fixed scope and the target conversation resource; create/list use the required signed request UUID. The directly owned Java TLS peer extraction and durable replay/audit adapter remain unimplemented and prevent production activation.
