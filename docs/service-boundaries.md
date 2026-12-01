# Service boundaries and naming

Phase 3.6 service boundary and naming design is complete. It refines the six deployable services in [architecture overview v0.3](architecture-overview.md). The directory names are proposed deployment roots. The names, logical interfaces and ownership below guide the foundation work.

## Service boundary matrix

| Canonical name and ID | Repository directory | Technology | Primary responsibility | Owned information | Explicit exclusions |
| --- | --- | --- | --- | --- | --- |
| Identity and Security Service, `identity-security` | `backend/identity-security/` | Java 21, Spring Boot | Authenticate users and decide platform permissions | User identity, credential verifiers, sessions, roles, access policies and identity/security audit records | Conversation content, task-specific approvals, execution and AI |
| Assistant and Conversation Service, `assistant-conversation` | `backend/assistant-conversation/` | Java 21, Spring Boot | Own user-facing assistant orchestration and conversation history | Conversation and message records, participant and access scope, source revisions, turn state and user-facing responses | Model/provider implementation, embeddings, raw audio processing, scheduling and sensitive-action approval |
| Task and Automation Service, `task-automation` | `backend/task-automation/` | Java 21, Spring Boot | Own tasks, schedules, approvals and execution control | Tasks and schedules, scoped approval decisions, action instances, execution state, integration references and execution audit records | Identity policy ownership, OS input primitives, conversation history and autonomous AI decisions |
| AI Intelligence Service, `ai-intelligence` | `python-services/ai-intelligence/` | Python 3.12 | Generate and retrieve AI context and responses | Derived memory, embeddings, retrieval metadata, source references and projection progress | Canonical conversations, user authorization, scheduling, approvals and tool execution |
| Voice Processing Service, `voice-processing` | `python-services/voice-processing/` | Python 3.12, Whisper, Piper | Convert between audio and text | Short-lived audio work, transcript and synthesis artifacts, media-processing status | Conversation persistence, LLM orchestration, identity policy, desktop capture and business commands |
| Desktop Automation Service, `desktop-automation` | `python-services/desktop-automation/` | Python 3.12, Windows desktop adapters | Execute narrowly scoped desktop actions authorized by Java | Local operation state and deduplication markers, execution results and short-lived artifacts | Policy decisions, approvals, scheduling, unrestricted command execution and canonical audit records |

Each service reads and writes only its owned database data. A shared PostgreSQL instance in development can host separate ownership boundaries and credentials. Use an owner's REST interface or Kafka events for cross-service information. A consumer projection is separately owned, purpose-limited and recoverable from authorized inputs. Canonical records and derived copies have separate retention responsibilities. Kafka is mandatory from the first application implementation and uses KRaft. It transports workflow events and does not replace PostgreSQL or grant authority to act.

## Service responsibilities

### Identity and Security Service

- **Capabilities and data** — Manage user authentication, sessions, roles and policy changes. Own identity and security audit records. Provide the actor and policy decision other services need to enforce resource-specific access.
- **Dependencies and REST** — No synchronous dependency on another JARVIS service. Java business services use its identity and permission decisions. Applications authenticate through its approved interface.
- **Kafka** — Publish security-state changes where consumers need to invalidate security-related projections. Credentials, tokens and credential verifiers stay out of events. Authorization must follow the freshness rules for the operation.
- **Security and failure isolation** — Limit privileged policy mutations and record their actor and outcome. If a required decision cannot be obtained, deny or defer it. The task service owns whether an approved action may execute.
- **Delivery** — MVP is authentication and permission decisions for the first assistant and task workflows. Future scope includes additional authentication methods and richer policy administration. Use modest database connection limits and bounded authorization calls.

### Assistant and Conversation Service

- **Capabilities and data** — Validate conversation access, record accepted turns and assistant responses, track turn outcomes, and coordinate retrieval, generation and optional voice. Own canonical conversation text, including transcripts committed as messages.
- **Dependencies and REST** — Use Identity for permission decisions, AI for bounded retrieval and generation, and Voice for media processing when selected. If the user explicitly requests an action, submit a task proposal to Task. Return its task reference without holding the turn open for task execution.
- **Kafka** — Publish committed conversation changes for asynchronous memory processing. Carry only data necessary for that purpose, with source scope and revision. Any asynchronous turn completion returns through the owner.
- **Security and failure isolation** — Check actor, conversation, and source scope before disclosing or forwarding context. Treat model output and transcripts as untrusted input. Preserve the accepted user message on AI failure and expose a retryable turn outcome. Text remains available during voice failure.
- **Delivery** — MVP is an authorized text conversation, persisted turns, bounded AI REST calls and a conversation-change event consumed in the first integrated application slice. Voice coordination and richer conversation controls follow. Bound context, concurrent turns and downstream request time.

### Task and Automation Service

