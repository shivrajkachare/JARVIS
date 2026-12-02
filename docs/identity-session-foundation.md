# Phase 4.5 Identity session foundation

The offline Identity flow exchanges a confidential BFF's S256 authorization code for a scoped RS256 access token and an opaque refresh credential. The JWT carries the session ID in `sid`. The session binds the account, credential revision, client registration, audience, authenticated time and scopes. The policy bounds absolute, idle and refresh lifetimes. Rotation renews idle time up to the absolute deadline and caps access and refresh expiry against the resulting session window.

V3 defines digest-only authorization-code storage. V4 adds session state, refresh history and session audit. An exchange commits code consumption, session and first refresh insertion, and required audit in one transaction. Rotation locks the account, credential, session and presented refresh row in that order, then consumes the token, updates idle expiry, inserts its single successor and appends audit. Current authorization verifies JWT trust and scope, then checks live account state, credential revision, session binding, current permission and the caller-supplied resource policy.

A valid client presenting a consumed credential for an active family causes revocation and required audit to commit with a denied response. Keep consumed digests for the active family lifetime so older tokens can still be recognized. After an uncertain response, reauthenticate. Logout, administrative revocation and expiry have required audit. Account disablement and credential-revision changes revoke outstanding authorization codes and sessions in the writer's transaction. Required audit failure rolls back the affected mutation. The client receives credentials only after the transaction reports success.

## Offline validation

On the temporary laptop on 2 December 2026, the Maven wrapper ran sequentially with Java 21, Maven 3.10.2, 192 MiB heap limits and a 60-second Surefire fork timeout. Windows preflight samples showed 1,491–1,517 MiB available, about 67% commit and 14–21 pages input/s. Post-run samples showed 1,051–1,335 MiB available and 72–74% commit. Pages input/s dropped from about 19,278 to 28 across the two post-run samples. These are host snapshots.

From PowerShell in `D:\JARVIS`, the following commands both exited 0. The Maven run used locally cached JARs copied into the workspace Maven cache to avoid sandbox path-resolution errors on the user cache. Source and test compilation completed, and Surefire ran 55 tests, including 14 OAuth/session tests, with zero failures, errors or skips. The test JVM exited and its loopback port had no listener afterward. The Python 3.12.10 virtual environment ran six foundation contract checks.

```powershell
$env:MAVEN_OPTS = '-Xms64m -Xmx192m'
$repo = '-Dmaven.repo.local=D:/JARVIS/backend/identity-security/target/maven-repository'
$tail = "-Dmaven.repo.local.tail=$env:USERPROFILE/.m2/repository"
.\backend\mvnw.cmd -s backend/identity-security/target/identity-central-settings.xml -B -ntp -C $repo $tail '-Daether.lrm.enhanced.verifyRealPath=false' -f backend/identity-security/pom.xml '-DargLine=-Xms64m -Xmx192m' '-Dsurefire.timeout=60' -o test
.\infrastructure\kafka-poc\python-client\.venv\Scripts\python.exe -B scripts/tests/test_foundation_contracts.py
```

## Acceptance still open

Keep migration ownership separate from runtime roles. Review column-level lookup, row-lock, insert and state-update privileges for the OAuth runtime path. The account and credential writers also need only the read, lock, revocation-update and audit-insert privileges exercised by the security-invoker trigger. Verify rollback under denied audit insertion and deny runtime alteration of audit rows and cross-service access.

Run authorized isolated PostgreSQL acceptance for migration compatibility, least-privilege grants including trigger writes, actual concurrent exchanges and refreshes, account disablement and credential replacement, durable audit and rollback, lost acknowledgements and restore without reviving grants. Complete the relevant PG-01, PG-02, PG-04, REST-04 and SAFE-04 cases. The simulated transaction and JDBC fixtures provide offline evidence for the Java flow. They leave PostgreSQL behavior unverified.

Production activation still depends on trusted login and recovery wiring, failed-attempt audit and timing, signing and trust provisioning, the protected HTTPS BFF flow, receiving-service enforcement and the existing lifecycle, authenticated REST/Kafka/PostgreSQL and permanent-host acceptance gates. The session components are constructed explicitly by tests. The default Identity application remains health-only.
