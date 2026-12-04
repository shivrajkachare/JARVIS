# Java health observations

The three Java health controllers emit sampled structured SLF4J messages (first and every 64th call of each check). Each response retains its existing status/body/no-store policy and returns fresh request and correlation identifiers. No incoming headers, body, raw path, exception, or credentials are logged. The JSON is the message, not a guarantee that the configured console layout emits bare JSON.

Counters are fixed-size process-local health-controller invocation counts and controller observation bookkeeping durations only. They are not end-to-end HTTP latency or application-wide request metrics. Readiness remains NOT_READY (503). No new endpoint, dependency, authentication change, tracing span, or external monitoring system is introduced. The implementation is repeated in the three independently packaged services to avoid changing the Maven module graph. Broader instrumentation must reconcile existing response and authorization handlers.

Validate the focused HealthObservationsTest in each module with its existing Maven cache. Full HTTP/filter acceptance and permanent hardware measurement remain pending.
