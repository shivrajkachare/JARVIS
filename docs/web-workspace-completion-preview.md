# Unified workspace preview

Development fixture mode now offers Chat, Tasks, Memory, Voice, Desktop and
Settings in the main navigation. Existing Chat, Tasks and Memory state is
retained while switching tabs. Voice and Desktop are unmounted when leaving
their sections; Voice cleanup cancels capture and revokes its recording URL.
The standalone development-only `/voice-preview` remains available.

Desktop uses four fixed synthetic action choices and a local review/approval/
simulation/reset sequence. It does not confer real approval or execute effects.
Settings reports configured mode and explicitly unverified service health.
No extra network endpoints, package dependencies or persisted settings are added.
Non-fixture modes expose unavailable notices rather than fixture controls.

Validate with `npm.cmd run test`, `npm.cmd run typecheck`, `npm.cmd run lint`,
then check navigation, discard/leave Voice, review/approve/reject/reset Desktop,
and Settings at desktop and narrow viewport widths. Production build and
authenticated service integration remain separate acceptance gates.
