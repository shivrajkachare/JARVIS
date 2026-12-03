import test from "node:test";
import assert from "node:assert/strict";
import { samples, updateDesktopPreview as update } from "../src/lib/desktop-preview.mjs";

const idle = () => ({ stage: "idle", sample: null });
test("each sample requires review and explicit approval before simulation", () => {
  for (const { id } of samples) {
    const review = update(idle(), { type: "review", id });
    assert.deepEqual(review, { stage: "review", sample: id });
    assert.equal(update(review, { type: "simulate" }), review);
    const approved = update(review, { type: "approve" });
    assert.equal(update(approved, { type: "simulate" }).stage, "simulated");
  }
});
test("rejection cannot simulate or approve without reset", () => {
  const rejected = update(update(idle(), { type: "review", id: "file" }), { type: "reject" });
  assert.equal(rejected.stage, "rejected");
  for (const type of ["approve", "simulate"]) assert.equal(update(rejected, { type }), rejected);
  assert.deepEqual(update(rejected, { type: "reset" }), idle());
});
test("unknown sample and out-of-order actions do not advance", () => {
  const state = idle();
  assert.equal(update(state, { type: "review", id: "shell" }), state);
  for (const type of ["approve", "reject", "simulate"]) assert.equal(update(state, { type }), state);
});
test("review cannot be replaced or repeated without reset", () => {
  const review = update(idle(), { type: "review", id: "screen" });
  assert.equal(update(review, { type: "review", id: "file" }), review);
  const done = update(update(review, { type: "approve" }), { type: "simulate" });
  assert.equal(update(done, { type: "simulate" }), done);
  assert.deepEqual(update(done, { type: "reset" }), idle());
});
