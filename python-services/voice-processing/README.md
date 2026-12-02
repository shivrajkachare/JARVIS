# voice-processing

From the repository root in PowerShell:

```powershell
Set-Location python-services/voice-processing
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip --isolated install --index-url https://pypi.org/simple --only-binary=:all: -c constraints-py312-win.txt -r requirements-test.txt
.\.venv\Scripts\python.exe -m pip check
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m voice_processing
```

Default listener is `127.0.0.1:8202`. `JARVIS_PORT` overrides it. Use Ctrl+C to stop. Health routes are `GET /health/live`, `GET /api/v1/health` and `GET /health/ready`. Readiness returns `503` until protected workloads can run. Other paths and methods are denied.

Whisper, Piper, media capture and processing await voice implementation. See the [Python foundation guide](../README.md).
