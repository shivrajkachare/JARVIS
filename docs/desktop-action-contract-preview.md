# Desktop action contract preview (offline)

Java `DesktopActionPlans.prepare` derives an immutable candidate with the
operation, logical target UUID, parameter digest and optional relative path.
Python `prepare_action` checks the same operation/target/digest and exact
parameter shape using the previously validated planners. Four positive
vectors use the same canonical bytes in both implementations. The two
parameter forms are `{}` and `{"relativePath":"notes/report.txt"}` (with a
validated ASCII path). SHA-256 is a binding, not an authorization mechanism.

This is a proposed adapter boundary, not a wired Java-to-Python transport.
The Java candidate fields fit `Tasks.Action`, which still stores a digest
only. Existing task revision, worker claims, Kafka envelopes, journal,
fixture-only allowlist and disabled feature flags remain unchanged.
Before activation, implement approved parameter persistence and delivery
bound to owner/task/revision/worker/attempt and expiry; verify fresh claims,
private journal ACLs, session identity, Windows containment and effect fences.
Do not send paths, raw images or arbitrary commands over the current Kafka
contract. Verify authenticated result attribution and reconcile uncertain
outcomes before permitting retries. No actual desktop effects occur here.

The standalone Java check is compiled and run using JDK 21, independently
of Maven. The Python tests use only the standard library and the planners.
Neither check establishes live transport, permission or OS safety.
