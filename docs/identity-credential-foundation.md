# Phase 4.3 offline Identity credential foundation

This slice implements offline password and operator policy and an unbound Identity JDBC credential adapter. The Identity service still exposes only its existing health endpoints. The credential adapter, login, bootstrap and recovery are unwired.

## Passwords and authentication

- The existing Spring Security Crypto 7.2.0 Argon2id encoder uses Bouncy Castle `bcprov-jdk18on` 1.87. The profile starts at 19 MiB, two iterations and parallelism one, with per-verifier 16-byte random salts and 32-byte digests. The configuration admits up to 64 MiB and five iterations. These upper bounds limit stored-verifier work. They do not prescribe production performance targets. The provider release addresses multiple security advisories across Bouncy Castle modules. The upstream encoder and applicable advisory sources were reviewed. Recheck the deployed dependency set before live use. [Spring encoder source](https://github.com/spring-projects/spring-security/blob/7.2.0/crypto/src/main/java/org/springframework/security/crypto/argon2/Argon2PasswordEncoder.java) · [Bouncy Castle advisory index](https://www.bouncycastle.org/vulnerability-advisory.html) · [Bouncy Castle 1.87](https://www.bouncycastle.org/resources/new-release-bouncy-castle-java-1-87/)
- The verifier rejects malformed, noncanonical, unsupported or out-of-range stored Argon2id encodings before running the encoder. Enrollment requires at least 15 code points and caps input at 256 UTF-16 code units. Verification rejects malformed Unicode and oversized input. Successful authentication requests a fresh-salt rehash only when it upgrades at least one factor and reduces none.
- The application accepts a caller-owned character buffer, clears it on success or failure, and redacts verifier-bearing records from their string representation. The Spring encoder internally materializes an immutable String and temporary arrays that this boundary cannot erase. Avoid logging inputs, verifier output, exception details or raw store objects. The contract provides generic failure, and absent or unusable records perform dummy Argon2id work when admitted. Comparable end-to-end response timing still needs measurement and review.
- A nonblocking semaphore bounds verification and rehash work to one or two concurrent requests per shared instance. The account and trusted-source throttle bounds admission with finite time windows and bounded maps, independent of successful lookups. Saturated work and store failure return the same generic outcome. An attacker can temporarily exhaust a key or table's admission budget. Distribution, canonical identifier mapping, trusted source attribution, and coordinated rate limits need review before exposure. Use one shared boundary per service instance.
- Authentication success requires the credential port to atomically recheck active state and the expected credential revision, optionally apply the replacement verifier, and persist required success audit before reporting completion. Synthetic stores test application decisions. They provide no evidence of transaction isolation, audit durability, or safe handling of ambiguous database commits. Production adapter, session issuance, failed-attempt audit and safe operational diagnostics remain open.

## Controlled operator decisions

Provisioning reuses the Phase 4.1 pending, role-free account rule and requires a verified operator decision. Bootstrap additionally requires authoritative evidence that the account population is empty and the one-time marker is unused. The future executor must serialize the bootstrap marker, emptiness check, creation and audit. These internal inputs must derive from trusted state.

Recovery planning requires a currently active account, a separately verified operator, and verified proof bound to that exact subject. The plan requires invalidating affected sessions. A future executor must atomically recheck the subject, replace the verifier, invalidate sessions and write required audit. The slice introduces no reactivation, self-service recovery, credentials, roles or database changes. See the [security design](security-and-configuration.md) and [acceptance roadmap](implementation-acceptance-roadmap.md).

## Credential persistence and operator execution

The authentication boundary verifies and optionally rehashes before calling the JDBC completion transaction. The adapter locks account then credential, checks active state and the expected revision, and rejects unsupported stored verifiers or lower-cost replacements. The update is revision-guarded. Required success audit commits in the same transaction. Rehash changes the stored verifier for the same password. No session is issued.

Unbound provisioning requires the same independently verified operator before hashing and again after acquiring the account-creation lock. The verifier must be bound to trusted current operator context and avoid remote I/O while holding the lock. Account, credential and required audit share a transaction. Bootstrap additionally checks that no account exists and commits the durable one-time marker. See [credential persistence](identity-persistence.md#credential-persistence).

Password changes and recovery require current account-bound password proof or a verified recovery plan and the availability of atomic session invalidation. The decision logic rejects unavailable session invalidation. Actual replacement with a different password and recovery execution remain disabled until the later session store can atomically recheck state and revision, replace the verifier, revoke sessions and write required audit.

## Validation

The [revised development policy](runtime-profiles.md#resource-limits-and-measurement-plan) was applied before running Maven. Independent implementation proceeded while the live PostgreSQL prerequisites remained unavailable. Three Windows CIM samples showed stable available memory above the preferred 640 MiB, commit below 85%, and no observed paging pressure. These are temporary-laptop observations, not capacity or live acceptance results.

| 2 December 2026, local time | Available MiB | Pages input/s | Commit |
| --- | ---: | ---: | ---: |
| 13:11:27 | 1,440.02 | 0 | 69% |
| 13:11:32 | 1,420.71 | 0 | 70% |
| 13:11:38 | 1,428.07 | 0 | 69% |

From `D:\JARVIS`, Maven 3.10.2 used the project-local Maven Central settings and cache, strict checksums, sequential execution, a 60-second Surefire fork timeout, and 192 MiB maximum heaps for Maven and Surefire. The first command resolved the reviewed provider, compiled 14 production and seven test sources for Java 21, and exited 0. Surefire passed 33 tests including eight credential-policy tests, with zero failures, errors or skips.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
$repo = '-Dmaven.repo.local=D:\JARVIS\backend\identity-security\target\maven-repository'
$tail = "-Dmaven.repo.local.tail=$HOME\.m2\repository"
$settings = 'backend/identity-security/target/identity-central-settings.xml'
.\backend\mvnw.cmd -s $settings -B -ntp -C $repo $tail -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' '-Dsurefire.timeout=60' test
.\backend\mvnw.cmd -s $settings -o -B -ntp -C $repo $tail -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' '-Dsurefire.timeout=60' '-Dtest=IdentityPostgresIT' '-Djarvis.identity.acceptance=false' test
py -3.12 -B scripts/tests/test_foundation_contracts.py
```

The explicit PostgreSQL harness command exited 1 at the expected opt-in assertion before connection setup. The six Python contract checks exited 0. The tests use synthetic passwords, fake credential completion and controlled timing fixtures. Actual actor verification, persistence, audit, recovery, timing equivalence and permanent-laptop performance remain pending.

Stage A synchronized the reviewed offline policy and PostgreSQL harness at `a1bff1f4db1c8828222b883efeb18baad23bf709`. Stage B used the same cached dependencies, without version changes. Before the offline run, the revised resource assessment measured the following on the temporary laptop on 2 December 2026.

| Local time | Available MiB | Pages input/s | Commit |
| --- | ---: | ---: | ---: |
| 13:29:00 | 1,585.04 | 0 | 68% |
| 13:29:06 | 1,528.51 | 0 | 68% |
| 13:29:11 | 1,529.62 | 0 | 68% |

The same Identity Maven `test` command ran with `-o`, using 192 MiB JVM maxima and a 60-second Surefire timeout. Java 21 compiled 15 production and eight test sources. Surefire passed all 41 tests, including eight new JDBC mapping and transaction simulation tests, with zero failures, errors or skips. Maven exited 0. The sequential six Python contract checks exited 0. The V1 PostgreSQL harness remained unmodified and excluded from ordinary test selection. No live PostgreSQL or Flyway run occurred.

Phase 4.3 offline review is complete within this scope. Review reused the recorded 41 Identity tests and six contract checks without changes to executable inputs or dependencies. Recovery and password replacement have policy checks only, with no executor, session-invalidation implementation or route. Production operator verification, failed-attempt audit, end-to-end timing, live PostgreSQL acceptance and session-invalidation acceptance remain open.

The [Phase 4.4 OAuth foundation](identity-oauth-foundation.md) takes the authenticated subject and verified credential revision from a trusted caller and requires the authorization store to recheck both at code issuance and redemption. Production wiring must preserve this binding when establishing the authenticated account or when a successful password rehash increments its revision.
