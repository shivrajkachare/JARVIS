# Phase 4.4 Identity OAuth foundation

Phase 4.5 builds on this baseline with offline JDBC code persistence, session-bound access tokens and refresh families. See [Identity session foundation](identity-session-foundation.md) for the current flow and remaining acceptance.

Identity owns user authorization. The loopback foundation application still serves only the three health routes and returns 503 for readiness. The OAuth classes have no Spring bean registration, filter chain or controller. The standalone Spring Security modules add protocol and JOSE components without adding a Boot OAuth starter.

## Framework and standards

Spring Boot 4.2.0 manages Spring Security 7.2.0. Identity uses `spring-security-oauth2-authorization-server` for registered-client models and authorization-code providers, `spring-security-oauth2-resource-server` for the receiver baseline, and transitive `spring-security-oauth2-jose` and Nimbus JOSE/JWT 10.9.1 for signing and verification. Maven Central resolved the dependency tree with strict checksums. The standalone Spring Authorization Server 1.x line has separate advisories. Spring lists earlier affected versions for dynamic registration, default consent rendering and `request_uri` processing. This slice has no dynamic registration, consent UI or `request_uri` support. Recheck the effective classpath and published advisories before live enablement. [Spring Authorization Server](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/getting-started.html) · [Spring Resource Server JWT](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html) · [Dynamic registration advisory](https://spring.io/security/cve-2026-22752) · [Consent advisory](https://spring.io/security/cve-2026-59316/) · [Redirect advisory](https://spring.io/security/cve-2026-59355/) · [Nimbus JWT security](https://connect2id.com/products/nimbus-jose-jwt/vulnerabilities)

The contract uses OAuth Authorization Code with the security BCP and S256 PKCE, plus the JWT access-token profile and explicit JOSE algorithm policy. [RFC 6749](https://www.rfc-editor.org/rfc/rfc6749) · [RFC 9700](https://www.rfc-editor.org/rfc/rfc9700) · [RFC 7636](https://www.rfc-editor.org/rfc/rfc7636) · [RFC 9068](https://www.rfc-editor.org/rfc/rfc9068) · [RFC 8725](https://www.rfc-editor.org/rfc/rfc8725) · [RFC 7518](https://www.rfc-editor.org/rfc/rfc7518)

## Client and authorization code

- The Next.js server-side BFF is the confidential client. An operator supplies unique immutable registrations, bounded exact HTTPS callbacks without fragments, user information, queries or wildcards, a bounded scope allowlist and an encoded BFF credential for `client_secret_basic`. The offline registration admits BCrypt work factor 10 and bounded URL-safe client secrets. Live clients require individually provisioned high-entropy secrets in protected custody, TLS, rate limits and a reviewed rotation process. The browser never receives the client secret.
- Only Authorization Code is admitted. Each instance serves one configured resource audience, and that audience must match the request. Scopes must be present, registered and currently permitted by Identity. Android remains disabled. Its future public client uses the system browser, S256 and a separately validated exact app redirect, with no client secret. The initial contract has no loopback redirect exception.
- Issue requires a trusted authenticated account, its verified credential revision, an exact registered callback, bounded opaque state and canonical S256 challenge. The BFF must generate unpredictable state and a fresh high-entropy verifier, store them with the initiating session and expected issuer, and verify and consume callback state before exchange. The authorization server must bind its login and approval actions to the original request and protect cookie-mediated mutations with CSRF controls. Those browser and HTTP controls require live integration.
- Codes expire after 60 seconds. Spring validates the verifier and code exchange. The application rechecks the bound client, redirect, current active account, credential revision and approved scopes. It emits the grant's saved scopes and cannot accept extra scopes during redemption. Invalid, expired and consumed codes yield no token. Code issuance and redemption each require an audit append before returning a result.

## Access tokens and trust

The protected fixed issuer uses RS256 and `typ=at+jwt`. The receiver checks the signature, exact issuer, singleton expected audience, expected client ID, opaque UUIDv4 subject and token ID, issued-at, not-before, expiry and explicit authorized scope. The maximum issued lifetime is five minutes. Validation allows 15 seconds of clock skew and rejects malformed, unsigned, wrong-type, wrong-algorithm, unknown-key and out-of-scope tokens. The claim set carries no credentials or profile data. Treat bearer tokens as sensitive and keep them server-side.

The operator supplies the active signing key reference and trusted public RSA verification keys of at least 2,048 bits, with distinct key IDs and RS256 signing metadata. The local trust snapshot supports up to three keys. It requires explicit issuer, audience and key selection, and performs no discovery or token-directed network key lookup. Signing is delegated to an injected Spring `JwtEncoder`. Publish and distribute the next approved key before switching issuance. Retire old trust after a bounded overlap covering issued token lifetime and skew, or remove compromised trust immediately. Trusted distribution, freshness, rollover and emergency withdrawal remain deployment work. Automated tests use two transient in-memory RSA fixtures.

Locally verified bearer claims can outlive permission changes. Sensitive operations require current Java authorization and session state. Phase 4.5 owns opaque refresh families, rotation, reuse detection, logout, revocation, recovery invalidation and stale-session decisions.

## Persistence and required audit

`AuthorizationCodes.Transactions` defines the application boundary. A future PostgreSQL adapter must bind each grant to a unique protected lookup digest, client, exact callback, account, credential revision, original PKCE challenge and allowed scopes. Persist expiry and consumed status. Lock in account, credential, then authorization-code order. Re-read state under the locks and guard consumption against expiry and reuse. Code issuance and consumption each commit with required success audit. A rollback, timeout or ambiguous commit yields no successful response. Reconcile ambiguous outcomes before treating an operation as complete.

The adapter must map Spring authorization objects to explicit typed fields and preserve the framework's consumed-code semantics without storing plaintext codes, client secrets, verifiers, access tokens or arbitrary authentication objects in PostgreSQL or diagnostics. Store only required audit identifiers and allowlisted actions. Rate-limit and bound the future ingress and client-secret work. Measure lock duration, including signing and verification, before live acceptance. Decide replay-triggered grant revocation and failed-attempt audit with the session and audit design before enabling HTTP.

The contract deliberately leaves the storage implementation and new migration to reviewed durable integration. V1 and V2 remain unchanged. The in-memory fixture demonstrates application decisions and simulated failure handling. Real database role scope, concurrency, rollback, commit acknowledgement and durability require isolated PostgreSQL.

## Offline validation

On the temporary laptop on 2 December 2026, the three pre-build Windows memory readings were 1,428, 1,428 and 1,429 MiB available, with zero pages input per second and 68% commit in each sample. After validation, the three readings ranged from 1,275 to 1,287 MiB, with 69% commit and pages input per second dropping from 6,779 to 62 to zero. These are host snapshots. Isolated runs used Maven 3.10.2, sequential execution, 192 MiB JVM heap maxima and a 60-second Surefire fork timeout.

From `D:\JARVIS` in PowerShell, dependency assessment ran the following Maven invocation with `org.apache.maven.plugins:maven-dependency-plugin:3.11.0:tree` in place of `-o test`. It exited 0. The wrapper then downloaded the resolved artifacts from Maven Central during the first compile. An initial compile exposed a decoder builder API difference. Subsequent test runs caught duplicate synthetic client verifiers and the authorization code providers' requirement for an explicit server context outside the servlet filter chain. The final offline run exited 0 and compiled 18 production and nine test sources for Java 21. Surefire ran 49 tests with zero failures, errors or skips, including eight OAuth tests. All six Python contract checks passed with exit 0.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
$repo = '-Dmaven.repo.local=D:/JARVIS/backend/identity-security/target/maven-repository'
$tail = "-Dmaven.repo.local.tail=$env:USERPROFILE/.m2/repository"
.\backend\mvnw.cmd -s backend/identity-security/target/identity-central-settings.xml -B -ntp -C $repo $tail -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' '-Dsurefire.timeout=60' -o test
py -3.12 -B scripts/tests/test_foundation_contracts.py
```

The application tests used the real Spring Boot main entry point on an ephemeral loopback port. OAuth authorization, token, key, registration, revocation and introspection routes returned 403. The context had no user details, JWT encoder or decoder, authorization store, datasource or transaction manager. A post-test process and listener check found neither the final Surefire process nor its listening port. The synthetic issuer tests use ephemeral keys and exercise invalid signature, issuer, audience, time, signing algorithm, key ID, token type and scope. PostgreSQL, Kafka, real accounts and persistent signing material were outside this run.

## Acceptance and activation

| Case | Evidence still required |
| --- | --- |
| REST-04 | Verified issuer and out-of-band trust, committed single-use exchange over approved HTTPS, BFF callback and CSRF behavior, wrong issuer/audience/time/key negatives and stale-session denial at protected owners |
| PG-01 / PG-02 | Independent Identity TLS credentials, reviewed migrations and narrowly scoped database grants, V1-to-V2 upgrade, atomic code redemption under concurrent independent connections and account disablement/credential changes |
| PG-04 | Restore without reviving consumed codes or newer revoked sessions, and verify signing-key and recovery cutover |
| SAFE-04 | Force required audit failure on issuance and exchange in the isolated database, verify rollback from another connection, and exercise lost acknowledgements and operational reconciliation |

Before enabling OAuth routes, complete production credential and operator wiring, trusted account login and source attribution, failed-attempt audit and timing acceptance, durable code persistence, Phase 4.5 session/revocation and recovery integration, approved BFF HTTPS routing and browser controls, operator-provisioned secrets/signing and trust, and receiver freshness checks. Preserve Phase 3.5 lifecycle acceptance, Phase 3.16 integration acceptance, Phase 3.17 synchronization and permanent-laptop validation. [Credential foundation](identity-credential-foundation.md) · [Security design](security-and-configuration.md) · [Integration matrix](foundation-integration-tests.md) · [Acceptance roadmap](implementation-acceptance-roadmap.md)
