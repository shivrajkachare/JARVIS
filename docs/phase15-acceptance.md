# Phase 15 integration acceptance

## Disposition

Partial on the temporary Windows host. The machine-readable matrix assigns one ID per acceptance scenario or regression suite, including the 27 original live foundation cases and ten requested business workflows. Reruns and individual assertions inside a suite do not add scenarios. The default Java and Python suites exercise real application code, synthetic providers and test transports. The web production browser check exercises a live local Next.js server. Each live workflow has its own row. [Scenario ledger](phase15-manifest.json) · [Foundation cases and prerequisites](foundation-integration-tests.md) · [Approved sequencing](implementation-acceptance-roadmap.md)

## Baseline and execution

The checkout was on main at `554c0c78eb84935d35b18dfd4d8e28feb4d548de`, 15 commits ahead of the cached remote-tracking ref, with an empty index. Phase 14 Settings, its parser, tests, HTTP observations and diagnostic scripts were already present as working changes. Earlier runner, Task/Desktop, memory, Kafka and generated frontend changes also predated Phase 15. The runner account cannot act as the private PostgreSQL checkout owner. Keep those delivery groups independently reviewable.

Start in PowerShell at `D:\JARVIS`. The three commands below summarize the ledger, identify the exact working source, and rerun a single selected suite. The service-local Python is 3.12.10. The WindowsApps launcher failed to start in this shell. The runner reads the matrix, executes one allowlisted offline suite after sampling resources, and prints an exit-code receipt and source hash. An operator reviews the evidence before updating the matrix. Read the named procedure for live rows.

```powershell
.\python-services\ai-intelligence\.venv\Scripts\python.exe -B scripts/phase15.py summary
.\python-services\ai-intelligence\.venv\Scripts\python.exe -B scripts/phase15.py digest
.\python-services\ai-intelligence\.venv\Scripts\python.exe -B scripts/phase15.py run OFF-01
```

## Root causes and corrections

| Affected check | Initial evidence | Correction and verification |
| --- | --- | --- |
| Foundation contracts | Exit 1, five service subcases. Static assertions assumed two arguments in the Java health helper and Python UUID generation inline. | Follow the actual health status mapping and the middleware-to-ID-generator call. Keep the 200/503, response-body, fresh-ID and fail-closed expectations. Seven static tests passed. Service suites also check the response behavior. |
| AI generation correlation | Default suite exited 1, with 148 passes and one failure. The response header differed from the validated generation message. | The route sets request-scoped correlation after peer and grant verification. Middleware returns and records that value. A rejected peer retains a local ID. Eighteen focused tests and all 149 AI tests passed, including 54 reported subtests. |
| Dashboard diagnostics | The original collector completed with memory, CPU and all listener observations unknown in the sandbox. | Windows performance counters supplied the missing samples. The .NET TCP endpoint inventory supplied listener states. Added workspace free disk, compatibility for old snapshots and malformed-value tests. Parser, real import, web checks and headless Edge passed. |
| Consumer of synthetic voice WAV | Real Whisper CLI exited 1. The web fixture had a RIFF LIST chunk ahead of audio. The Voice contract requires the data chunk at byte 36. | Re-encoded the existing 73,060 PCM frames with the Voice codec. Sample SHA-256 remained `e1c782a9f7f280b349412acfbc3502f8d3638e054a50c8b4cdf6373643c389b9`. Added header and length regressions. See the separate real STT result. |
| Java packaging | The test cache lacked the JAR plugin. The first offline reactor stopped at Identity. | The retained package receipt records exit 0 for all three services using the Identity acceptance cache with the Assistant cache as its tail. Task was subsequently rebuilt after the profile changes. |
| Java denial responses | Security handlers supplied a request ID but lacked a correlation ID on denied foundation routes. | Generate a distinct UUID locally and check both response headers in all three actual HTTP security suites. |
| Strict native TLS checks | Java/Python preflight reported 1,513 and 1,533 MiB against the 1,536 MiB minimum. A Python native fixture reached its final in-run resource check and measured 1,079 pages input/s against 50. | Preserve the strict thresholds. Retry on fresh eligible samples. Expected certificate rejection in the negative cases is separate from the resource failure. |

