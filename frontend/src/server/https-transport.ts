import { Agent, request } from "node:https";
import { createSecureContext } from "node:tls";
import type { Assistant } from "./bff";

type Trust = { ca: string; cert: string; key: string };
type Call = { method: "GET" | "POST"; headers?: Record<string, string>; body?: string; timeoutMs?: number };

const maxResponse = 256 * 1024;
const maxRequest = 100_000;
const timeoutMs = 3000;

export function createHttpsTransport(origin: string, trust: Trust) {
  const base = new URL(origin);
  if (base.protocol !== "https:" || base.origin !== origin || !trust?.ca || !trust.cert || !trust.key) {
    throw new TypeError("Incomplete HTTPS trust configuration.");
  }
  const secureContext = createSecureContext({ ...trust, minVersion: "TLSv1.2" });
  const agent = new Agent({ secureContext, rejectUnauthorized: true, keepAlive: false, maxSockets: 8 });
  return function send(path: string, call: Call): Promise<{ status: number; body: unknown }> {
    const url = new URL(path, base);
    const bytes = Buffer.byteLength(call.body ?? "");
    if (!path.startsWith("/") || url.origin !== base.origin || url.hash || bytes > maxRequest) {
      return Promise.reject(new Error("Invalid upstream request."));
    }

    return new Promise((resolve, reject) => {
      const failure = () => reject(new Error("Upstream request failed."));
      const outgoing = request(url, {
        method: call.method,
        agent,
        maxHeaderSize: 8192,
        signal: AbortSignal.timeout(Math.min(call.timeoutMs ?? timeoutMs, 12_000)),
        headers: { ...call.headers, ...(call.body === undefined ? {} : { "Content-Length": bytes }) },
      }, incoming => {
        const status = incoming.statusCode ?? 0;
        const contentType = String(incoming.headers["content-type"] ?? "").split(";")[0].trim();
        if (status < 200 || status >= 300) {
          incoming.destroy();
          if (status >= 400 && status <= 599) resolve({ status, body: null });
          else failure();
          return;
        }
        if (status === 204) {
          incoming.resume();
          resolve({ status, body: null });
          return;
        }
        if (contentType !== "application/json") {
          incoming.destroy();
          failure();
          return;
        }
        const chunks: Buffer[] = [];
        let size = 0;
        incoming.on("error", failure);
        incoming.on("aborted", failure);
        incoming.on("data", (chunk: Buffer) => {
          size += chunk.length;
          if (size > maxResponse) {
            incoming.destroy();
            failure();
          } else {
            chunks.push(chunk);
          }
        });
        incoming.on("end", () => {
          try {
            resolve({ status, body: JSON.parse(Buffer.concat(chunks).toString("utf8")) });
          } catch {
            failure();
          }
        });
      });
      outgoing.on("error", failure);
      outgoing.end(call.body);
    });
  };
}

const basePath = "/api/v1/conversations";
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new Error("Invalid Assistant response.");
  return value as Record<string, unknown>;
}

function identifier(value: unknown): string {
  if (typeof value !== "string" || !/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(value)) {
    throw new Error("Invalid Assistant identifier.");
  }
  return value;
}
function instant(value: unknown): string {
  if (typeof value !== "string" || value.length > 40 || !Number.isFinite(Date.parse(value))) throw new Error("Invalid Assistant date.");
  return value;
}
function counter(value: unknown): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 1) throw new Error("Invalid Assistant counter.");
  return value;
}
function conversation(value: unknown) {
  const row = object(value);
  if (row.status !== "ACTIVE" && row.status !== "ARCHIVED") throw new Error("Invalid Assistant conversation.");
  return { id: identifier(row.id), status: row.status, revision: counter(row.revision),
    createdAt: instant(row.createdAt), updatedAt: instant(row.updatedAt) };
}
function message(value: unknown) {
  const row = object(value);
  if ((row.role !== "USER" && row.role !== "ASSISTANT") || typeof row.text !== "string" || Buffer.byteLength(row.text) > 16384) {
    throw new Error("Invalid Assistant message.");
  }
  return { id: identifier(row.id), position: counter(row.position), role: row.role, text: row.text, createdAt: instant(row.createdAt) };
}
function page(body: unknown, read: (value: unknown) => unknown) {
  const { items, nextCursor } = object(body);
  if (!Array.isArray(items) || items.length > 100 || (nextCursor !== null
      && (typeof nextCursor !== "string" || !/^[\w.-]{1,120}$/.test(nextCursor)))) throw new Error("Invalid Assistant page.");
  return { items: items.map(read), nextCursor };
}

export function createAssistant(send: ReturnType<typeof createHttpsTransport>): Assistant {
  return {
    async execute({ operation, assertion, resource, idempotencyKey, text, cursor }) {
      if (!/^[\w-]+\.[\w-]+\.[\w-]+$/.test(assertion) || assertion.length > 4096) {
        throw new Error("Invalid caller assertion.");
      }
      const collection = operation.startsWith("conversation.");
      const path = collection ? basePath : basePath + "/" + identifier(resource) + "/messages";
      const headers: Record<string, string> = { Authorization: "Bearer " + assertion, Accept: "application/json" };
      if (collection) headers["X-Delegation-Resource"] = resource;
      if (idempotencyKey !== undefined) headers["Idempotency-Key"] = idempotencyKey;
      if (text !== undefined) {
        headers["Content-Type"] = "application/json";
        headers.Prefer = "respond-with-generation";
      }
      const method = operation.endsWith(".create") ? "POST" : "GET";
      const { status, body } = await send(path + (operation === "message.list" ? "?limit=10" + (cursor ? "&cursor=" + encodeURIComponent(cursor) : "") : cursor ? "?cursor=" + encodeURIComponent(cursor) : ""), {
        method, headers, timeoutMs: text === undefined ? undefined : 12_000, body: text === undefined ? undefined : JSON.stringify({ text }),
      });
      if (status !== (method === "GET" ? 200 : 201)) return { status: status >= 200 && status < 300 ? 503 : status };
      const read = collection ? conversation : message;
      if (operation === "message.create") {
        const raw = object(body);
        const user = message(raw.user);
        const state = raw.generationState;
        if (user.role !== "USER" || user.text !== text
            || (state !== "completed" && state !== "pending" && state !== "failed" && state !== "uncertain")) {
          throw new Error("Invalid generation receipt.");
        }
        const reply = state === "completed" ? message(raw.reply) : null;
        if ((reply && (reply.role !== "ASSISTANT" || reply.position <= user.position || reply.id === user.id))
            || (!reply && raw.reply !== null)) throw new Error("Invalid generation reply.");
        return { status, body: { user, generationState: state, reply } };
      }
      return { status, body: method === "GET" ? page(body, read) : read(body) };
    },
  };
}
