# Desktop file operation foundation (offline)

This is a pure planner, not an executor. The existing fixture-only worker,
claim contract, journal and feature flags are unchanged. No real files or
folders are accessed or created by the planner.

Proposed operation IDs: `desktop.folder.create` and `desktop.file.create-empty`.
Proposed logical workspace target UUID: `00000000-0000-4000-8000-000000000003`.
The parameter digest is lowercase SHA-256 of compact ASCII JSON, for example
`{"relativePath":"notes/report.txt"}`. Java must bind the operation, target,
parameter digest, actor, revision and expiry together; a digest alone grants
no authority. The actual parameter delivery mechanism remains to be designed.

Paths use slash-separated lowercase ASCII names, at most four components,
32 characters per base name, beginning with a letter. Files must have a
single `.txt` extension and are initially empty. Reserved Windows device
names, traversal, absolute paths, drive/UNC paths, alternate streams,
backslashes, trailing spaces/dots, short-name aliases and non-ASCII names
are rejected by the lexical policy. This intentionally excludes many valid
Windows names to keep the first operation narrow.

Activation requires a private, pre-provisioned workspace root owned by the
intended worker, validated ACLs, handle-based containment and reparse-point
protection across all path components, including against concurrent swaps.
A lexical check is not filesystem containment. The executor must use exclusive
creation without overwriting, require an existing verified parent, serialize
operations, obtain an exact fresh Java claim and persist the effect fence.
Uncertain outcomes must be reconciled rather than retried. No general file
read/write, recursive creation, deletion, move or copy is enabled here.

Focused check from `python-services/desktop-automation`:

```powershell
py -3.12 -B -m unittest discover -s tests -p test_file_operations.py -v
```
