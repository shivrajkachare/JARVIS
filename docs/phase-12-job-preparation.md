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

## Integration work

The next persistence slice needs Task-owned PostgreSQL uniqueness for postings, vacancies and applications, revision checks, and transactional audit. Test retry after acknowledgement loss, competing writers, audit rollback and recovery from uncertain manual outcomes. Add private draft storage, verified profile/evidence provenance, recipient ownership and disclosure checks, then protected Assistant coordination. The current model does not reconcile differently spelled employers or unrelated local requisition keys.

Use the existing REST boundary for bounded private preparation. Kafka remains the required asynchronous transport for future cross-service delivery. The current [topic catalog](kafka-event-contracts.md) allocates no job-platform topic. Review a concrete consumer, contract, transactional outbox, replay policy and least-privilege transport before enabling one. Keep resumes, draft bodies and contact details out of events.

Platform terms, permitted access, account consent, fresh Java authorization and approval, durable duplicate prevention and recovery require separate acceptance before any external execution. Contact discovery, outreach history, interview reminders, dashboard integration, isolated infrastructure and permanent-host validation remain open.

## Focused validation commands

On the temporary Windows development host, run sequentially in PowerShell from `D:\JARVIS` when the offline resource profile permits. The Python command uses the existing 3.12 virtual environment. The Java command uses the existing project-local Assistant dependency cache in Maven offline mode.

```powershell
Push-Location python-services/ai-intelligence
& '..\..\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe' -B -m unittest discover -s tests -p test_job_preparation.py -v
Pop-Location

$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
.\backend\mvnw.cmd -s backend/identity-security/target/identity-central-settings.xml -B -ntp -o `
  '-Dmaven.repo.local=D:/JARVIS/backend/assistant-conversation/target/maven-repository' `
  -f backend/task-automation/pom.xml '-DargLine=-Xms32m -Xmx128m' '-Dsurefire.timeout=60' `
  '-Dtest=JobOpportunitiesTest' test
```

After the pre-shortlist preview change, the focused Maven run used `-Dtest=JobOpportunitiesTest#previewBeforeShortlistingDoesNotReserveAnApplicationOrPermitApplicationReview+pythonContractRoundTripsAndReviewBindsCurrentRevisionBodyAndRecipient`.
