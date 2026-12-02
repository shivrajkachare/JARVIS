import assert from "node:assert/strict";
import test from "node:test";
import { API_MODE, fixtureReply, listConversations, resolveMode } from "../src/lib/assistant-api.mjs";

test("fixture mode is explicit and unavailable in production", () => {
  assert.equal(resolveMode("fixture", "development"), API_MODE.FIXTURE);
  assert.equal(resolveMode("fixture", "production"), "disabled");
  assert.equal(resolveMode(undefined, "development"), "disabled");
  assert.equal(resolveMode("unexpected", "development"), "disabled");
});

test("fixture reply is explicitly labeled and bounded", () => {
  const reply = fixtureReply("hello");
  assert.match(reply, /^Fixture response:/);
  assert.throws(() => fixtureReply("  "), /required/);
});

test("fixture mode does not call a backend", async () => {
  let called = false;
  const result = await listConversations(API_MODE.FIXTURE, async () => { called = true; throw new Error("unexpected"); });
  assert.deepEqual(result, { items: [], nextCursor: null });
  assert.equal(called, false);
});

test("backend failures surface safe problem detail", async () => {
  const result = await listConversations(API_MODE.BACKEND, async () => new Response(
    JSON.stringify({ detail: "Authentication and backend acceptance are not configured." }),
    { status: 503, headers: { "content-type": "application/problem+json" } },
  )).then(() => assert.fail("expected unavailable"), (error) => error);
  assert.match(result.message, /not configured/);
});
