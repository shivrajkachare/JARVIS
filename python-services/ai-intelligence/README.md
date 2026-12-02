# ai-intelligence

From the repository root in PowerShell:

```powershell
Set-Location python-services/ai-intelligence
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip --isolated install --index-url https://pypi.org/simple --only-binary=:all: -c constraints-py312-win.txt -r requirements-test.txt
.\.venv\Scripts\python.exe -m pip check
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m ai_intelligence
```

Default listener is `127.0.0.1:8201`. `JARVIS_PORT` overrides it. Use Ctrl+C to stop. Health routes are `GET /health/live`, `GET /api/v1/health` and `GET /health/ready`. Readiness returns `503` until protected workloads can run. Other paths and methods are denied.

The default app exposes health only. Kafka is installed for future projection work. See the [Python foundation guide](../README.md).

## Phases 6.1 and 6.2

- **Receiver.** The unbound `POST /api/v1/generation-requests` uses the Assistant v1 contract. Explicit composition requires a connector adapter that supplies the verified server-side TLS socket, pinned RS256 public keys, current local policy and an AI-owned journal. The local policy checks the verified subject, session, conversation and approved turn before disclosure and before returning a result. Forwarded certificate and user headers carry no authority. The receiver defaults to two active requests per event-loop worker, an eight-second deadline, a 100,000-byte request cap and 16 KiB of UTF-8 text.
- **Durability.** The journal uses one transaction to consume the grant, append audit metadata and reserve execution by verified subject, conversation and message. A keyed fingerprint detects altered requests. Completion is fenced by the reservation ID. Replaying a result needs a fresh grant and current authorization. Unfinished operations remain held for reconciliation, including after provider errors. The journal SQL is migration source. The live runtime must prove deletion barriers, response retention, recovery and least-privilege access.
- **Groq.** Explicit backend configuration selects `groq`, an approved GPT-OSS model and external disclosure permission. Keep `GROQ_API_KEY` in a backend secret source. The adapter sends only one approved user turn over HTTPS. The default budget is 8,192 conservatively estimated context tokens and 512 completion tokens. A five-second total budget includes at most one retry after connection establishment failure or a rate-limit refusal with an eligible `Retry-After`. Every send rechecks disclosure. Text-only responses pass through; tools and reasoning output are disabled. Ollama stays disabled. [Groq SDK](https://github.com/groq/groq-python) · [Models](https://console.groq.com/docs/models) · [Rate limits](https://console.groq.com/docs/rate-limits) · [Data controls](https://console.groq.com/docs/your-data)

**Offline evidence.** On CPython 3.12 Windows x64, the project-local wheel install and `pip check` exited 0. Groq 1.7.0 uses HTTPX 0.28.1. PyJWT 2.15.1 uses cryptography 51.0.0. The AI journal targets Psycopg 3.3.9. `python -B -m pytest -q -p no:cacheprovider` passed 29 tests. The repository delegation and foundation scripts passed four and six checks. The generation tests used signed fixtures, the Assistant-owned OpenAPI document and a mock Groq transport.

**First authorized live conversation.** Provision approved BFF and Identity trust, the direct verified ASGI connector and the Assistant-to-AI grant mapping. Package the shared `security_contracts` module on the protected worker's import path. Accept isolated Assistant and AI database migrations, grants, replay/audit, deletion and restore behavior, plus the authenticated Kafka outbox and consumer path. Approve the Groq organization data controls, model, quota and least-privilege credential before a separately authorized synthetic run. Preserve the existing lifecycle, disclosure-race and permanent-laptop acceptance gates.

On Windows, the protected worker needs a Psycopg-compatible selector event loop and a bounded async connection adapter using the AI-owned database. Verify the event loop and connection policy during live acceptance. [Psycopg async support](https://www.psycopg.org/psycopg3/docs/advanced/async.html)