- **Capabilities and data** — Create tasks, schedule runs, evaluate workflow rules, obtain user approval where required, dispatch actions, and reconcile results. Own the approval and execution audit trail.
- **Dependencies and REST** — Use Identity for current permissions. Accept task requests and approval decisions from authorized Java consumers or user interfaces. Provide an authoritative execution-claim decision to authenticated Desktop workers. The scheduler never waits synchronously on a worker.
- **Kafka** — Publish eligible execution work and task-state changes. Consume execution results and correlate them to the task and attempt. Use durable dispatch and idempotent processing so retries do not dispatch a second effective action.
- **Security and failure isolation** — Bind approval to the specific actor, action, target, permitted arguments and time window. Re-evaluate permissions, approval, revocation and execution state before granting a claim. If the scheduler, authorization service, broker or worker is unavailable, keep the task pending or surface a failure. Reconcile uncertain effects before retrying.
- **Delivery** — MVP is persisted tasks, one bounded scheduled workflow, explicit approval and audit, and Kafka dispatch/result handling for a restricted action. Later scope includes richer recurrence and integrations. Use bounded scheduling batches, polling and in-flight execution limits.

### AI Intelligence Service

- **Capabilities and data** — Own Groq integration, prompt construction, response generation and semantic retrieval. Derive embeddings and memory projections with source and revision provenance. Own the projection independently of canonical messages.
- **Dependencies and REST** — Accept retrieval and generation requests from Assistant with authenticated service identity and authorized scope. Use Groq as primary provider. No synchronous callback to Assistant for context. Assistant supplies the approved context for generation. Ollama remains optional pending feasibility.
- **Kafka** — Consume authorized conversation changes for derivation and consume source revocations or deletions for invalidation. Process changes idempotently and prevent older revisions from reviving invalidated data.
- **Security and failure isolation** — Scope retrieval by user and source. Treat conversations, retrieved content and model output as untrusted. Return action proposals as data. AI never authorizes, claims or executes a sensitive action. Bound provider deadlines and request size. An unavailable projection can degrade to an authorized answer without memory.
- **Delivery** — MVP is bounded cloud generation and a minimal permission-aware memory projection and retrieval slice when feasible. Qualify pgvector on the target before enabling vector-backed retrieval. Later add richer RAG, agent reasoning, evaluation and document/image intelligence. Keep workers few, batch embedding work, and avoid loading local models by default.

### Voice Processing Service

- **Capabilities and data** — Validate and decode audio, transcribe through Whisper, and synthesize through Piper. Own short-lived audio artifacts and processing state. Assistant owns accepted transcript and response text as messages.
- **Dependencies and REST** — Assistant sends scoped transcription and synthesis work and receives text or audio. Voice has no synchronous dependency on Assistant or AI. Clients can capture or play audio while Assistant coordinates application access and turns. Audio transport and model selection remain open.
- **Kafka** — Report asynchronous processing completion or failure when that mode is needed. Carry a scoped reference and status and keep raw audio off Kafka.
- **Security and failure isolation** — Validate media type, duration and size, limit who can read temporary artifacts, and expire them. A transcript proceeds through the same Java authorization and business checks as typed text. Drop back to text if audio fails.
- **Delivery** — MVP is push-to-talk transcription and response synthesis on demand. Wake-word detection and streaming are future capabilities. Load models only when needed, limit parallel jobs, and benchmark model size and peak RAM first.

### Desktop Automation Service

- **Capabilities and data** — Perform a small allowlist of typed desktop actions in the intended Windows user session. Maintain per-operation deduplication and temporary results. Own OS adapter behavior and session safety. AI owns generalized OCR and reasoning. Desktop owns capture and applying screen observations to a pre-authorized action.
- **Dependencies and REST** — Obtain a current scoped execution claim from Task before side effects. Accept only work from authenticated infrastructure. No synchronous dependency on AI, Assistant or Voice.
- **Kafka** — Consume eligible execution work and publish attempt outcomes, including refusal or uncertain result. A delivered event is a work notification. A result supports Java audit and reconciliation.
- **Security and failure isolation** — Check the granted action against the local allowlist, exact target and active session. Reject missing, expired or replayed claims. Honor a local emergency stop. Keep screenshots and sensitive artifacts scoped. If claim validation or the session fails, perform no action. After an uncertain side effect, report it and block automatic replay.
- **Delivery** — MVP is one bounded, testable desktop action with approval, claim, deduplication and audit evidence. Later capabilities may include controlled keyboard, mouse, file and application interactions. Run on demand, serialize foreground actions per session, and keep browser automation or screen capture unloaded when idle.

## Interaction model

Synchronous call directions are **Assistant to Identity, AI, Voice or Task**, **Task to Identity**, and **Desktop to Task**. Identity, AI and Voice have no synchronous calls to another JARVIS service. The REST graph has no cycles. Task publishes desktop work rather than calling Desktop synchronously. Desktop can claim work later, and Task consumes outcomes without waiting for Desktop inside the claim request. Event feedback around a workflow is deliberately asynchronous and handlers can start independently of their consumers.

