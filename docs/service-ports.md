# Service port allocation

Phase 3.7 design and final review are complete. The allocations below apply to same-host Windows development and follow the [service boundaries](service-boundaries.md). The application services have no implemented listeners yet. The runtime evidence in this document comes from the temporary laptop's read-only listener and port-exclusion inventory.

## Port allocation matrix

All ports are TCP. Bind addresses are proposed local defaults. **T** is text conversation, **V** is voice conversation, **S** is a scheduled task that does not use the desktop, **D** is a sensitive desktop action, and **M** is an authorized memory retrieval. The workflow column lists when the component must run. The source of an action may be a UI, client, or schedule as defined in the service boundaries.

| Canonical service or component | Default port | Protocol | Default bind | Intended callers | Exposure | Configuration or override | Workflow |
| --- | ---: | --- | --- | --- | --- | --- | --- |
| Identity and Security Service (`identity-security`) | 8101 | HTTP REST | `127.0.0.1` | Assistant, Task, Next.js server for approved authentication operations | Internal Java listener | `SERVER_ADDRESS`, `SERVER_PORT` for this process | T, V, S, D, M |
| Assistant and Conversation Service (`assistant-conversation`) | 8102 | HTTP REST | `127.0.0.1` | Next.js server, authorized local API clients and tests | Internal Java listener | `SERVER_ADDRESS`, `SERVER_PORT` for this process | T, V, M. Also for assistant-initiated S or D |
| Task and Automation Service (`task-automation`) | 8103 | HTTP REST | `127.0.0.1` | Assistant, Desktop for execution claims, Next.js server for approved task and approval operations, authorized local tests | Internal Java listener | `SERVER_ADDRESS`, `SERVER_PORT` for this process | S, D. Optional for action requests during T or V |
| AI Intelligence Service (`ai-intelligence`) | 8201 | HTTP REST | `127.0.0.1` | Assistant for retrieval and generation | Internal Python listener | Proposed `JARVIS_BIND_ADDRESS`, `JARVIS_PORT` for this process | T, V, M |
| Voice Processing Service (`voice-processing`) | 8202 | HTTP REST for the synchronous baseline | `127.0.0.1` | Assistant for transcription and synthesis | Internal Python listener | Proposed `JARVIS_BIND_ADDRESS`, `JARVIS_PORT` for this process | V |
| Desktop Automation Service (`desktop-automation`) | 8203 reserved. Listener disabled by default | HTTP for optional local diagnostics. Normal execution uses outbound Kafka and REST | `127.0.0.1` if enabled | Local diagnostics only | Internal Python diagnostics | Proposed `JARVIS_BIND_ADDRESS`, `JARVIS_PORT`. Diagnostics require explicit enablement | D requires the worker, with no inbound listener needed. Also for scheduled desktop work |
| Next.js web application (`frontend`) | 3000 | HTTP UI and same-origin application requests | `127.0.0.1` | Local browser | Browser-facing on loopback | `--hostname 127.0.0.1`, `--port 3000` or process `PORT` for the port | Required for browser variants of T, V, S, D, M. Omit in direct API and worker tests |
| PostgreSQL | 5432 | PostgreSQL wire protocol | `127.0.0.1` target | Services that persist owned records, authenticated local database tooling | Internal storage | PostgreSQL `listen_addresses`, `port`, and matching database client connection settings | T, V, S, D, M integrated profiles |
| Apache Kafka broker | 9092 | Kafka client protocol, PLAINTEXT on loopback in the POC | `127.0.0.1` | Participating producers and consumers, local operations tooling | Internal event transport | Broker endpoint in `listeners` and `advertised.listeners`; client bootstrap settings must match | T, V, S, D, M integrated profiles |
| Apache Kafka KRaft controller | 9093 | Kafka controller quorum protocol, PLAINTEXT on loopback in the POC | `127.0.0.1` | Kafka broker/controller quorum only | Internal control plane | Controller endpoint in `listeners`, matching `controller.quorum.bootstrap.servers` for this POC | T, V, S, D, M when the combined Kafka node runs |

