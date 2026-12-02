# Phase 3.14 Python foundation validation

The three independently runnable services were validated on the temporary Windows 11 laptop on 2 December 2026. AI and Voice serve local health endpoints. Desktop runs a finite, network-free self-check.

Final review confirmed independent dependencies, loopback-only health, fail-closed configuration and an outbound-only Desktop design. Executable sources, settings and dependency pins were unchanged during final review. The 48 component tests and separate process checks below are the retained execution evidence.

## Dependencies

CPython 3.12.10 x64 and pip 25.0.1 were selected with the explicit Windows Python launcher. Each project uses its own ignored virtual environment. The Kafka POC and its environment were preserved.

| Package | Version | Scope |
| --- | --- | --- |
| FastAPI | 0.163.1 | AI and Voice HTTP |
| Uvicorn | 0.38.0 | AI and Voice HTTP, base install with h11 |
| Pydantic | 2.14.3 | All settings models |
| Pydantic Settings | 2.14.0 | All process environment readers |
| confluent-kafka | 2.16.2 | AI and Desktop, verified import only |
| pytest | 9.0.2 | All test environments |
| HTTPX | 0.28.1 | AI and Voice tests with ASGI transport |

PyPI supplied Windows x64 CPython 3.12 wheels for Pydantic Core and confluent-kafka. FastAPI resolved Starlette 1.10.0. The service has no multipart parsing, static file serving or WebSocket endpoint. The HTTP parser is explicitly h11 0.16.0, which fixes the upstream chunked-encoding advisory. Review advisories and package integrity again before enabling authenticated workloads. The Windows constraints record exact selected versions, including transitive packages, without artifact hashes. [FastAPI releases](https://fastapi.tiangolo.com/release-notes/) · [Starlette advisories](https://github.com/Kludex/starlette/security/advisories) · [h11 advisory](https://github.com/python-hyper/h11/security/advisories/GHSA-vqfr-h8mv-ghfj) · [Confluent wheel metadata](https://pypi.org/project/confluent-kafka/2.16.2/)

## Validation evidence

From PowerShell at the repository root, ran `py -3.12 -m venv python-services/<service>/.venv`. Each environment independently installed its `requirements-test.txt` with `python.exe -m pip --isolated --disable-pip-version-check --no-cache-dir install --index-url https://pypi.org/simple --only-binary=:all: -r <requirements-test.txt>`. All installs and `pip check` commands exited 0. Each environment's `pip freeze` supplied its service-specific constraints.

From each service directory, ran `.\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` with pytest third-party plugin autoload disabled. These are Windows CIM available-physical-memory snapshots. Install snapshots retained for Voice were 766 → 525 MiB and for Desktop 546 → 480 MiB.

| Service | pytest result | Available RAM before → after | Separate process validation |
| --- | --- | --- | --- |
| AI Intelligence | Exit 0, 18 passed | 572 → 551 MiB | PID-owned `127.0.0.1:8201`, 200/503, 52 MiB peak working set, 0.62 CPU seconds through probes, 758 → 698 MiB host RAM |
| Voice Processing | Exit 0, 16 passed | 564 → 467 MiB | PID-owned `127.0.0.1:8202`, 200/503, 52 MiB peak working set, 1.16 CPU seconds through probes, 698 → 715 MiB host RAM |
| Desktop Automation | Exit 0, 14 passed | 469 → 474 MiB | Module self-check exited 0, reserved port 8203 unused before and after |

AI and Voice smoke tests ran their normal module entry points through `runpy` with a timed foreground interrupt, waited for structured shutdown and verified exit 0 and listener closure. Each ran alone. No Desktop steady-state or peak footprint was measured because the worker exits immediately. There were zero failures or skips in the final 48 tests. The first AI suite exposed a test assertion that treated a Kafka version string as a tuple and a socket guard that blocked asyncio's own Windows socket pair. The final tests correct both and retain the outbound-connect guard during the application checks. The first AI smoke observed graceful shutdown but could not verify the exit code. The rerun retained the Windows process handle and verified it.

Tests cover identity, typed settings, malformed and unsafe inputs, listen-port collisions, minimal bodies, method and route rejection, local request IDs, sensitive-value suppression, lifespan and isolated subprocess behavior. Desktop specifically runs with sockets disallowed in the test and never initializes a Kafka client. No live infrastructure or personal data was used.

## Boundaries and follow-up

Authenticated environments fail closed. AI provider integration, embeddings, durable projection and owned PostgreSQL access await implementation. Whisper, Piper and media processing belong to voice implementation. Desktop has no listener or actions and requires a durable execution journal and a fresh scoped Java REST claim before any future execution. Authenticated Kafka flows, TLS peer identity, delegation, incident recovery and permanent-laptop runtime validation remain pending.

## Learning summary

Pydantic Settings converts process inputs into one immutable configuration before a listener starts. FastAPI separates application routes from Uvicorn's process lifecycle. ASGI transport tests exercise the application without outbound network connections. Process smoke tests verify actual socket ownership and shutdown. Separate requirements and constraints keep runtime dependencies independent and capture the decisions made by the resolver.
