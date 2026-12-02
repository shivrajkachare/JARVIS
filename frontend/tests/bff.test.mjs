import { createHash } from "node:crypto";
import assert from "node:assert/strict";
import test from "node:test";
import { createBff } from "../src/server/bff.ts";
import { createAssistant, createHttpsTransport } from "../src/server/https-transport.ts";

const origin = "https://web.example.test";
const issuer = "https://identity.example.test";
const request = (path, { method = "GET", cookie, from, headers, body } = {}) => new Request(origin + path, {
  method, body, headers: { ...headers, ...(cookie && { cookie }), ...(from && { origin: from }) },
});
const cookie = (response, name) => response.headers.getSetCookie().find(value => value.startsWith(name)).split(";")[0];

function fixture(options = {}) {
  let time = 1_000_000;
  let challenge;
  const flows = new Map();
  const sessions = new Map();
  const redeemed = new Set();
  const assertions = new Map();
  const mutations = new Map();
  const conversationId = "c63b8f0e-90a2-49c0-90cc-833039ef2ef0";
  const date = "2026-12-02T10:00:00Z";
  const messageId = "943cd548-d41f-4e03-9864-4c740192ed32";
  const calls = { redeem: 0, rotate: 0, logout: 0, list: 0 };
  const tokens = suffix => ({ access: "access-" + suffix, refresh: "refresh-" + suffix, accessExpires: time + 60_000 });
  let queue = Promise.resolve();
  const store = {
    async saveFlow(id, data) { flows.set(id, data); },
    async consumeFlow(id, state) {
      const data = flows.get(id);
      if (data?.state === state) {
        flows.delete(id);
        return data;
      }
    },
    async saveSession(id, data) { sessions.set(id, data); },
    withSession(id, action) {
      const result = queue.then(async () => {
        const value = sessions.get(id);
        if (!value) return;
        const { next, response } = await action(value);
        if (next) sessions.set(id, next);
        else sessions.delete(id);
        return response;
      });
      queue = result.catch(() => undefined);
      return result;
    },
  };
  const identity = {
    authorizationUrl(input) {
      assert.equal(input.clientId, "next-bff");
      assert.equal(input.redirectUri, origin + "/api/auth/callback");
      assert.equal(input.audience, "assistant");
      assert.deepEqual(input.scopes, ["conversation.read"]);
      assert.equal(input.codeChallengeMethod, "S256");
      assert.equal(input.responseType, "code");
      challenge = input.codeChallenge;
      const url = new URL(issuer + "/oauth2/authorize");
      url.searchParams.set("state", input.state);
      url.searchParams.set("code_challenge", challenge);
      return url;
    },
    async redeem(input) {
      calls.redeem++;
      assert.equal(input.redirectUri, origin + "/api/auth/callback");
      assert.equal(createHash("sha256").update(input.verifier).digest("base64url"), challenge);
      if (redeemed.has(input.code)) return;
      redeemed.add(input.code);
      return tokens("one");
    },
    async rotate(refresh) {
      calls.rotate++;
      assert.equal(refresh, "refresh-one");
      if (options.refreshFails) throw new Error("private upstream hint");
      return tokens("two");
    },
    async current() { return !options.revoked; },
    async logout(access) {
      calls.logout++;
      assert.match(access, /^access-(one|two)$/);
      return !options.logoutFails;
    },
    async issueCallerAssertion(input) {
      assert.match(input.access, /^access-(one|two)$/);
      assert.equal(input.clientId, "next-bff");
      assert.equal(input.actor, "nextjs-bff");
      assert.equal(input.audience, "assistant-conversation");
      assert.ok(["conversation.list", "conversation.create", "message.list", "message.create"].includes(input.operation));
      assert.match(input.resource, /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/);
      if (options.denied) return;
      const assertion = "fixture.assertion." + crypto.randomUUID();
      assertions.set(assertion, input);
      return assertion;
    },
  };
  const assistant = createAssistant(async (path, init) => {
    calls.list++;
    const token = init.headers.Authorization.slice("Bearer ".length);
    const { operation, resource } = assertions.get(token);
    assertions.delete(token);
    if (operation.startsWith("conversation.")) {
      assert.ok(path.startsWith("/api/v1/conversations"));
      assert.equal(resource, init.headers["X-Delegation-Resource"]);
    } else {
      assert.equal(resource, conversationId);
      assert.ok(path.startsWith("/api/v1/conversations/" + conversationId + "/messages"));
      assert.equal(init.headers["X-Delegation-Resource"], undefined);
    }
    if (options.backendFails) throw new Error("private upstream hint");
    if (operation === "conversation.list") return { status: 200, body: { items: [], nextCursor: null, private: "discarded" } };
    const message = { id: messageId, position: 1, role: "USER", text: "hello", createdAt: date };
    if (operation === "message.list") return { status: 200, body: { items: [message], nextCursor: null } };
    assert.equal(init.method, "POST");
    const key = init.headers["Idempotency-Key"];
    assert.ok(key);
    if (operation === "message.create") assert.equal(init.headers.Prefer, "respond-with-generation");
    if (!mutations.has(key)) mutations.set(key, operation === "conversation.create"
      ? { id: conversationId, status: "ACTIVE", revision: 1, createdAt: date, updatedAt: date }
      : { user: { ...message, text: JSON.parse(init.body).text }, generationState: options.generationState ?? "completed",
        reply: options.generationState ? null : { ...message, id: crypto.randomUUID(), position: 2,
          role: "ASSISTANT", text: "Synthetic test reply" } });
    return { status: 201, body: mutations.get(key) };
  });
  const config = { origin, issuer, clientId: "next-bff", audience: "assistant",
    scopes: ["conversation.read"], assistant, identity, store, now: () => time };
  const bff = createBff(config);
  async function begin() {
    const login = await bff.login(request("/api/auth/login", { method: "POST", from: origin }));
    assert.equal(login.status, 303);
    assert.match(login.headers.get("set-cookie"), /Path=\/; Max-Age=300; Secure; HttpOnly; SameSite=Lax/);
    const state = new URL(login.headers.get("location")).searchParams.get("state");
    return { cookie: cookie(login, "__Host-jarvis-flow"), path: "/api/auth/callback?code=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa%3D&state=" + state };
  }
  async function signIn() {
    const flow = await begin();
    const result = await bff.callback(request(flow.path, flow));
    assert.equal(result.status, 303);
    assert.equal(result.headers.get("location"), origin + "/");
    assert.match(result.headers.getSetCookie()[1], /Path=\/; Max-Age=900; Secure; HttpOnly; SameSite=Lax/);
    assert.doesNotMatch(result.headers.getSetCookie().join(" "), /access-one|refresh-one/);
    return cookie(result, "__Host-jarvis-session");
  }
  return { bff, config, begin, signIn, calls, mutations, conversationId, advance: ms => { time += ms; } };
}