### Text conversation

1. The client sends a turn to Assistant over REST. Assistant verifies identity and conversation access and persists the accepted message.
2. Assistant obtains scoped context if needed, calls AI over REST and records the response or an explicit failed turn. AI uses Groq for generation.
3. Assistant publishes a committed conversation change through Kafka for incremental memory processing. The response does not wait for embedding work. AI action suggestions are proposals. If the user requests an action, Assistant submits it through the Java task path.

### Voice conversation

1. The authenticated client captures audio. Assistant coordinates a bounded transcription request to Voice, which returns recognized text.
2. Assistant treats the transcript as a text turn and follows the same persistence, AI and safety path.
3. Assistant sends the authorized response text to Voice for Piper synthesis and returns audio or a scoped audio reference. If voice processing fails, retain the text path and any response already committed. Kafka can carry asynchronous media work status.

### Scheduled task execution

1. Task persists the schedule. At the due time it establishes one logical run and evaluates authorization and approval requirements using current information.
2. Task dispatches eligible work via Kafka. For desktop work the worker claims the attempt before execution. A missing approval leaves the run pending.
3. Task consumes the correlated result and updates its execution state and audit trail. Duplicate deliveries use the same operation identity. Unknown external effects require reconciliation before another attempt.

### Sensitive desktop automation

1. A user requests an action directly or chooses to submit an AI suggestion. Task validates permissions with Identity and obtains explicit approval for the specific target, allowed arguments and expiry.
2. Task records the decision and publishes eligible work. Desktop authenticates to Task and requests the execution claim against the actual queued action. Task checks revocation, expiry and deduplication before granting it.
3. Desktop checks its local allowlist and session and performs only the granted action. It sends the outcome by Kafka and Task maintains the canonical audit. If Task is unreachable or approval is withdrawn before the claim, execution is denied. Once an OS side effect begins, cancellation is best effort and the outcome may require reconciliation.

### AI memory retrieval

1. Assistant publishes a committed conversation change with permitted source scope and revision. AI maintains the derived projection in its own storage, with provenance and invalidation.
2. For a turn, Assistant requests candidates from AI using authorized scope. AI restricts the search and returns source references and relevant candidates.
3. Assistant verifies that the returned source references and revisions are still accessible before selecting any excerpts for the user or for a provider-bound generation call. It omits stale, revoked or unverifiable candidates. AI never reads Assistant's database. Source deletion and revocation flow through Kafka to the projection and also take effect at the authoritative access check.

## Resource and failure review

The permanent HP i3-7020U has 2 cores, 4 threads and 8 GB nominal RAM. Target runtime compatibility and workload capacity require measurement. Use workflow profiles and one Kafka broker in KRaft mode with PostgreSQL for integration where needed. Keep the authenticated text slice to Identity, Assistant and AI. Add Voice for audio and run task workflows with Identity, Task and Desktop when a desktop action is required. Leave idle workers and local models unloaded. Narrow isolated component tests can substitute their dependencies. Integrated application tests exercise real Kafka and the participating services.

Keep connection pools, queue workers and JVM heaps bounded. Measure idle and peak available RAM, CPU, paging, startup and representative latency on the permanent laptop before expanding profiles. Groq reduces local inference load. Whisper, Piper and optional Ollama need independent assessment. A single development broker does not provide redundancy.

Review outcomes and open questions:

- **Conflicting authority and data ownership** — Identity owns policy, Task owns action decisions and execution audit, Assistant owns canonical messages, and AI owns derived memory. Python enforces scoped execution boundaries. A shared PostgreSQL server still requires service-specific roles and later schema design.
- **Dependency cycles** — The synchronous graph is acyclic. Publish/consume feedback uses stable operation identities and bounded recovery. Define durable publish, retry, deduplication, ordering, and reconciliation semantics in the Kafka and error-handling milestones.
- **Stale access and provider disclosure** — Validate source revisions before reusing memory and authorize context before sending it to Groq. Resolve transport authentication, permission freshness, secret handling, retention and deletion behavior before enabling sensitive data.
- **Approval timing and desktop effects** — Define claim expiry, revocation behavior and treatment of ambiguous side effects before restricted execution. An external desktop operation and a database update cannot be assumed atomic.
- **Development complexity** — Keep the six deployment boundaries, one development database instance and workflow-specific startup profiles. Keep separate memory and gateway deployments outside this baseline. Confirm audio transport, model footprint, pgvector feasibility and license/cost constraints before committing to those integrations.
- **Deferred milestone details** — Phase 3.7 covers port allocation, 3.8 covers database ownership, schemas and role grants, 3.9 covers REST conventions, 3.10 covers Kafka contracts, and 3.11 covers error handling and recovery. Phase 3.12 covers service authentication, approval and configuration controls. Phase 3.15 covers measured runtime profiles. Phase 3.5 isolated live lifecycle acceptance also remains pending.
