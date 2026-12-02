import { createCipheriv, createDecipheriv, createHash, randomBytes, randomUUID } from "node:crypto";
import { setTimeout } from "node:timers/promises";
import type { SecurityStore } from "./bff";

type Claim = { status: "busy" | "missing" } | { status: "claimed"; payload: string };

// Bind only to an accepted, mutually authenticated Identity-owned storage service port.
export interface IdentitySessionRecords {
  saveFlow(id: string, stateDigest: string, payload: string, expires: number): Promise<void>;
  consumeFlow(id: string, stateDigest: string): Promise<string | undefined>;
  saveSession(id: string, payload: string, expires: number): Promise<void>;
  claim(id: string, owner: string): Promise<Claim>;
  finish(id: string, owner: string, payload: string | null): Promise<boolean>;
}

export function durableSecurityStore(records: IdentitySessionRecords, secret: Uint8Array): SecurityStore {
  if (!records || secret?.byteLength !== 32) throw new TypeError("Missing durable session configuration.");
  const key = Buffer.from(secret);
  const hash = (value: string) => createHash("sha256").update(value).digest("hex");
  function seal(binding: string, value: unknown) {
    const nonce = randomBytes(12);
    const cipher = createCipheriv("aes-256-gcm", key, nonce);
    cipher.setAAD(Buffer.from(binding));
    return Buffer.concat([nonce, cipher.update(JSON.stringify(value)), cipher.final(), cipher.getAuthTag()]).toString("base64url");
  }
  function open<T>(binding: string, payload: string): T {
    const bytes = Buffer.from(payload, "base64url");
    const cipher = createDecipheriv("aes-256-gcm", key, bytes.subarray(0, 12));
    cipher.setAAD(Buffer.from(binding));
    cipher.setAuthTag(bytes.subarray(-16));
    return JSON.parse(Buffer.concat([cipher.update(bytes.subarray(12, -16)), cipher.final()]).toString("utf8"));
  }
  return {
    saveFlow: (id, flow) => records.saveFlow(id, hash(flow.state), seal("flow:" + id, flow), flow.expires),
    async consumeFlow(id, state) {
      const payload = await records.consumeFlow(id, hash(state));
      return payload ? open("flow:" + id, payload) : undefined;
    },
    saveSession: (id, session) => records.saveSession(id, seal("session:" + id, session), session.expires),
    async withSession(id, operation) {
      const owner = randomUUID();
      const deadline = performance.now() + 2000;
      for (;;) {
        const claim = await records.claim(id, owner);
        if (claim.status === "missing") return;
        if (claim.status === "claimed") {
          // An ambiguous refresh or process failure leaves a claim closed until session expiry.
          const outcome = await operation(open("session:" + id, claim.payload));
          if (!await records.finish(id, owner, outcome.next ? seal("session:" + id, outcome.next) : null)) {
            throw new Error("Session update was not confirmed.");
          }
          return outcome.response;
        }
        if (performance.now() >= deadline) throw new Error("Session is busy.");
        await setTimeout(35);
      }
    },
  };
}

export function identitySessionRecords(
  send: ReturnType<typeof import("./https-transport").createHttpsTransport>,
): IdentitySessionRecords {
  async function perform(action: string, id: string, values?: object) {
    return send("/api/v1/auth/browser-state", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action, id, ...values }),
    });
  }
  function confirmed(result: { status: number }) {
    if (result.status !== 204) throw new Error("Identity storage unavailable.");
  }
  return {
    async saveFlow(id, state, payload, expires) { confirmed(await perform("save-flow", id, { state, payload, expires })); },
    async consumeFlow(id, state) {
      const { status, body } = await perform("consume-flow", id, { state });
      if (status === 404) return;
      if (status === 200 && body && typeof body === "object" && "payload" in body && typeof body.payload === "string") {
        return body.payload;
      }
      throw new Error("Identity flow unavailable.");
    },
    async saveSession(id, payload, expires) { confirmed(await perform("save-session", id, { payload, expires })); },
    async claim(id, owner) {
      const { status, body } = await perform("claim", id, { owner });
      if (status === 200 && body && typeof body === "object" && "status" in body) {
        if (body.status === "busy" || body.status === "missing") return { status: body.status };
        if (body.status === "claimed" && "payload" in body && typeof body.payload === "string") {
          return { status: "claimed", payload: body.payload };
        }
      }
      throw new Error("Identity session claim unavailable.");
    },
    async finish(id, owner, payload) {
      const result = await perform("finish", id, { owner, payload });
      if (result.status === 409) return false;
      confirmed(result);
      return true;
    },
  };
}