test("PKCE sign-in uses a server session and a fresh fixed assertion for each Assistant request", async () => {
  const f = fixture();
  const cookie = await f.signIn();
  for (let i = 0; i < 2; i++) {
    const result = await f.bff.list(request("/api/v1/conversations", {
      cookie, headers: { authorization: "Bearer forged", "x-delegation-resource": "forged", "x-user-id": "forged" },
    }));
    assert.equal(result.status, 200);
    assert.deepEqual(await result.json(), { items: [], nextCursor: null });
  }
  assert.equal(f.calls.list, 2);
});

test("invalid, expired, duplicate and concurrently replayed state cannot redeem", async () => {
  const f = fixture();
  const flow = await f.begin();
  for (const path of [flow.path.replace(/state=.*/, "state=" + "x".repeat(43)), flow.path + "&state=duplicate"]) {
    assert.equal((await f.bff.callback(request(path, flow))).status, 400);
  }
  const results = await Promise.all([1, 2].map(() => f.bff.callback(request(flow.path, flow))));
  assert.deepEqual(results.map(value => value.status).sort(), [303, 400]);
  const stale = await f.begin();
  f.advance(300_000);
  assert.equal((await f.bff.callback(request(stale.path, stale))).status, 400);
  assert.equal(f.calls.redeem, 1);
});

test("login and logout require exact origin; logout also requires session CSRF", async () => {
  const f = fixture();
  assert.equal((await f.bff.login(request("/api/auth/login", { method: "POST", from: "https://else.test" }))).status, 403);
  const cookie = await f.signIn();
  const session = await f.bff.session(request("/api/auth/session", { cookie }));
  const { csrfToken } = await session.json();
  const logout = input => f.bff.logout(request("/api/auth/logout", { method: "POST", cookie, ...input }));
  assert.equal((await logout({ from: origin })).status, 403);
  assert.equal((await logout({ headers: { "x-csrf-token": csrfToken } })).status, 403);
  assert.equal(f.calls.logout, 0);
  const response = await logout({ from: origin, headers: { "x-csrf-token": csrfToken } });
  assert.equal(response.status, 204);
  assert.match(response.headers.get("set-cookie"), /Max-Age=0/);
  assert.equal((await f.bff.session(request("/api/auth/session", { cookie }))).status, 401);
});

test("expired and forged sessions are denied without upstream calls", async () => {
  const f = fixture();
  const cookie = await f.signIn();
  assert.equal((await f.bff.list(request("/api/v1/conversations", { headers: { authorization: "Bearer forged" } }))).status, 401);
  f.advance(900_000);
  assert.equal((await f.bff.list(request("/api/v1/conversations", { cookie }))).status, 401);
  assert.equal(f.calls.list + f.calls.rotate, 0);
});

