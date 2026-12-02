# desktop-automation

From the repository root in PowerShell:

```powershell
Set-Location python-services/desktop-automation
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip --isolated install --index-url https://pypi.org/simple --only-binary=:all: -c constraints-py312-win.txt -r requirements-test.txt
.\.venv\Scripts\python.exe -m pip check
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m desktop_automation
```

The module runs a deterministic self-check and exits. Port `8203` is reserved. Execution and diagnostics flags fail startup. Future execution requires Task and Automation’s fresh REST claim, a durable execution journal and authenticated Kafka.

Kafka is installed for future dispatch and outcomes. The worker opens no sockets and performs no external effects. See the [Python foundation guide](../README.md).
