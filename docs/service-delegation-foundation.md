# Phase 4.6 service identity and delegation

Identity issues delegation for one configured actor, destination, operation and UUID resource. The verified user session and original registered OAuth client must still permit the configured Identity permission. The request supplies the certificate through the direct TLS connector's Jakarta Servlet certificate attribute. Java requires a secure request, validates the chain against the configured CA bundle and checks validity, client authentication usage and an exact allowlisted URI SAN of the form `urn:jarvis:service:<service-id>`. The caller's leaf certificate is bound to the grant by its SHA-256 thumbprint. No request header supplies peer identity.

The offline route graph permits `nextjs-bff` to Assistant or Task and Assistant to AI, Voice or Task. Each hop also needs an explicit operation, client allowlist and mapped Identity permission. The caller certificate identity and the OAuth client registration are separate configured identifiers. Desktop's existing outbound claim to Task requires its own worker and attempt checks. No delegated browser credential grants Desktop execution authority.

## Token and receiver contract

| Field | Requirement |
| --- | --- |
| JOSE header | RS256, `typ=jarvis-delegation+jwt`, pinned local `kid`; no discovery, remote keys or extra headers |
| `iss`, `aud` | Exact configured Identity issuer and one destination |
| `sub`, `sid`, `client_id` | Original UUIDv4 account and session, and exact permitted OAuth client |
| `act.sub`, `cnf.x5t#S256` | Exact mTLS service identity and base64url SHA-256 digest of the DER leaf certificate |
| `scope`, `resource`, `jti` | One allowlisted operation, one UUIDv4 resource and one UUIDv4 grant ID |
| `iat`, `nbf`, `exp` | Whole-second UTC issue and start times are equal. Expiry is exclusive, at most 60 seconds, and no later than source authorization, certificate chain or trust validity |

Integrate Java use with the destination's route constants and a resource identifier derived from the request being executed. Check the downstream owner's current resource policy and Identity's current token/session binding, account status, credential revision and permission. A Java permit is a point-in-time decision. Use it immediately, with the owner's authoritative mutation and audit checks, and deny when any required dependency is unavailable. Durable replay consumption requires a unique grant ID and a required audit append in one owner transaction. Keep consumed IDs through the grant expiry and any operational reconciliation window. Atomically claiming the grant prevents parallel authorization of the same token. It does not replace business idempotency or establish that a side effect ran after an uncertain response.

Java uses Spring Security JOSE and JDK PKIX. Python provides an unbound `ssl.SSLContext` factory and receiver policy for AI and Voice. Supply the actual direct, client-verified server-side `SSLSocket`, a maintained RS256 JOSE verifier configured with local public keys, the local resource policy and an atomic replay/audit callback. Set the expected hostname for outbound TLS. AI and Voice have no synchronous callback to Identity, so their local decision is bounded by the signed grant and current local resource or consent state. The Java owner must recheck current authority before any sensitive action or disclosure as required by the workflow. The Python tests double the TLS and JOSE transport interfaces. The current ASGI stack must independently prove a safe socket or equivalent trusted peer-identity integration before enabling protected routes.

Required issuance and first-use audit runs before returning a successful result. Journal records carry only grant ID, account, session, client, route, resource and times. API errors and diagnostics exclude tokens, certificates, keys, request bodies and underlying verifier/store error details. The journal is an offline adapter contract. Durable provisioning, least-privilege grants, rollback and ambiguous-commit behavior require isolated acceptance.

## Trust and activation gates

Distribute private CA trust, permitted SANs, JWKS, expected server names and explicit freshness deadlines out of band. Keep separate workload private keys and protect their storage. Check both TLS directions and require TLS 1.2 or later at the connector. During rotation, publish new trust before switching issuers, bound any overlap, drain old connections and replace outstanding grants after a leaf change. Test emergency CA/key withdrawal, stale configuration, resumed connections, certificate expiry and wrong chains or SANs. The default applications continue to expose health behavior only. No production routes, listener changes, persistence migration, credentials or dependencies were added.

For the first authenticated text conversation, provision BFF and service trust, complete the authorized Identity PostgreSQL and HTTPS/browser acceptance, and agree on the narrowly scoped user assertion handed to Assistant for Identity exchange. Keep broad browser tokens inside the BFF. Implement Assistant-owned conversation authorization, persistence and idempotency, the protected bounded AI generation call with Groq, and the mandatory Kafka conversation outbox and consumer contract. Require live REST-01/02/03/04/05/06/07 as applicable, durable audit and replay acceptance, authenticated PostgreSQL and Kafka, the outstanding Phase 3 lifecycle gates and independent permanent-laptop verification. The Java Identity service remains the authority throughout.

## Offline validation

On the temporary laptop on 2 December 2026, preflight samples for the final Java run showed 1,802–1,803 MiB available, about 69% commit and 0–32 pages input per second. Bi-directional network acceptance remains a separate live gate. Java tests used ephemeral keys and certificates, real PKIX and JWT verification, a trusted connector attribute fixture and simulated session and replay/audit state. The first Java run found an exact certificate-expiry boundary issue. The corrected run passed 57 tests, including 16 OAuth, session and delegation tests, with zero failures, errors or skips.

From PowerShell in `D:\JARVIS`, the [Phase 4.5 offline Maven invocation](identity-session-foundation.md#offline-validation) ran unchanged with the cached dependencies, sequentially with 192 MiB heap maxima and a 60-second fork timeout. It exited 0. The Python 3.12.10 virtual environment ran the following checks, with exit 0 for four delegation tests and six foundation tests.

```powershell
.\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe -B scripts/tests/test_delegation_contracts.py
.\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe -B scripts/tests/test_foundation_contracts.py
```
