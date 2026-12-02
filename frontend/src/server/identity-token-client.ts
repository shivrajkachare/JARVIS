import type { Identity } from "./bff";
import type { createHttpsTransport } from "./https-transport";

// The caller supplies the accepted Identity token endpoint and a trusted mTLS transport.
export function createTokenClient(send: ReturnType<typeof createHttpsTransport>, tokenPath: string,
  clientId: string, clientSecret: string, now = Date.now): Pick<Identity, "redeem" | "rotate"> {
  if (!/^\/[\w/-]+$/.test(tokenPath) || tokenPath.startsWith("//")
      || !/^[\w.-]{1,128}$/.test(clientId) || !/^[\w-]{32,72}$/.test(clientSecret)) {
    throw new TypeError("Incomplete Identity client configuration.");
  }
  const authorization = "Basic " + Buffer.from(clientId + ":" + clientSecret, "ascii").toString("base64");

  async function exchange(parameters: Record<string, string>) {
    const started = now();
    const { status, body } = await send(tokenPath, {
      method: "POST",
      headers: { Authorization: authorization, "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
      body: new URLSearchParams(parameters).toString(),
    });
    if (status === 400 || status === 401 || status === 403) return;
    if (status !== 200 || !body || typeof body !== "object") throw new Error("Identity token exchange failed.");
    const token = body as Record<string, unknown>;
    if (typeof token.token_type !== "string" || token.token_type.toLowerCase() !== "bearer"
        || typeof token.access_token !== "string" || typeof token.refresh_token !== "string"
        || typeof token.expires_in !== "number" || !Number.isInteger(token.expires_in)
        || token.expires_in < 1 || token.expires_in > 300) {
      throw new Error("Invalid Identity token response.");
    }
    return { access: token.access_token, refresh: token.refresh_token, accessExpires: started + token.expires_in * 1000 };
  }

  return {
    redeem: ({ code, verifier, redirectUri }) => exchange({
      grant_type: "authorization_code", code, code_verifier: verifier, redirect_uri: redirectUri,
    }),
    rotate: refresh_token => exchange({ grant_type: "refresh_token", refresh_token }),
  };
}