test("concurrent access expiry rotates once; refresh failure discards local authorization", async () => {
  for (const refreshFails of [false, true]) {
    const f = fixture({ refreshFails });
    const cookie = await f.signIn();
    f.advance(60_000);
    const results = await Promise.all([1, 2].map(() => f.bff.session(request("/api/auth/session", { cookie }))));
    assert.deepEqual(results.map(value => value.status), refreshFails ? [401, 401] : [200, 200]);
    assert.equal(f.calls.rotate, 1);
    if (refreshFails) assert.doesNotMatch(await results[0].text(), /private upstream hint/);
  }
});

test("missing adapters, incomplete trust and non-HTTPS deployment fail closed", async () => {
  const { config } = fixture();
  for (const bff of [createBff(), createBff({ ...config, store: undefined }), createBff({ ...config, origin: "http://web.example.test" })]) {
    for (const handler of Object.values(bff)) assert.equal((await handler(request("/"))).status, 503);
  }
  assert.throws(() => createHttpsTransport(issuer, {}), /Incomplete HTTPS trust/);
});

test("Identity denial and unavailable Assistant return sanitized problems", async () => {
  for (const options of [{ denied: true }, { backendFails: true }]) {
    const f = fixture(options);
    const cookie = await f.signIn();
    const result = await f.bff.list(request("/api/v1/conversations", { cookie }));
    assert.equal(result.status, options.denied ? 403 : 503);
    assert.equal(result.headers.get("content-type"), "application/problem+json");
    assert.equal(result.headers.get("cache-control"), "no-store");
    assert.doesNotMatch(await result.text(), /private upstream hint|access-one/);
    assert.equal(f.calls.list, options.denied ? 0 : 1);
  }
});

test("unconfirmed Identity logout still deletes the local session", async () => {
  const f = fixture({ logoutFails: true });
  const cookie = await f.signIn();
  const { csrfToken } = await (await f.bff.session(request("/api/auth/session", { cookie }))).json();
  const result = await f.bff.logout(request("/api/auth/logout", {
    method: "POST", cookie, from: origin, headers: { "x-csrf-token": csrfToken },
  }));
  assert.equal(result.status, 503);
  assert.match(result.headers.get("set-cookie"), /Max-Age=0/);
  assert.equal((await f.bff.session(request("/api/auth/session", { cookie }))).status, 401);
});

test("token client sends confidential OAuth requests to its configured endpoint only", async () => {
  const { createTokenClient } = await import("../src/server/identity-token-client.ts");
  const requests = [];
  const synthetic = "x".repeat(43);
  const token = createTokenClient(async (path, call) => {
    assert.equal(path, "/oauth2/token");
    assert.equal(call.headers.Authorization, "Basic " + Buffer.from("next-bff:" + synthetic).toString("base64"));
    requests.push(Object.fromEntries(new URLSearchParams(call.body)));
    return { status: 200, body: { token_type: "Bearer", access_token: "access", refresh_token: "refresh", expires_in: 60 } };
  }, "/oauth2/token", "next-bff", synthetic, () => 100);
  assert.deepEqual(await token.redeem({ code: "code", verifier: "verifier", redirectUri: origin + "/api/auth/callback" }),
    { access: "access", refresh: "refresh", accessExpires: 60_100 });
  await token.rotate("refresh");
  assert.deepEqual(requests, [
    { grant_type: "authorization_code", code: "code", code_verifier: "verifier", redirect_uri: origin + "/api/auth/callback" },
    { grant_type: "refresh_token", refresh_token: "refresh" },
  ]);
  assert.throws(() => createTokenClient(() => {}, "//else.test", "next-bff", synthetic));
});

test("Identity wire adapter pins OAuth parameters and never sends browser actor or subject", async () => {
  const { createIdentity } = await import("../src/server/identity-client.ts");
  const calls = [];
  const client = createIdentity(async (path, call) => {
    calls.push([path, call.headers.Authorization, Object.fromEntries(new URLSearchParams(call.body))]);
    return path.endsWith("assistant-assertions")
      ? { status: 200, body: { assertion: "a.b.c" } }
      : { status: 204, body: null };
  }, issuer, "next-bff", "x".repeat(43));
  const url = client.authorizationUrl({ clientId: "next-bff", redirectUri: origin + "/api/auth/callback",
    audience: "assistant", scopes: ["conversation.read"], state: "state", codeChallenge: "challenge",
    codeChallengeMethod: "S256", responseType: "code" });
  assert.equal(url.pathname, "/oauth2/authorize");
  assert.equal(url.searchParams.get("audience"), "assistant");
  assert.equal(url.searchParams.get("code_challenge_method"), "S256");
  assert.equal(await client.current("access"), true);
  assert.equal(await client.issueCallerAssertion({ access: "access", clientId: "next-bff", actor: "nextjs-bff",
    audience: "assistant-conversation", operation: "conversation.list", resource: "fixed" }), "a.b.c");
  assert.equal(await client.logout("access"), true);
  assert.deepEqual(calls, [
    ["/api/v1/auth/session/current", "Bearer access", { operation: "conversation.list" }],
    ["/api/v1/auth/assistant-assertions", "Bearer access", { operation: "conversation.list", resource: "fixed" }],
    ["/api/v1/auth/session/logout", "Bearer access", {}],
  ]);
});