## Security and operational evidence

* Default local HTTP profiles expose minimal health and reject protected requests. Identity tests cover audited OAuth, session and delegation behavior. Synthetic Desktop tests cover claim binding, idempotency, durable journal and held ambiguous effects. The production browser check requires a same-origin 503 before it exercises Settings.
* The PostgreSQL 18.7 service accepted a local readiness probe. It listened on IPv4 and IPv6 wildcard addresses. Process identity remained unknown to the infrastructure script. The Kafka 4.4.0 KRaft distribution and metadata were present, with no broker or controller listener. There was no authenticated application topic, ACL, lag, outbox or durability acceptance.
* The three SHA-256 values for the retained Identity metadata procedure matched the reviewed files. Offline comparisons rejected changed constraints and independent differences. The retained cluster and backup remain under the private checkout owner. The existing targeted procedure checks three complete metadata pairs, then verifies shutdown. A later full V1 run needs its own revision-bound evidence. [Targeted owner command and stop conditions](identity-postgres-acceptance.md#targeted-owner-command)
* Actual provider use requires the approved synthetic request and hidden key entry at the owner's terminal. In PowerShell from `D:\JARVIS\python-services\ai-intelligence`, run `.\.venv\Scripts\python.exe -B -m ai_intelligence.groq_smoke --allow-external-api-call`. Enter the key only at the hidden prompt and press Enter. Record model, latency, token counts and exit 0. Stop if secure input is unavailable. The previous 996 ms Groq run predates this checkpoint.
* For a physical Android fixture check, use an owner-approved compatible Expo Go device and trusted connection. From `D:\JARVIS\mobile` in PowerShell run `.\node_modules\.bin\expo.cmd start --offline --lan` only in an authorized Metro session. Scan the displayed QR code in Expo Go. Navigate each of the seven sections, rotate, open and close the keyboard, verify system bars and accessibility, and reload to confirm fixture reset. Stop Metro with Ctrl+C and check port closure. If connectivity requires a firewall change, stop. Authenticated mobile operations require separately provisioned HTTPS trust and accepted Identity/backend bindings.
* Each external job application, message, invitation or profile modification requires explicit owner approval and platform permission. Daily scheduling and the durable Naukri review ledger require separate runtime acceptance. Fixture clicks do not submit anything.

## Resource observations and estimates

CIM returned Windows 11 Home Single Language x64 build **26200**, Ryzen 5 5600H, six cores and twelve threads, 7.35 GiB visible RAM, GTX 1650 and Radeon graphics. The current build differs from the historical build 22631. The D: workspace volume had approximately 80.3 GiB free. One actual imported snapshot measured 1,964 MiB available, 72% commit, 12 pages input/s and 11% CPU. Samples varied substantially. Severe paging delayed the AI regression and web build. Both passed after new samples met the isolated-work criteria. The Next production build used one worker. The mobile export used one Metro worker. These samples do not measure full-stack or target-host capacity.

The initial estimates were 20–45 active minutes for the dashboard and diagnostics, 30–90 for sequential local regression and packaging, and several hours of hands-on work for isolated live workflows once infrastructure, credentials, and device access are available. Implementation of missing protected bindings and durable stores needs separate sizing against the accepted environments. Approval, host availability, external provisioning and physical-device waiting time are additional.

## Review and resume

Read the matrix by ID before rerunning a scenario. Verify the base and the working-source digest. Re-run suites affected by any change. The acceptance unit is a stable matrix row. Explicitly record any resource-gated attempt, resumed verification and manual confirmation. Remaining workflow dependencies include isolated service-owned PostgreSQL roles/migrations and restore, authenticated test Kafka, current Identity decisions, configured service trust, accepted provider disclosure, desktop effect scope, the physical device and the permanent host. [Runtime profiles](runtime-profiles.md)

## Resumed execution on 4 December 2026

The saved execution ended after the local Whisper model loaded and PyAV rejected the `metadata_errors` argument. The previous Identity smoke run had timed out waiting for an HTTP response and then for JVM exit. Its owned JVM was closed and its listener removed before the interruption. The subsequent supervisor correction and the three profile-history files still needed validation. HEAD and the empty index matched the original baseline.

| Scenario | Execution evidence | Acceptance boundary |
| --- | --- | --- |
| OBS-PROCESS | Ran the existing corrected `scripts/phase15_health.py` separately for Identity, Assistant, AI, Voice and the freshly packaged Task service. Each returned exit 0 after five real requests, checking health, readiness, negative responses, identifiers, owner PID and listener closure. The three Java supervisor runs waited for their own JVMs. | Proves process exit and port release under the local health profiles. The harness accepts multiple Windows JVM exit codes and reports the supervisor exit. Transaction draining under business load remains open. |
| VOICE-STT | Faster Whisper 1.2.1 passed a file-like object to PyAV 19.0.2 with an unsupported keyword. The corrected adapter passes a normalized float32 waveform from already validated mono 16 kHz PCM. The same local Tiny INT8 CLI recognized the greeting, the name and the last two words of the synthetic phrase. It misrecognized part of the middle. The 4.566 s input took 840 ms to load the model and 560 ms to transcribe. Preflight had 1,605/1,607 MiB free, 69.3% commit and zero pages input/s. | Actual bounded local inference. No general word-error or multilingual quality claim. The AI reply and full voice workflow still need accepted provider and service bindings. |
| VOICE-TEST / WEB-TEST | The Voice suite returned exit 0 with 49 tests and 42 subtests. A Whisper-environment regression passed signed full-scale, near-zero, dtype and shape checks. All four targeted web voice tests passed. The production web server returned HTTP 200 with the exact corrected 146,164-byte fixture and the previously recorded PCM digest. | The browser, production build, mobile export, Piper and AI regression receipts were recovered from the previous execution. Only the changed WAV delivery path needed an additional production request. |
| TASK-JAVA / PG-02 / E2E-06 | The focused domain and JDBC tests passed 6/6. The full offline Task package passed 54 tests with no failures, errors or skips. Coverage includes overlap math, duplicate preparation, stale evidence, rejection, owner denial, approval, idempotent completion, next-day comparison, bound JDBC parameters, row decoding and failed writes. The reader now checks stored day and evidence version against the proposal and maps malformed JSON to a redacted failure. PostgreSQL 18.7 ECPG parsed both V5 statements. The executable JAR contains both classes and byte-identical V5 SQL. | JDBC tests use a test double. ECPG checked grammar only. Applying V1–V5, enforcing grants and foreign keys, rolling back audit failures, serializing concurrent transactions, and reading committed history after restart require an approved isolated Task database. |
| REST-FIXTURE | Python native mTLS returned exit 0 with valid, refused certificate, invalid assertion, replay and idempotency cases. Listener closure and private fixture cleanup were verified. Java preflight returned exit 1 on samples of 1,528 MiB, 143 pages/s and 76 pages/s across three attempts. A subsequent preflight returned exit 3 at 1,242 pages/s before pytest started. | Java requires at least 1,536 MiB and at most 50 pages input/s in each startup sample. Historical eight-case Java success predates this source checkpoint. |

The external jobs review found a restriction on unauthorized automated access and messaging in the LinkedIn agreement. The Naukri terms page was inaccessible to the research tool. Neither platform supplied account-specific permission for execution. [LinkedIn User Agreement, §8.2](https://www.linkedin.com/legal/user-agreement)

### Reproduce the focused checks

In PowerShell at `D:\JARVIS`, use the manifest commands for the Java package, service smoke and default suites. For the PostgreSQL grammar check, feed the two unchanged SQL statements to the installed embedded SQL preprocessor with its required statement prefixes. The two generated calls and exit 0 are the expected offline result.

```powershell
$ecpg = "$env:ProgramFiles/PostgreSQL/18/bin/ecpg.exe"
$sql = (Get-Content -Raw backend/task-automation/src/main/resources/db/migration/V5__profile_review_history.sql) -replace '(?m)^CREATE TABLE','EXEC SQL CREATE TABLE'
$generated = $sql | & $ecpg -o - -
if ($LASTEXITCODE -ne 0 -or @($generated | Select-String 'ECPGdo\(').Count -ne 2) { throw 'V5 parse failed' }
```

In PowerShell at `D:\JARVIS\python-services\voice-processing`, run the signed-sample regression below. The real CLI command in the manifest uses the public synthetic WAV. Its explicit transcript display is for that fixture. Expect the waveform test to pass, and the real CLI to return `WHISPER_TRANSCRIPTION=COMPLETE` with exit 0.

```powershell
.\.venv\whisper-poc\Scripts\python.exe -B -m unittest discover -s tests -p whisper_waveform_acceptance.py -v
```

### Live Task validation handoff

The next database checkpoint needs the database owner's approved isolated Task instance, V1–V5 applied by its migration role, and a verified TLS connection profile for its runtime role. The Identity-only private checkout and the machine's shared PostgreSQL listener are outside this test. Once the owner provides the service profile and database names, substitute them in this PowerShell command at `D:\JARVIS`. Supply credentials through the owner's private PostgreSQL configuration.

```powershell
& "$env:ProgramFiles/PostgreSQL/18/bin/psql.exe" -X -d 'service=APPROVED_TASK_TEST_PROFILE sslmode=verify-full' -v 'expected_database=APPROVED_TASK_TEST_DATABASE' -f scripts/tests/task-profile-history-constraints.sql
```

Expect exit 0 ending in `DO` and `ROLLBACK`. The script checks append-only runtime grants, a valid synthetic preparation and completion, a no-change day, duplicate dates and completions, task reuse, cross-owner and mismatched references, and the JSON type check. Any unexpected result stops the session. The ten INSERT statements passed offline ECPG grammar checking. Live execution, JDBC transaction rollback on audit failure, two-client serialization, and committed history read after a controlled service restart are still pending. [Rollback-only V5 checks](../scripts/tests/task-profile-history-constraints.sql)

### Checkpoint for owner review

The resume changes cover the local Whisper adapter and tests, the JDBC profile row decoder and focused domain/JDBC tests, the rollback-only V5 constraint probe, and the two Phase 15 evidence files. The previously edited profile domain and V5 migration were validated in place. The mixed working tree remains on `554c0c78eb84935d35b18dfd4d8e28feb4d548de` with an empty index. The working-source SHA-256 from `scripts/phase15.py digest` is `70a8845f66e8031d49f55e1b01036bab08188afd5dc51bae546f8b094b4b4882`. The digest excludes this report and the manifest. It identifies the final checkout for resumption. Earlier suite receipts apply to the component sources they actually exercised.

Build and local regression evidence covers Java, Python, web and the Android bundle. All ten live end-to-end rows remain blocked. The remaining gates depend on protected routes and provisioned service trust, isolated PostgreSQL databases and authenticated Kafka, accepted provider and disclosure bindings, scoped OS permissions, a physical Android device and the permanent host. The retained Identity procedure requires the private checkout owner. The Android inset dependency requires installation approval and physical display validation.

The manifest contains 79 unique rows. Executed acceptance checks passed for 28. Another 43 rows are blocked, six require manual acceptance, and two are deferred. Completion is 28/79 (35.4%) across the matrix, or 28/77 (36.4%) with the two optional deferred rows excluded. These figures include pending work in their denominators. Initial failures with subsequent passing receipts include OFF-01, AI-TEST, VOICE-STT and OBS-PROCESS. Offline packaging also recovered. Python native TLS recovered independently. REST-FIXTURE still has a nonzero Java preflight receipt. A final quiet-host recheck recorded 1,780 MiB available, 69.5% commit and 441 pages input/s. The outer gate exited 3 before launching pytest. No case has an outstanding application assertion classified FAILED. Owner, infrastructure and resource blockers still preclude final acceptance.