The Java and Python ranges make ownership apparent without changing the existing infrastructure defaults. Next.js retains its conventional port and explicitly opts into loopback because the CLI default hostname is broader. Spring Boot maps `server.address` and `server.port` to the process environment variables above. The Python keys are proposed JARVIS conventions and depend on the future service launchers. [Spring Boot application properties](https://docs.spring.io/spring-boot/appendix/application-properties/index.html) · [Next.js CLI](https://nextjs.org/docs/app/api-reference/cli/next)

### Optional integrations

| Component | Endpoint | Intended callers and exposure | Configuration and workflows |
| --- | --- | --- | --- |
| Groq cloud API | Remote HTTPS TCP 443. No local listener | Outbound from AI Intelligence to the configured provider. No client-side credentials | AI-only provider URL and credential configuration. Used by the default cloud generation profile |
| Ollama | TCP 11434, HTTP on `127.0.0.1` when enabled | Optional local provider for AI Intelligence only | `OLLAMA_HOST` and matching AI provider URL. Disabled in baseline profiles. If it conflicts, leave it disabled or select a verified free loopback port in the optional profile |

Whisper and Piper run inside Voice Processing and need no separate listener allocation. pgvector uses the PostgreSQL listener when available. [Ollama host and port defaults](https://docs.ollama.com/faq#how-can-i-expose-ollama-on-my-network)

## Network exposure rules

- Use explicit IPv4 loopback for the local development profile. Use `127.0.0.1` consistently in client URLs to avoid resolving `localhost` to an IPv6 address when the listener is IPv4-only. Verify both address families on Windows. A wildcard bind can overlap explicit listeners and expose traffic beyond the local process.
- A browser connects to Next.js. Server-side web code forwards only the selected authentication, assistant and task operations to their owning Java services. Java still validates actor, permissions and approvals. Browser code does not receive internal base URLs, infrastructure credentials or provider keys. The web server is an existing component and needs no additional gateway service.
- Restrict internal REST to named callers. Loopback limits reachability. Internal operations still require authentication and authorization, including when caller and service share a host. Service authentication and any secure cross-host transport belong to Phase 3.12. Keep health and administration interfaces internal. There is no baseline allocation for separate metrics or admin listeners.
- Restrict PostgreSQL and the Kafka broker to authorized workloads. Keep the Kafka controller confined to the quorum. Application clients use the broker address only. The plaintext protocol is limited to the existing loopback POC.
- PostgreSQL currently binds `0.0.0.0:5432` and `[::]:5432` on the temporary laptop. That is an observed difference from the loopback target. It does not establish remote reachability or authorization. An owner-approved PostgreSQL configuration review is separate from this design. No listener, firewall or service setting was changed.

## Configuration, local profiles and tests

Keep one process-scoped local profile for the workflow. Configure host and port in each listener's startup settings. Supply the authorized callers with server-side destination settings from the same profile. For example, the web server can use proposed keys `JARVIS_IDENTITY_BASE_URL`, `JARVIS_ASSISTANT_BASE_URL` and `JARVIS_TASK_BASE_URL`. Never put internal configuration under a browser-exposed prefix such as `NEXT_PUBLIC_`. Keep credentials separate from these non-secret defaults. Update the listener and all affected callers together when overriding a port.

Start only the services in the relevant workflow column. The text profile omits Voice, Task and Desktop unless the turn needs one of them. A desktop execution worker connects outbound to Kafka and Task and can run without its diagnostic listener. Integration profiles use the existing KRaft broker plus controller and one PostgreSQL server with separate service ownership. A frontend-only fixture session can use Next.js and fixtures without infrastructure. Measure each profile on the permanent laptop before declaring a capacity limit.

For app-level component tests, bind test listeners to loopback with an OS-assigned port where the runtime supports it. For Spring Boot use `server.port=0` and pass the actual bound port to the test client. Use a runtime's bound-port API for the Python equivalent. Keep the listener open once allocated. Where dynamic binding is unsupported, assign a separate checked port per test worker and serialize tests sharing the fixed profile. Avoid picking a port by briefly binding and releasing it, since another process can acquire it before startup. [Spring Boot random HTTP ports](https://docs.spring.io/spring-boot/how-to/webserver.html#howto.webserver.use-random-port)

For parallel infrastructure tests, use separated PostgreSQL fixtures and distinct Kafka topics and consumer groups when sharing an approved broker. A test that controls infrastructure lifecycle requires the separate service, allocated ports and disposable storage described in the [isolated acceptance procedure](../scripts/infrastructure.md#validation-and-proposed-live-test). The Phase 3.5 scripts currently guard against concurrent Kafka JVMs on the same host. Use isolated hosts or serialize those lifecycle tests. Never reuse existing storage as a parallel test fixture.

## Port conflict handling

1. From Windows PowerShell or CMD, run `netstat.exe -ano` and inspect listening rows for the configured ports on IPv4 and IPv6. Confirm the owning PID and executable or service identity through permitted diagnostics. Check excluded ports with `netsh interface ipv4 show excludedportrange protocol=tcp` and the equivalent `ipv6` command. Treat unavailable evidence as unresolved. A read-only snapshot can become stale before startup.
2. If the listener is the expected instance, verify its application protocol before relying on it. If the listener is unrelated or ownership is unknown, leave it alone. For Java, Python, Next.js or optional Ollama, select a checked alternative through its process configuration and update every dependent client URL for that profile. Keep Desktop diagnostics disabled when unused. Treat a bind failure at actual startup as authoritative for that attempt.
3. For infrastructure conflicts, preserve 5432, 9092 and 9093 for their established profiles unless a separately approved instance requires alternatives. For PostgreSQL, change the authorized instance's port and its clients and readiness checks together. For Kafka, keep broker bind and advertised ports consistent and update bootstrap clients. Change controller port, controller listener and quorum bootstrap together. Match the Phase 3.5 profile to the effective values. A port override does not imply any change to storage or cluster identity.
4. Recheck the assigned PID, bind scope and protocol after authorized startup. A responsive port does not establish service ownership. Record overrides in the relevant local/test profile and keep internal services on loopback.

## Future Android access

A physical Android device's loopback is the device itself. For a later owner-approved USB development session, Android Debug Bridge reverse forwarding can target only the selected client-facing web port on the host. Do not forward internal Java, Python, Kafka or PostgreSQL ports. Any future remote access should use one explicitly approved HTTPS client entry point with authenticated, narrowly exposed operations. Select that routing and mobile authentication design in later milestones. This design allocates no Android or gateway listener, and keeps the permanent laptop free of an emulator requirement. [Android local development access](https://developer.android.com/develop/ui/views/layout/webapps/access-local-server)

## Validation and pending decisions

- The ten baseline port allocations are unique, including the reserved Desktop port. Optional Ollama port 11434 is separate. On the temporary laptop, `netstat.exe -ano` returned exit 0. The only listeners on the proposed local ports were the expected infrastructure listeners on 5432, 9092 and 9093. No listener conflict was observed for 3000, 8101-8103, 8201-8203 or 11434 at the sample. Both TCP exclusion queries returned exit 0 with no ranges listed.
- The exposure review follows the Phase 3.6 REST graph and preserves Kafka for asynchronous work. Web and optional Desktop diagnostics add no core service-to-service prerequisite. Worker-only and API-only profiles do not need the web listener.
- Application listener startup, permission to bind and available ports on the permanent laptop remain unverified. Final identity transport, TLS, cross-host deployment, Voice media transport, and Android routing remain open. Phase 3.5 isolated live lifecycle acceptance is still pending.
