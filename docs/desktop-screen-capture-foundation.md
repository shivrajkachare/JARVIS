# Desktop screen capture foundation (offline)

A pure planner for a single primary-screen capture. Proposed action ID
`desktop.screen.capture`, target UUID `00000000-0000-4000-8000-000000000004`,
parameters SHA-256 of canonical UTF-8 `{}`. These identifiers are not yet
accepted by Java or the worker. The fixture-only authorization remains intact.

The initial output contract is packed RGB24, at most 1920 x 1080 pixels and
6,220,800 bytes. The validator requires exact dimensions and byte count and
makes no copy. It does not acquire images or validate operating-system handles.
A capture adapter must bound allocation before capture, not just after it.
Reject unsupported display layouts until a bounded scaling path is validated.

No screenshots are captured, saved, logged or transmitted here. Before live
activation require explicit action-specific Java approval, an exact fresh
worker-bound claim and durable effect fence, intended unlocked interactive
session verification, one capture at a time, bounded resource use and prompt
artifact expiry. No background recording, input injection, unrestricted
screen access or automatic cloud disclosure. AI OCR is a separate capability;
any disclosure requires its own authorization and minimization checks.

Focused check:

```powershell
py -3.12 -B -m unittest discover -s tests -p test_screen_capture.py -v
```
