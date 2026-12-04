# Phase 14 — Local operator observability foundation

This increment introduces an on-demand, dependency-free Windows operator snapshot, plus an explicitly enabled HTTP health probe for the five existing HTTP services. It does not alter service configuration, authorization, health handlers, Kafka contracts, database state or the browser workspace.

## Usage

From the repository root on Windows PowerShell 5.1:

```powershell
py -3.12 -B -m unittest discover -s scripts/tests -p test_jarvis_observability.py -v
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/Get-JarvisObservability.ps1
```

The default snapshot queries Windows resource counters and inventories local listening ports. Unavailable measurements are marked unknown. Port occupancy is not proof of service identity, ownership or protocol health. The reserved Desktop port should have no listener. No PostgreSQL or Kafka connection is made.

Only when the operator has independently verified the running local HTTP service ownership and approved probing, append `-ProbeHttp` to the snapshot command. It performs one sequential GET per liveness and readiness route for each of the five fixed services, with a 0.5-second socket inactivity timeout, a 1 KiB body limit and no redirect following or credentials. The inactivity timeout is not a hard total request deadline; only use the probe for known local services. It does not establish trusted peer identity or authenticate a service. A failed or unexpected response is not proof of a stopped service. A readiness 503 with NOT_READY is an expected closed foundation state. The probe IDs identify local observations, not server request IDs or authenticated workflow context. Counts and latency describe only this probe batch, not application traffic.

## Remaining work

Implement and test service-side structured log emitters, request/correlation propagation, safe exception handling, bounded application metrics, protected Kafka/database diagnostics, and an authorized UI presentation after reviewing the actual service entry points and configuration. No live tracing or collector stack is introduced. Operational observations do not substitute for mandatory durable audit. Permanent-host performance, Windows snapshot execution, live HTTP probes and production acceptance remain separate validation gates.
