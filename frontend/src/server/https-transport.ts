import { Agent, request } from "node:https";
import { createSecureContext } from "node:tls";
import type { Assistant } from "./bff";

type Trust = { ca: string; cert: string; key: string };
type Call = { method: "GET" | "POST"; headers?: Record<string, string>; body?: string };

const maxResponse = 256 * 1024;
const maxRequest = 16 * 1024;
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
        signal: AbortSignal.timeout(timeoutMs),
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

export function createAssistant(send: ReturnType<typeof createHttpsTransport>): Assistant {
  return {
    async list({ assertion, resource }) {
      if (!/^[\w-]+\.[\w-]+\.[\w-]+$/.test(assertion) || assertion.length > 8192) {
        throw new Error("Invalid caller assertion.");
      }
      const { status, body } = await send("/api/v1/conversations", {
        method: "GET",
        headers: { Authorization: "Bearer " + assertion, "X-Delegation-Resource": resource, Accept: "application/json" },
      });
      if (status === 401 || status === 403) return status;
      if (status !== 200 || !body || typeof body !== "object") throw new Error("Invalid Assistant response.");
      const { items, nextCursor } = body as Record<string, unknown>;
      if (!Array.isArray(items) || (nextCursor !== null && typeof nextCursor !== "string")) {
        throw new Error("Invalid Assistant page.");
      }
      return {
        items: items.map(({ id, status, revision, createdAt, updatedAt }) => {
          if (typeof id !== "string" || (status !== "ACTIVE" && status !== "ARCHIVED")
              || !Number.isSafeInteger(revision) || typeof createdAt !== "string" || typeof updatedAt !== "string") {
            throw new Error("Invalid Assistant conversation.");
          }
          return { id, status, revision, createdAt, updatedAt };
        }),
        nextCursor,
      };
    },
  };
}
