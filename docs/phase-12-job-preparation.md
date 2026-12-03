# Phase 12 offline job preparation

Task and Automation owns the opportunity ledger, application reservations, tracking and review requests. AI Intelligence compares a listing with a private, verified profile and prepares review text. The current entry points operate on synthetic data inside the two existing services. Assistant and Conversation remains the future user-facing coordinator. The Phase 12 requirements are in the [implementation roadmap](implementation-acceptance-roadmap.md#phase-12-job-application-and-professional-networking-assistance).

## Manual intake and tracking

`JobOpportunities.intake` takes a Java-authorized owner and a `JobListingProvider.Manual` listing. Its source can be manual, LinkedIn or Naukri. The separate external provider implementations always reject discovery. Intake accepts an opaque source ID, employer, requisition key, title and up to 40 distinct required skills. A human must supply a stable employer and requisition key, including a consistent local key when a posting omits one.

Within one owner, source and source ID identify a posting. Normalized employer and requisition identify the vacancy across postings. A second source with matching title and skills links to the existing opportunity. A reused source ID or conflicting details require manual reconciliation. Source IDs are case sensitive. Employer and requisition comparisons ignore case. Similar titles alone cannot establish that two openings are the same.

An owner can preview a match before shortlisting. Moving a shortlisted opportunity to preparing reserves its single application ID. Each later tracking command supplies the expected revision. The owner can record a manual submission, an uncertain submission or closure. An uncertain submission can move only to applied or closed after the owner checks the outcome. Applied opportunities can advance to interview or closure. Closed records retain their application ID. The in-memory ledger serializes mutations and records owner, opportunity, revision, operation, state and time. It is suitable for a single offline process.

## Matching and drafts

`JobOpportunities.prepare` builds the v1 request. `prepare_job_draft` receives that request, a separately verified owner and an injected private profile reader. The reader supplies an owner-bound profile version and a reference for each confirmed skill. Matching uses exact normalized skill names. The response pairs each matched skill with its evidence ID and lists every missing requirement. Empty requirements produce empty coverage. Draft text includes only matching candidate skills. A missing profile or mismatched owner fails closed.

The request identifies the opportunity and revision, profile, kind, employer, title and sorted requirements. A recruiter message or referral request also requires an opaque recipient ID. The response echoes the request and adds the profile version, evidence, gaps and draft text. Both language tests consume the [synthetic v1 example](../backend/task-automation/src/test/resources/jobs/preparation-v1.json). The deterministic templates require no model or network call.

`requestReview` compares the result with the original Java request and the current opportunity. An application review requires its reservation. Java creates a pending Task that binds the exact text, recipient, profile version, evidence and opportunity revision by digest. The existing Task authority owns the decision and audit. A person reviews the text and submits manually outside JARVIS. Recording the outcome is a separate Java operation.

## Reporting and scheduling

`summary` counts unique discoveries and stage entries for an owner and calendar date in the requested time zone. Repeated intake and linked postings do not add discoveries. Later transitions preserve earlier daily counts. `scheduleDailySummary` creates the internal summary Task and a daily schedule through the existing Java services. The idempotency key permits retry if schedule storage fails after Task creation. Dispatch requires fresh authority and a current approved revision. This batch ships no dispatcher.

## Durable Task management

`DurableJobs` accepts the same manual listing and stage transitions through an explicitly constructed `JobStore`. Its JDBC implementation uses the Task data source and the existing bounded READ COMMITTED transaction template. Task migration V4 adds owner-scoped vacancy and posting keys, one application reservation per vacancy, append-only revisions, private draft snapshots and command receipts. Grant the application role SELECT and INSERT on these tables. Keep grants, retention and deletion under separately reviewed operational control. The model relies on a stable employer and requisition across postings.

Each write takes a transaction-scoped owner advisory lock before reading the receipt. This also serializes competing first inserts for an owner with no existing rows. Lock-key collisions serialize additional owners; all queries and constraints still use full IDs. In the same transaction, Task checks the expected revision, writes the business change and inserts the required audit receipt. Reuse the original idempotency key and identical command after a lost acknowledgement. A conflicting payload fails. A replay returns its historical revision after a fresh authorization check. Application IDs and canonical job identities survive service restart through the database.

An uncertain submission stays held. The owner must record a confirmation reference to resolve it as applied or closed. Tracking records responses, dated interviews and follow-ups, including which follow-up was completed. A unique completion reference prevents double counting. Daily reports count immutable activity by stage in the requested local date's half-open time interval. Due times are separate from the date an activity was recorded.

## Java–Python preparation v2

The proposed private synchronous REST operation is `POST /internal/v2/jobs/prepare`. No route, network client or runtime binding ships with this batch. The request wraps the v1 context and adds a distinct list of preferred skills and an optional experience minimum in months. Java reconstructs the request from the current authorized opportunity. The trusted Python reader supplies the current owner-scoped profile version, confirmed skills, and optional non-overlapping verified experience in months with its evidence reference. A missing experience reference cannot support a duration claim. A role-specific experience requirement needs appropriately scoped verified evidence before use.

The response separates matched and unverified required/preferred skills. Experience is classified as not requested, missing evidence, below the minimum or meeting the minimum. Each resume suggestion identifies a skill to highlight and its evidence ID. Human review can use the referenced material to select a truthful resume bullet. Review drafts do not infer achievements, employment history or a relationship with the recipient. Both runtimes consume the [shared v2 example](../backend/task-automation/src/test/resources/jobs/preparation-v2.json).

Java's offline response reader accepts up to 64 KiB, rejects duplicate or missing properties, unsupported fields, trailing JSON and coerced values, and compares the echoed request with the current authorized context. Java stores an immutable snapshot and binds the request, evidence, recipient, text and opportunity revision to a digest. An authorized reviewer can retrieve that snapshot by receipt. A fresh Java check of the current revision and stored digest precedes creation of a pending review Task. A review receipt carries no external execution permission. Accept authenticated mTLS, fresh owner authority, privately verified profile and recipient ownership, evidence disclosure, database privileges and retention before enabling this flow.

## Messaging and n8n boundary

Use the existing REST boundary for bounded private preparation. Kafka remains the required asynchronous transport for future cross-service delivery. The current [topic catalog](kafka-event-contracts.md) allocates no job-platform topic. Review a concrete consumer, contract, transactional outbox, replay policy and least-privilege transport before enabling one. Keep resumes, draft bodies and contact details out of events.

n8n is a future optional workflow client within the existing architecture. Task owns the schedule, opportunity, idempotency key, approvals, result reconciliation and audit. Assistant owns user-facing coordination. AI Intelligence prepares evidence-backed material. A first eligible n8n workflow could request an already authorized daily summary using opaque run and report references. Task would resolve those references, verify service identity and delegated owner scope, deduplicate the run and audit the outcome. Polling or retry after a timeout must reuse the same run key. A workspace operator must reconcile an uncertain external outcome before any retry that could repeat an effect.

Before activation, review n8n deployment, licensing, updates and resource use on the target host. Provision private ingress, scoped workload credentials, secret storage, egress restrictions, allowed workflows and redacted execution history. Validate revocation, replay, audit failure and recovery. Keep n8n outside Task tables, broker credentials, platform sessions, approval decisions and submission permissions. Platform terms, permitted access, account consent and approval for each external effect require separate acceptance. No n8n installation or workflow export is part of this checkpoint.

## Jobs fixture and browser check

In PowerShell from `D:\JARVIS\frontend`, use the existing development dependencies and run:

```powershell
$env:JARVIS_FRONTEND_MODE = 'fixture'
npm.cmd run dev
```

Open the loopback address printed by Next.js and select **Jobs**. Expect the fixture label and a sample Platform Engineer listing. Add a fictional employer, role and requisition, inspect required and preferred skill evidence, and expand the three draft types. Shortlist the opportunity, reserve its application, record an uncertain submission, then confirm its manual outcome. Record a response, a future interview and a follow-up, and mark the follow-up complete. Check the local-day summary, switch to another workspace section and back, then reload. Navigation should retain the fixture and reload should reset it. Check the tab bar and manual entry form at narrow width. Stop the server with Ctrl+C. In disabled or backend mode the Jobs tab should show its protected-service notice.

PostgreSQL migration, grants, crash/restart, real concurrent clients and backup/restore remain live gates. Authenticated preparation, Kafka, platform permission, external notification delivery, contact discovery, and permanent-host validation remain open.

## Focused validation commands

Run sequentially in PowerShell from `D:\JARVIS` when the offline resource profile permits. The Java command uses the existing project-local Assistant dependency cache in Maven offline mode and one bounded JVM. The Python command uses the existing 3.12 virtual environment.

```powershell
$env:MAVEN_OPTS = '-Xms32m -Xmx160m -XX:+UseSerialGC'
.\backend\mvnw.cmd -s backend/identity-security/target/identity-central-settings.xml -B -ntp -o `
  '-Dmaven.repo.local=D:/JARVIS/backend/assistant-conversation/target/maven-repository' `
  -f backend/task-automation/pom.xml '-DforkCount=0' '-Dtest=DurableJobsTest,JdbcJobStoreTest' test

Push-Location python-services/ai-intelligence
& '..\..\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe' -B -m unittest discover -s tests -p test_job_matching.py -v
Pop-Location

Push-Location frontend
node --test tests/jobs-fixture.test.mjs
$env:NODE_OPTIONS = '--max-old-space-size=256'
.\node_modules\.bin\tsc.cmd --noEmit --incremental false
.\node_modules\.bin\eslint.cmd src/app/page.tsx src/components/workspace-navigation.tsx src/components/jobs-preview.tsx src/lib/jobs-fixture.ts tests/jobs-fixture.test.mjs
Pop-Location
```

The wire-reader follow-up used the same Maven invocation with `-Dtest=DurableJobsTest#sharedPythonResultBindsExactContextSnapshotAndPendingReview+wireResponseRefusesCoercionExtraFieldsDuplicatesAndOversizedBodies`. The domain tests inject a transactional fixture shared by separate service instances. The JDBC tests exercise statement ordering, required audit and exception handling with a recording JDBC adapter. PostgreSQL engine behavior requires isolated live acceptance.

## Interrupted enhancement continuation

The role ranking and daily workflow source is offline and unbound. Related Java roles have configurable priorities. Role mode selects related titles even with no evidence of required skills; combined and skill modes may include other titles with verified matches. The manual ledger remains reviewable regardless of ranking. The Jobs fixture ranks all manually entered listings and does not filter them out. The Naukri profile fixture uses fictional fixed employment and skill evidence, counts overlapping inclusive calendar days once, compares previous and proposed wording, deduplicates by preparation date and requires sample approval before recording manual completion. The time setting is a preview only, not a background schedule. No platform traffic occurs. The Java profile ledger is process-local; durable profile history, evidence ownership, atomic approval/completion and runtime schedule dispatch remain acceptance prerequisites. The new test sources cover Python role/wording selection, Java experience arithmetic and frontend state transitions. Live PostgreSQL, Kafka, private REST, and authorized platform integration remain disabled.
