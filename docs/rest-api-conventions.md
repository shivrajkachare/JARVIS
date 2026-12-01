# REST API conventions

Phase 3.9 design and final review are complete. The conventions apply to the Java Spring Boot and Python FastAPI interfaces in the [service boundaries](service-boundaries.md). Paths and payloads below illustrate contracts. Service owners will finalize route inventories during implementation. Keep the [port and exposure rules](service-ports.md) and [data ownership](data-ownership.md). Kafka remains mandatory for asynchronous application workflows.

## HTTP and representations

| Area | Convention |
| --- | --- |
| Versioning | Use `/api/v1` for versioned application APIs, including internal REST where exposed. Version independently of service builds. Health and documentation routes sit outside the application version. |
| Resources | Use lowercase, plural nouns and kebab-case path segments, with an identifier for a specific resource. Use nesting for actual containment, such as conversation messages. Represent approvals, claims and operations as resources when they have distinct identity or state. Avoid routes for raw backend commands. |
| Methods | `GET` is read-only by contract and may be retried within its budget. `POST` creates resources or submits operations. `PUT` replaces the documented representation, `PATCH` applies an explicitly documented partial-update format, and `DELETE` removes the association or starts documented deletion. `PUT` and `DELETE` preserve their intended effect on replay. A `PATCH` is retryable only under its endpoint's declared replay contract. |
| JSON | Use `application/json` by default. Use lower camel case for properties and query names, opaque strings for identifiers and stable machine-readable values for enums. Return a resource directly or a collection object containing `items` and pagination metadata. |
| Dates | Emit RFC 3339 UTC timestamps with a `Z` suffix. Accept only offset-aware instants and normalize to UTC. For local schedules, carry a separate IANA timezone ID and local recurrence intent. Document DST overlap/gap handling before accepting local schedules. |
| Inputs and media | Declare required and optional fields in OpenAPI. Omission differs from explicit null. Null is allowed only where declared. Reject ambiguous JSON, type coercion that changes meaning and unknown mutation fields. Use `multipart/form-data` for documented audio uploads and explicit audio content types for download or synthesis. Reject unsupported formats. |
| Evolution | Add optional fields compatibly. Clients tolerate unfamiliar response fields and use documented fallbacks for extensible response enums. Do not change meaning, tighten existing inputs incompatibly or add mandatory fields silently. Use a new major API path for breaking changes and agree on a deprecation window. |

