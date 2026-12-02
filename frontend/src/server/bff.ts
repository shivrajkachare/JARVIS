import { createHash, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";

const flowCookie = "__Host-jarvis-flow";
const sessionCookie = "__Host-jarvis-session";
const flowSeconds = 300;
const sessionSeconds = 900;
const opaque = () => randomBytes(32).toString("base64url");
const digest = (value: string) => createHash("sha256").update(value).digest();
const key = (value: string) => digest(value).toString("hex");
const matches = (left: string, right: string) => timingSafeEqual(digest(left), digest(right));

export type Operation = "conversation.list" | "conversation.create" | "message.list" | "message.create";
export type AssistantRequest = { operation: Operation; resource: string; assertion: string; idempotencyKey?: string; text?: string; cursor?: string };

type Flow = { state: string; verifier: string; issuer: string; expires: number };
type Tokens = { access: string; refresh: string; accessExpires: number };
type Session = Tokens & { csrf: string; expires: number };
type Outcome = { next?: Session; response: Response };
type OAuthRequest = {
  clientId: string;
  redirectUri: string;
  audience: string;
  scopes: readonly string[];
  state: string;
  codeChallenge: string;
  codeChallengeMethod: "S256";
  responseType: "code";
};

// The store must atomically consume matching flows and serialize each session transaction.
// An outcome without next deletes the session. Return the response only after commit.
export interface SecurityStore {
  saveFlow(id: string, flow: Flow): Promise<void>;
  consumeFlow(id: string, state: string): Promise<Flow | undefined>;
  saveSession(id: string, session: Session): Promise<void>;
  withSession(id: string, operation: (session: Session) => Promise<Outcome>): Promise<Response | undefined>;
}

// Identity has Java application ports. Bind URLs and wire formats only after endpoint acceptance.
export interface Identity {
  authorizationUrl(request: OAuthRequest): URL;
  redeem(request: { code: string; verifier: string; redirectUri: string }): Promise<Tokens | undefined>;
  rotate(refresh: string): Promise<Tokens | undefined>;
  logout(access: string): Promise<boolean>;
  current(access: string): Promise<boolean>;
  issueCallerAssertion(request: {
    access: string; clientId: string; actor: "nextjs-bff"; audience: "assistant-conversation";
    operation: Operation; resource: string;
  }): Promise<string | undefined>;
}

export interface Assistant {
  execute(request: AssistantRequest): Promise<{ status: number; body?: unknown }>;
}

type Config = {
  origin: string;
  issuer: string;
  clientId: string;
  audience: string;
  scopes: readonly string[];
  identity: Identity;
  assistant: Assistant;
  store: SecurityStore;
  now?: () => number;
};

function https(value: string) {
  const url = new URL(value);
  if (url.protocol !== "https:" || url.username || url.password || url.search || url.hash) {
    throw new TypeError("Invalid BFF HTTPS configuration.");
  }
  return url;
}

function cookie(name: string, value: string, seconds: number) {
  return `${name}=${value}; Path=/; Max-Age=${seconds}; Secure; HttpOnly; SameSite=Lax`;
}

function readCookie(request: Request, name: string) {
  const values = (request.headers.get("cookie") ?? "").split(";").map(part => part.trim())
    .filter(part => part.startsWith(name + "=")).map(part => part.slice(name.length + 1));
  return values.length === 1 && /^[\w-]{43}$/.test(values[0]) ? values[0] : "";
}

function response(status: number, body?: unknown, extra?: HeadersInit) {
  const headers = new Headers(extra);
  headers.set("Cache-Control", "no-store");
  headers.set("Referrer-Policy", "no-referrer");
  return body === undefined ? new Response(null, { status, headers }) : Response.json(body, { status, headers });
}

export function unavailable() {
  return problem(503, "BACKEND_AUTH_NOT_CONFIGURED", "Authenticated access is unavailable.");
}

function problem(status: number, code: string, detail: string) {
  const requestId = randomUUID();
  const title = { 400: "Invalid request", 404: "Not found", 409: "Conflict", 401: "Unauthorized", 403: "Forbidden", 503: "Backend unavailable" }[status];
  return response(status, {
    type: `urn:jarvis:problem:${code.toLowerCase().replaceAll("_", "-")}`,
    title, status, code, detail, requestId, instance: `urn:uuid:${requestId}`,
  }, {
    "Content-Type": "application/problem+json", "X-Request-Id": requestId, "X-Correlation-Id": randomUUID(),
  });
}

const unauthorized = () => problem(401, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
const forbidden = () => problem(403, "ACCESS_DENIED", "The request was denied.");
const invalidCallback = () => problem(400, "INVALID_OAUTH_CALLBACK", "Start a new sign-in attempt.");

function usable(tokens: Tokens | undefined, now: number): tokens is Tokens {
  return !!tokens && [tokens.access, tokens.refresh].every(value =>
    typeof value === "string" && /^[\w.-]{1,8192}$/.test(value)
  ) && Number.isSafeInteger(tokens.accessExpires) && tokens.accessExpires > now
    && tokens.accessExpires <= now + 300_000;
}

type Handler = (request: Request, resource?: string) => Response | Promise<Response>;
type Handlers = Record<"login" | "callback" | "session" | "logout" | "list" | "create" | "history" | "append", Handler>;
const uuid4 = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;

async function readBody(request: Request, limit: number) {
  if (!request.body) return Buffer.alloc(0);
  const reader = request.body.getReader();
  try {
    const chunks: Uint8Array[] = [];
    let size = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return Buffer.concat(chunks, size);
      size += value.length;
      if (size > limit) {
        await reader.cancel();
        return;
      }
      chunks.push(value);
    }
  } catch {
    return;
  } finally {
    reader.releaseLock();
  }
}

async function readMessage(request: Request) {
  if (request.headers.get("content-type")?.split(";")[0].trim() !== "application/json") return;
  const bytes = await readBody(request, 100000);
  if (!bytes) return;
  try {
    const value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
    if (value && Object.keys(value).length === 1 && typeof value.text === "string" && value.text.trim()
        && Buffer.byteLength(value.text) <= 16384 && !value.text.includes("\0")) return value.text as string;
  } catch {
    return;
  }
}

export function createBff(config?: Config): Handlers {
  const handlers = { login: unavailable, callback: unavailable, session: unavailable, logout: unavailable, list: unavailable, create: unavailable, history: unavailable, append: unavailable };
  if (!config?.identity || !config.assistant || !config.store || !config.clientId
      || !config.audience || !config.scopes?.length) return handlers;
  const { identity, assistant, store, origin, issuer, clientId, audience, scopes, now = Date.now } = config;
  let issuerOrigin: string;
  try {
    if (https(origin).origin !== origin) return handlers;
    issuerOrigin = https(issuer).origin;
  } catch {
    return handlers;
  }
  const redirectUri = origin + "/api/auth/callback";

  function guard(handler: (request: Request) => Promise<Response>) {
    return async (request: Request) => {
      try {
        if (new URL(request.url).origin !== origin) return forbidden();
        return await handler(request);
      } catch {
        return problem(503, "BACKEND_UNAVAILABLE", "Authenticated access is unavailable.");
      }
    };
  }

  function protectedRequest(request: Request, handler: (session: Session) => Promise<Outcome>, oauthCallback = false) {
    const suppliedOrigin = request.headers.get("origin");
    if (!oauthCallback && ((suppliedOrigin !== null && suppliedOrigin !== origin) || request.headers.get("sec-fetch-site") === "cross-site")) {
      return Promise.resolve(forbidden());
    }
    const id = readCookie(request, sessionCookie);
    if (!id) return Promise.resolve(unauthorized());
    return store.withSession(key(id), async session => {
      if (session.expires <= now()) return { response: unauthorized() };
      return handler(session);
    }).then(result => result ?? unauthorized());
  }

  async function current(session: Session) {
    if (session.accessExpires > now()) return session;
    const rotated = await identity.rotate(session.refresh).catch(() => undefined);
    if (!usable(rotated, now()) || rotated.refresh === session.refresh || session.expires <= now()) return;
    return { ...session, ...rotated };
  }

  return {
    login: guard(async request => {
      if (request.method !== "POST" || request.headers.get("origin") !== origin) return forbidden();
      // A signed-in browser must log out before it replaces its local session.
      if (readCookie(request, sessionCookie)) {
        const active = await protectedRequest(request, async session => ({ next: session, response: forbidden() }));
        if (active.status === 403) return active;
      }
      const flow = { state: opaque(), verifier: opaque(), issuer, expires: now() + flowSeconds * 1000 };
      const target = identity.authorizationUrl({
        clientId, redirectUri, audience, scopes, state: flow.state,
        codeChallenge: digest(flow.verifier).toString("base64url"),
        codeChallengeMethod: "S256", responseType: "code",
      });
      if (target.origin !== issuerOrigin || target.username || target.password || target.hash) return unavailable();
      const id = opaque();
      await store.saveFlow(key(id), flow);
      return response(303, undefined, { Location: target.href, "Set-Cookie": cookie(flowCookie, id, flowSeconds) });
    }),
    callback: guard(async request => {
      const params = new URL(request.url).searchParams;
      const [state] = params.getAll("state");
      const id = readCookie(request, flowCookie);
      if (request.method !== "GET" || !id || !state || !/^[\w-]{43}$/.test(state)
          || params.getAll("state").length !== 1) return invalidCallback();
      const flow = await store.consumeFlow(key(id), state);
      if (!flow || !matches(flow.state, state) || flow.expires <= now() || flow.issuer !== issuer) return invalidCallback();
      const issuers = params.getAll("iss");
      const codes = params.getAll("code");
      if (params.has("error") || issuers.length > 1 || (issuers.length && issuers[0] !== issuer)
          || codes.length !== 1 || !/^[A-Za-z0-9_=-]{32,256}$/.test(codes[0])) return invalidCallback();
      const prior = readCookie(request, sessionCookie);
      if (prior) {
        const active = await protectedRequest(request, async session => ({ next: session, response: forbidden() }), true);
        if (active.status === 403) return active;
      }
      const tokens = await identity.redeem({ code: codes[0], verifier: flow.verifier, redirectUri });
      if (!usable(tokens, now())) return unauthorized();
      const sessionId = opaque();
      await store.saveSession(key(sessionId), { ...tokens, csrf: opaque(), expires: now() + sessionSeconds * 1000 });
      const headers = new Headers({ Location: origin + "/" });
      headers.append("Set-Cookie", cookie(flowCookie, "", 0));
      headers.append("Set-Cookie", cookie(sessionCookie, sessionId, sessionSeconds));
      return response(303, undefined, headers);
    }),
    session: guard(request => request.method !== "GET" ? Promise.resolve(forbidden()) : protectedRequest(request, async session => {
      const active = await current(session);
      if (!active) return { response: unauthorized() };
      try {
        return await identity.current(active.access)
          ? { next: active, response: response(200, { csrfToken: active.csrf }) } : { response: unauthorized() };
      } catch {
        return { next: active, response: problem(503, "BACKEND_UNAVAILABLE", "Authenticated access is unavailable.") };
      }
    })),
    logout: guard(async request => {
      if (request.method !== "POST" || request.headers.get("origin") !== origin) return forbidden();
      const result = await protectedRequest(request, async session => {
        const csrf = request.headers.get("x-csrf-token") ?? "";
        if (!/^[\w-]{43}$/.test(csrf) || !matches(csrf, session.csrf)) {
          return { next: session, response: forbidden() };
        }
        const active = await current(session);
        const revoked = active && await identity.logout(active.access).catch(() => false);
        return { response: revoked ? response(204) : problem(503, "LOGOUT_UNCONFIRMED", "Identity logout could not be confirmed.") };
      });
      if (result.status !== 403) result.headers.set("Set-Cookie", cookie(sessionCookie, "", 0));
      return result;
    }),
    list: operation("conversation.list"),
    create: operation("conversation.create"),
    history: operation("message.list"),
    append: operation("message.create"),
  };

  function operation(operation: Operation): Handler {
    const mutation = operation.endsWith(".create");
    return (request, target) => guard(async request => {
      if (request.method !== (mutation ? "POST" : "GET")) return forbidden();
      return protectedRequest(request, async session => {
        const denied = (status: number, code: string) => ({
          next: session, response: problem(status, code, "The request could not be completed."),
        });
        const csrf = request.headers.get("x-csrf-token") ?? "";
        if (mutation && (request.headers.get("origin") !== origin || !/^[\w-]{43}$/.test(csrf)
            || !matches(csrf, session.csrf))) return { next: session, response: forbidden() };
        if (operation.startsWith("message.") && (!target || !uuid4.test(target))) return denied(400, "INVALID_RESOURCE");
        const idempotencyKey = mutation ? request.headers.get("idempotency-key") ?? "" : undefined;
        if (mutation && !/^[\w-]{16,128}$/.test(idempotencyKey ?? "")) return denied(400, "INVALID_IDEMPOTENCY_KEY");
        if (operation === "conversation.create" && (await readBody(request, 0))?.length !== 0) return denied(400, "INVALID_BODY");
        const text = operation === "message.create" ? await readMessage(request) : undefined;
        if (operation === "message.create" && text === undefined) return denied(400, "INVALID_MESSAGE");
        const params = new URL(request.url).searchParams;
        const cursor = params.get("cursor") ?? undefined;
        const invalidQuery = [...params.keys()].some(name => name !== "cursor") || params.getAll("cursor").length > 1
          || (cursor !== undefined && (mutation || !/^[\w.-]{1,120}$/.test(cursor)));
        if (invalidQuery) return denied(400, "INVALID_QUERY");
        const active = await current(session);
        if (!active) return { response: unauthorized() };
        const resource = operation.startsWith("message.") ? target! : randomUUID();
        try {
          const assertion = await identity.issueCallerAssertion({
            access: active.access, clientId, actor: "nextjs-bff", audience: "assistant-conversation", operation, resource,
          });
          if (!assertion) return { next: active, response: forbidden() };
          const result = await assistant.execute({ operation, assertion, resource, idempotencyKey, text, cursor });
          switch (result.status) {
            case 200: case 201: return { next: active, response: response(result.status, result.body) };
            case 401: return { next: active, response: unauthorized() };
            case 403: return { next: active, response: forbidden() };
            case 400: case 404: case 409:
              return { next: active, response: problem(result.status, "ASSISTANT_REQUEST_REJECTED", "The conversation request was rejected.") };
            default: throw new Error("Assistant unavailable.");
          }
        } catch {
          return { next: active, response: problem(503, "BACKEND_UNAVAILABLE", "Authenticated access is unavailable.") };
        }
      });
    })(request);
  }
}
