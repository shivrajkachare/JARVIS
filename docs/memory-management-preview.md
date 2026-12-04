# Phase 7.6: memory management fixture preview

The development-only frontend fixture mode provides synthetic memory examples,
local revision-bound edits and explicitly confirmed deletes. Navigation keeps
local preview state until reload. The browser never calls a memory endpoint or
stores data persistently. Production and disabled modes retain the unavailable
memory panel. This is not a real memory-management API or authorization system.

Real memory content storage, authoritative user access, consent, audit, deletion
barriers, restore reconciliation, protected APIs and BFF integration remain
separate requirements. No fixture edit or delete affects the AI memory store.
Do not enter personal data in the preview.
