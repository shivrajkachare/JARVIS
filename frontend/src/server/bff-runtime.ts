import { createBff } from "./bff";
import { createIdentity } from "./identity-client";
import { createAssistant, createHttpsTransport } from "./https-transport";
import { durableSecurityStore, identitySessionRecords } from "./durable-security-store";

type Trust = Parameters<typeof createHttpsTransport>[1];

/** Call only from an accepted deployment profile with operator-provisioned trust and keys. */
export function composeBff(config: {
  origin: string; issuer: string; identityOrigin: string; assistantOrigin: string;
  clientId: string; clientSecret: string; audience: string; scopes: readonly string[];
  identityTrust: Trust; assistantTrust: Trust; sessionKey: Uint8Array;
}) {
  const identityTransport = createHttpsTransport(config.identityOrigin, config.identityTrust);
  return createBff({
    origin: config.origin, issuer: config.issuer, clientId: config.clientId,
    audience: config.audience, scopes: config.scopes,
    identity: createIdentity(identityTransport, config.issuer, config.clientId, config.clientSecret),
    assistant: createAssistant(createHttpsTransport(config.assistantOrigin, config.assistantTrust)),
    store: durableSecurityStore(identitySessionRecords(identityTransport), config.sessionKey),
  });
}

// The shipped profile supplies no accepted deployment bindings.
export const bff = createBff();
