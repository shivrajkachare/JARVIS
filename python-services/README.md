# Python service foundations

| Service | Module | Local endpoint |
| --- | --- | --- |
| [AI Intelligence](ai-intelligence/README.md) | `ai_intelligence` | `127.0.0.1:8201` |
| [Voice Processing](voice-processing/README.md) | `voice_processing` | `127.0.0.1:8202` |
| [Desktop Automation](desktop-automation/README.md) | `desktop_automation` | `8203` reserved |

Deploy each service directory with its own Python 3.12 environment. Run from that directory using its documented module name. The runtime specification is `requirements.txt`. For component tests, install `requirements-test.txt` instead. Both use the service's `constraints-py312-win.txt` with `pip install -c`. The constraints capture exact resolved runtime and test versions on Windows x64. They do not pin wheel hashes or validate other platforms. Re-resolve and review against upstream advisories before changing Python versions, platforms or dependencies.

Use `JARVIS_ENVIRONMENT=local-foundation` and `JARVIS_BIND_ADDRESS=127.0.0.1`. These safe defaults work with the variables unset. Invalid or empty values fail startup. `JARVIS_PORT` accepts 1–65535, plus 0 for an OS-assigned test port on the HTTP services. No dotenv files or credentials are read by the foundation settings. The HTTP entry points use one Uvicorn worker, bounded HTTP concurrency and a five-second graceful shutdown timeout. Desktop runs a self-check and exits.

The HTTP services expose only minimal health routes on loopback. They generate a local request ID and return safe Problem Details for application errors. Service diagnostics are JSON records with allowlisted lifecycle messages. Access logs, documentation routes and proxy-header interpretation are disabled in the supported entry point. Host TCP and HTTP parser errors can occur before application middleware runs. Java retains sole authorization authority. Mutual TLS, verified peer identity, scoped delegation, authenticated Kafka and actual business workflows require implementation and integration acceptance.

See the [validation summary](../docs/python-foundation.md) and [security design](../docs/security-and-configuration.md).