test("revoked sessions no longer return a CSRF token", async () => {
  const f = fixture({ revoked: true });
  const cookie = await f.signIn();
  const result = await f.bff.session(request("/api/auth/session", { cookie }));
  assert.equal(result.status, 401);
  assert.equal((await result.json()).csrfToken, undefined);
});

test("authenticated chat binds assertions to operation and resource and preserves idempotency on retry", async () => {
  const f = fixture();
  const cookie = await f.signIn();
  const { csrfToken } = await (await f.bff.session(request("/api/auth/session", { cookie }))).json();
  const post = { method: "POST", from: origin, cookie,
    headers: { "x-csrf-token": csrfToken, "idempotency-key": crypto.randomUUID() } };
  const created = await f.bff.create(request("/api/v1/conversations", { ...post, body: "" }));
  assert.equal(created.status, 201);
  assert.equal((await created.json()).id, f.conversationId);
  const path = "/api/v1/conversations/" + f.conversationId + "/messages";
  const options = { ...post, headers: { ...post.headers, "content-type": "application/json", "idempotency-key": crypto.randomUUID() },
    body: JSON.stringify({ text: "hello" }) };
  const a = await f.bff.append(request(path, options), f.conversationId);
  const b = await f.bff.append(request(path, options), f.conversationId);
  assert.equal(a.status, 201);
  assert.equal(b.status, 201);
  const turn = await a.json();
  assert.deepEqual(turn, await b.json());
  assert.equal(turn.generationState, "completed");
  assert.equal(turn.reply.role, "ASSISTANT");
  assert.equal(f.mutations.size, 2);
  assert.equal((await f.bff.history(request(path, { cookie }), f.conversationId)).status, 200);
  assert.equal((await f.bff.append(request(path, { ...options, headers: { ...options.headers, "x-csrf-token": "bad" } }),
    f.conversationId)).status, 403);
  assert.equal((await f.bff.append(request(path, options), "forged")).status, 400);
  assert.equal((await f.bff.append(request(path, { ...options, body: JSON.stringify({ text: "hello", role: "ASSISTANT" }) }),
    f.conversationId)).status, 400);
  assert.equal(f.calls.list, 4);
});

test("durable adapter encrypts session records, serializes claims and fails closed on uncertain commit", async () => {
  const { durableSecurityStore } = await import("../src/server/durable-security-store.ts");
  let stored;
  let claimOwner;
  let rejectCommit = false;
  const records = {
    async saveSession(_id, payload) { stored = payload; },
    async claim(_id, owner) {
      if (!stored) return { status: "missing" };
      if (claimOwner) return { status: "busy" };
      claimOwner = owner;
      return { status: "claimed", payload: stored };
    },
    async finish(_id, owner, payload) {
      assert.equal(owner, claimOwner);
      if (rejectCommit) return false;
      stored = payload;
      claimOwner = undefined;
      return true;
    },
  };
  const store = durableSecurityStore(records, Buffer.alloc(32, 7));
  const id = "a".repeat(64);
  await store.saveSession(id, { refresh: "synthetic-before", expires: Date.now() + 900_000 });
  assert.doesNotMatch(stored, /synthetic-before/);
  const first = store.withSession(id, async session => {
    await new Promise(resolve => setTimeout(resolve, 15));
    assert.equal(session.refresh, "synthetic-before");
    return { next: { ...session, refresh: "synthetic-after" }, response: new Response(null, { status: 204 }) };
  });
  const second = store.withSession(id, async session => {
    assert.equal(session.refresh, "synthetic-after");
    return { next: session, response: new Response(null, { status: 204 }) };
  });
  assert.deepEqual((await Promise.all([first, second])).map(result => result.status), [204, 204]);
  rejectCommit = true;
  await assert.rejects(store.withSession(id, async () => ({ response: new Response(null, { status: 204 }) })), /not confirmed/);
  assert.ok(claimOwner);
});