Use `200` for a successful representation, `201` with `Location` for a newly created resource, `202` for accepted work with an authorized status resource, and `204` when success has no response body. Use `400` for malformed syntax or missing mandatory request controls, `422` for well-formed input that violates field rules, `401` for missing or invalid authentication with the applicable `WWW-Authenticate` challenge, `403` for forbidden operations, and `404` for absent resources or a documented non-disclosure policy. Use `409` for conflicting business state, `412` for a failed HTTP precondition, `413` for oversized requests, `415` for unsupported input media, and `429` for rate limits. A service can return `503` for temporary unavailability. A component acting as an intermediary can return `502` for an invalid upstream response or `504` for an upstream timeout. [HTTP semantics](https://www.rfc-editor.org/rfc/rfc9110.html) · [RFC 3339 timestamps](https://www.rfc-editor.org/rfc/rfc3339.html) · [Additional HTTP status codes](https://www.rfc-editor.org/rfc/rfc6585.html)

## Validation, errors and correlation

Validate syntax, content type, shape, scalar constraints, size and business rules at the receiving service. Treat user input, transcripts, provider responses and Kafka payloads as untrusted. Normalize only as the contract allows. Reject unauthorized object references before returning protected details. Use RFC 9457 `application/problem+json` for API errors. The HTTP status and body `status` agree. Use stable problem types and business `code` values. Supply a short safe `detail`, optional opaque `instance`, and `requestId`. Validation may include `errors` with a JSON Pointer `pointer`, stable field `code`, and safe `message`. Do not echo rejected values, secrets, stack traces, SQL, provider bodies or internal URLs. [RFC 9457 Problem Details](https://www.rfc-editor.org/rfc/rfc9457.html)

Example `422 Unprocessable Content`, `Content-Type: application/problem+json`:

```json
{
  "type": "urn:jarvis:problem:validation-failed",
  "title": "Request validation failed",
  "status": 422,
  "code": "VALIDATION_FAILED",
  "detail": "One or more fields are invalid.",
  "requestId": "req_example_02",
  "errors": [
    {"pointer": "/text", "code": "REQUIRED", "message": "Text is required."}
  ]
}
```

Generate a bounded opaque `X-Request-Id` per receiving request and return it in the response, including on error. Propagate a distinct validated or generated `X-Correlation-Id` across the workflow. At a public ingress, reject malformed IDs or replace them with server-generated values. Correlation IDs are observability inputs, never identity. Keep operation, attempt and idempotency identities separate. Log allowlisted metadata and correlate internal diagnostics without exposing them to callers.

Spring Boot should use centralized Problem Details handling for controller, validation and security-filter failures. FastAPI should map request validation and HTTP exceptions to the same media type and fields through exception handlers. Override framework defaults where they diverge, including malformed JSON classification and raw validation error payloads. Serialize identical UTC representations and JSON aliases in both stacks. [Spring Framework error responses](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-rest-exceptions.html) · [FastAPI error handlers](https://fastapi.tiangolo.com/tutorial/handling-errors/)

## Identity and authorization

- Identity and Security authenticates users and owns platform permission policy. Each receiving service verifies the caller, intended audience, scope and unexpired authentication context, and checks resource access or ownership. For on-behalf-of calls, authenticate the calling service and propagate a verifiable actor context. Never trust forwarded identity headers or user IDs supplied in a body. Workers acting without a live user session use service identity and a separately validated action reference.
- Internal REST requires service authentication even on loopback. Java owns sensitive-action permission and approval decisions. Python enforces scoped access and validates Java grants as required. Expired authentication returns `401` and requires fresh authentication. Lack of permissions returns `403` or the documented `404` concealment response.
- Browsers use the same-origin Next.js entry point. Server-side code forwards only approved operations and does not expose internal URLs or credentials. Apply CSRF protection to cookie-authenticated mutations. Receiving Java services enforce authorization regardless of checks in the web tier. Future Android uses an approved authenticated HTTPS client entry point. Internal Python, broker and database listeners stay internal.
- Phase 3.12 selects token or session formats, actor delegation, transport authentication and TLS, credential storage and rotation, expiration and refresh policy, replay defenses and trust distribution. This design makes no assumption that a specific token format or provider is available.

## Reliability and load controls

- Every network call has a finite connection timeout and total request deadline, with bounded response size. Configure budgets per operation, propagate remaining time and give downstream calls a shorter budget than their caller. Treat a lost response as an unknown outcome. Return an approved operation reference when work is durable or advise the caller to recover the status through the same documented idempotency contract.
- Retry safe reads, explicitly idempotent requests and mutations with a supported replay key only when the failure is transient. Bound attempts and elapsed time. Use backoff and jitter and honor `Retry-After` when supplied. Do not retry validation, authorization or conflict responses automatically. Do not retry non-idempotent operations after an ambiguous outcome without a documented replay or reconciliation path.
- Declare `Idempotency-Key` support on selected mutations such as turn submission and task creation. Use one opaque client-generated key per intended operation and reuse it for retries. Scope it by authenticated principal, including the calling service and the verified actor for delegated calls, tenant where applicable, method and target operation. Persist a fingerprint of the contract-defined request semantics, including relevant inputs and preconditions, alongside acceptance or result in the owner's transaction. A different fingerprint under the same key and scope returns `409`. Collapse concurrent matching requests into one operation. An in-progress duplicate can return the same authorized status resource without dispatching work again. Reauthorize replay before returning any stored result. Define key retention and allowed retry windows per contract. An expired key does not prove the original action failed. Stable operation and attempt identities protect replay beyond request-key retention. Request idempotency does not guarantee exactly-once external execution.
- Use opaque cursors bound to the authorized scope and filter/sort settings, a stable sort order and identifier tie-breaker, documented filters, and capped page size. Return `nextCursor` when more results are available. A cursor never proves access. Use a strong `ETag` and `If-Match` for concurrent updates on versioned resources, with `428` if required and absent and `412` if stale. Approval and claim transitions also enforce their own transactional business preconditions.
- Return `202` only after work is durably accepted by its owner. Use `Location` for an access-controlled operation status resource, with outcome and any safe result reference. Long-running work can report queued, running, completed, failed or reconciliation-required states. A service unable to accept work returns an appropriate error. Do not imply success from an upstream acknowledgement. Cancellation semantics depend on whether an external effect has begun.
- Apply per-actor and per-service concurrency or rate limits, bounded upload and body size, and decoded media limits. Reject early with `413` or `429` where applicable, and include `Retry-After` when a retry time is known. Keep provider failure, queue saturation and requested limits observable without leaking internals. Exact quotas, deadlines and measured limits are deferred.

## Sensitive-action protocol

1. The authenticated user submits a task proposal directly or chooses an AI suggestion. Java Task validates the actor and resource with Identity, owns the task record and decides which approvals are required. AI-generated suggestions do not create execution authority.
2. The user submits approval or rejection. Task independently checks approver permissions and the current task revision. Bind approval to the actor, target, action, allowed arguments, user or desktop session when applicable, and expiry. Amendments require reapproval. Rejection, expiry and revocation deny new claims.
3. Task publishes eligible work asynchronously. Desktop authenticates outbound to Task and claims the specific attempt before side effects. Task checks fresh permissions and the current approval and atomically grants at most one live claim for the eligible attempt against the owned state. Replays must not mint a second claim or extend expiry. An expired or revoked claim cannot be used to begin the action. Desktop validates the grant, local allowlist, target and session, and records the attempt in its durable local journal before execution. No inbound Desktop HTTP listener is needed.
4. Desktop reports the correlated outcome through Kafka. Task reconciles the attempt and exposes status via its authorized REST interface. An ambiguous effect enters reconciliation and blocks automatic replay or issuance of a replacement attempt until the outcome is resolved. Claim expiry alone does not prove the effect did not occur. Cancellation after the OS or external platform starts an effect is best effort.
5. Receiving a Kafka event or a successful HTTP response is insufficient to authorize execution. The valid Java-issued claim, current scope and local checks are required. Phase 3.10 specifies dispatch/result contracts, identity fields, ordering and replay behavior. Phase 3.12 specifies service and user identity, approval freshness, claim integrity, revocation, expiry and the pre-effect validation window. Phase 3.11 specifies retry and reconciliation policy.

## Representative interactions

| Owner | Illustrative REST interaction | Scope or result |
| --- | --- | --- |
| Identity and Security | `GET /api/v1/users/me` | Profile authorized for the authenticated user. Service-only policy decisions are separately scoped. |
| Assistant and Conversation | `POST /api/v1/conversations/{conversationId}/messages` | Checks conversation access and accepts a text turn. |
| Task and Automation | `POST /api/v1/tasks`, `POST /api/v1/tasks/{taskId}/approval-decisions` | Creates a proposal or records an authorized approval or rejection. Acceptance does not execute it. |
| AI Intelligence | `POST /api/v1/retrieval-requests`, `POST /api/v1/generation-requests` | Internal calls from Assistant with approved context. Assistant rechecks current memory-source authorization before generation or disclosure. |
| Voice Processing | `POST /api/v1/transcriptions`, `POST /api/v1/syntheses` | Internal audio multipart upload or text input, returning recognized text or documented audio. |
| Desktop Automation | Outbound `POST /api/v1/execution-attempts/{attemptId}/claims` to Task | Task validates and issues the scoped claim. Desktop publishes outcomes over Kafka. Status reads go to Task. |

### Text turn

An illustrative request body for `POST /api/v1/conversations/con_example/messages` uses `Content-Type: application/json` and `Idempotency-Key: turn-example-01`:

```json
{"text":"Summarize my notes."}
```

If the owner durably accepts the turn for asynchronous processing, it returns `202 Accepted`, `Location: /api/v1/operations/op_example_01` and a body such as:

```json
{"id":"op_example_01","status":"queued","acceptedAt":"2026-12-01T17:00:00Z"}
```

Assistant persists accepted turns and owns any operation status. It may handle generation synchronously with a bounded AI call under a documented synchronous contract. Committed conversation changes still publish to Kafka for asynchronous derivation.

### Voice turn

Next.js sends the user's bounded media request to Assistant. Assistant calls Voice for transcription and applies the standard text-turn checks and persistence. It then sends the approved response text to Voice for synthesis. If media processing fails after text is committed, the user can still read it. Raw audio stays off Kafka.

### Approved automation

The authorized user submits a task, then separately approves the specific action. Task publishes eligible work. Desktop claims the attempt through Task REST and reports its result via Kafka. The client reads the authorized task state. If Task denies the claim, Desktop takes no action. If the effect is uncertain after the claim, the task status exposes reconciliation rather than asking the user or worker to repeat the mutation blindly.

## Health, OpenAPI and contract validation

- Use local internal `GET /health/live` for process liveness with no downstream probes, and `GET /health/ready` for whether the service can accept its declared workload. Return minimal bodies with `200` or `503`. Use bounded or cached readiness checks for required dependencies. Optional failure, such as Voice for the text workflow, does not fail unrelated readiness. Avoid dependency cycles, raw connection details and public health pages. Desktop uses its worker supervision and internal operational state without a default HTTP listener.
- Maintain a service-owned OpenAPI 3.1 contract with operation IDs, request and response examples, media types, permissions, limits, idempotent mutation behavior and Problem Details definitions. Validate the chosen Java and Python tooling before pinning it. Enable interactive Swagger UI only for approved local development. Keep it disabled or restricted in other environments and use synthetic examples without credentials. [OpenAPI 3.1 specification](https://spec.openapis.org/oas/v3.1.0.html)
- Validate the OpenAPI document and compare generated or observed routes with the reviewed contract. Run the same positive and negative JSON fixtures against Java and Python HTTP boundaries. Check field naming, UTC serialization, status and media types, unknown fields, malformed JSON, authentication and scope denial, size limits, preconditions, cursor isolation, and Problem Details parity. Test interrupted responses, duplicates, claim races, expiry, revocation and unknown effects against disposable resources. End-to-end tests must include real service interactions and Kafka before claiming runtime compatibility.

The design review found no new synchronous dependency cycle or ownership change. Remaining decisions include concrete routes and contracts, version/deprecation windows, budgets, audio transport, provider constraints, and the Phase 3.10 through 3.12 details above. No APIs or runtime contract tests were implemented in Phase 3.9.
