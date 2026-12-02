import type { Identity } from "./bff";
import type { createHttpsTransport } from "./https-transport";
import { createTokenClient } from "./identity-token-client.ts";

export function createIdentity(send: ReturnType<typeof createHttpsTransport>, issuer: string,
  clientId: string, secret: string): Identity {
  const authorize = new URL(issuer.replace(/\/$/, "") + "/oauth2/authorize");
  if (authorize.protocol !== "https:" || authorize.username || authorize.password || authorize.search || authorize.hash) {
    throw new TypeError("Invalid Identity issuer.");
  }

  const form = (access: string, fields: Record<string, string> = {}) => ({
    method: "POST" as const,
    headers: { Authorization: "Bearer " + access, "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(fields).toString(),
  });
  async function decision(path: string, access: string, fields?: Record<string, string>) {
    const { status } = await send(path, form(access, fields));
    if (status === 204) return true;
    if (status === 401 || status === 403) return false;
    throw new Error("Identity decision unavailable.");
  }

  return {
    ...createTokenClient(send, "/oauth2/token", clientId, secret),
    authorizationUrl(input) {
      if (input.clientId !== clientId) throw new Error("Unexpected OAuth client.");
      const target = new URL(authorize);
      target.search = new URLSearchParams({
        response_type: input.responseType, client_id: clientId, redirect_uri: input.redirectUri,
        state: input.state, scope: input.scopes.join(" "), audience: input.audience,
        code_challenge: input.codeChallenge, code_challenge_method: input.codeChallengeMethod,
      }).toString();
      return target;
    },
    current: access => decision("/api/v1/auth/session/current", access, { operation: "conversation.list" }),
    logout: access => decision("/api/v1/auth/session/logout", access),
    async issueCallerAssertion(input) {
      if (input.clientId !== clientId || input.actor !== "nextjs-bff" || input.audience !== "assistant-conversation") {
        throw new Error("Unexpected delegation binding.");
      }
      const { status, body } = await send("/api/v1/auth/assistant-assertions",
        form(input.access, { operation: input.operation, resource: input.resource }));
      if (status === 401 || status === 403) return;
      if (status !== 200 || !body || typeof body !== "object" || !("assertion" in body)
          || typeof body.assertion !== "string" || body.assertion.length > 4096) {
        throw new Error("Invalid Identity assertion response.");
      }
      return body.assertion;
    },
  };
}
