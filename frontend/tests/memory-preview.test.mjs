import test from "node:test";
import assert from "node:assert/strict";
import { fixtureMemories, updateMemoryPreview } from "../src/lib/memory-preview.mjs";

const initial = () => ({ items: fixtureMemories() });
const edit = (text, revision = 1) => ({ type: "edit", id: "sample-1", revision, text });

test("fixture edits are local, immutable and revision bound", () => {
  const state = initial();
  const updated = updateMemoryPreview(state, edit("New sample"));
  assert.equal(updated.items[0].text, "New sample");
  assert.equal(updated.items[0].revision, 2);
  assert.notEqual(state.items[0].text, "New sample");
  assert.equal(updated.items[1], state.items[1]);
  assert.ok(updateMemoryPreview(updated, edit("Stale edit")).error);
});

test("invalid sample text leaves the collection unchanged", () => {
  const state = initial();
  for (const text of ["", "   ", "a\n b", "x\u202ey", "\ud800", "é".repeat(257), null]) {
    const result = updateMemoryPreview(state, edit(text));
    assert.ok(result.error);
    assert.equal(result.items, state.items);
  }
  assert.equal(updateMemoryPreview(state, edit("é".repeat(256))).items[0].revision, 2);
});

test("deletion rejects stale revisions and preserves other samples", () => {
  const state = initial();
  const updated = updateMemoryPreview(state, edit("New sample"));
  const request = { type: "delete", id: "sample-1", revision: 1 };
  assert.ok(updateMemoryPreview(updated, request).error);
  const deleted = updateMemoryPreview(updated, { ...request, revision: 2 });
  assert.deepEqual(deleted.items, [state.items[1]]);
  assert.ok(updateMemoryPreview(deleted, request).error);
  assert.equal(fixtureMemories().length, 2);
});

test("unknown operation or ID fails closed", () => {
  const state = initial();
  assert.ok(updateMemoryPreview(state, { ...edit("test"), type: "publish" }).error);
  assert.ok(updateMemoryPreview(state, { ...edit("test"), id: "unknown" }).error);
  assert.equal(updateMemoryPreview(state, edit(state.items[0].text)).items, state.items);
});
