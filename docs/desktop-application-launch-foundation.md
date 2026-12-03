# Desktop application launch foundation (offline)

This increment is a data-only planning component. The running worker and its
fixture-only `ActionContract` are unchanged. No app is opened, no process is
started, and no new HTTP route, Kafka operation, or CLI execution is enabled.

Proposed first action:

- Operation: `desktop.application.launch`
- Target: `00000000-0000-4000-8000-000000000002` (Notepad)
- Parameters: canonical UTF-8 `{}`; SHA-256 digest only, no arguments.
- Application identifier: `notepad.exe` (not an executable path or command).

Only the exact operation, UUID and empty-object digest yield a plan. A plan
is not an authorization receipt, and repeat planning has no external effect.
The target UUID and canonical parameter representation are proposed integration
values; Java must adopt and enforce them before enabling this action.

Activation gates: Java must validate the same operation and target, bind the
approval and fresh worker-specific claim to the parameter digest, and enforce
revocation and deadlines. Python must extend its claim/journal allowlist and
validate the exact persisted effect fence. A concrete Windows adapter must
verify the intended interactive session, resolve a trusted absolute executable
without PATH or shell lookup, and refuse unsupported OS/package layouts. It
must serialize effects, never automatically retry uncertain launches, and
report a durable result. Process creation alone cannot prove a visible window.
Real Windows operation and authenticated Kafka/REST integration are deferred.

Focused check from `python-services/desktop-automation`:

```powershell
py -3.12 -B -m unittest discover -s tests -p test_application_launch.py -v
```
