# Phase 3.13 Java foundation validation

Validated on the temporary Windows 11 laptop on 2 December 2026. Phase 3.13 final review is complete for the local, health-only foundation for three independently packaged Java services.

## Baseline and dependencies

- Eclipse Temurin JDK and javac 21.0.13.1 x64. Java compilation targets release 21. Apache Maven 3.10.2 runs through the copied 3.3.4 script-only wrapper. The backend Windows wrapper handles Maven cache directories whose PowerShell Target property is null. The Kafka POC wrapper was preserved. [Maven 3.10.2 release notes](https://maven.apache.org/docs/3.10.2/release-notes.html)
- Spring Boot 4.2.0 manages Spring Framework 7.1.0, Spring Security 7.2.0, Spring Kafka 4.2.0 and Kafka clients 4.4.0. The latter two are present in Assistant and Task. The Boot system requirements cover Java 21 and Maven 3.10.2. [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html) · [Spring Kafka 4.2.0 release](https://spring.io/blog/2026/11/19/spring-kafka-4/)
- Tomcat 11.0.29 overrides Boot's managed 11.0.27 to pick up published fixes, including HTTP/2 resource handling and servlet dispatch authorization. The published 11.0.29 TLS 1.3 cluster PSK issue concerns clustering, which this foundation does not use. Recheck the platform advisories and resolved dependencies before enabling authenticated, shared-host or production profiles. [Apache Tomcat 11 advisories](https://tomcat.apache.org/security-11) · [Spring advisories](https://spring.io/security/) · [Kafka advisories](https://kafka.apache.org/cve-list.html)

## Build evidence

PowerShell working directory was `D:\JARVIS`. Maven and test JVM heaps used `-Xms64m -Xmx256m`. The online builds resolved missing dependencies. Subsequent offline builds reused the Maven cache. RAM figures are system-wide free physical memory snapshots from Windows CIM taken before and after the builds.

| Verified command | Exit | Tests | Available RAM before → after |
| --- | --- | --- | --- |
| `.\backend\mvnw.cmd -v` | 0 | Version probe | — |
| `.\backend\mvnw.cmd -B -ntp -f backend/identity-security/pom.xml package` | 0 | 7 passed | 670 → 691 MiB |
| `.\backend\mvnw.cmd -B -ntp -f backend/assistant-conversation/pom.xml package` | 0 | 7 passed | 666 → 644 MiB |
| `.\backend\mvnw.cmd -o -B -ntp -f backend/task-automation/pom.xml package` | 0 | 7 passed | 797 → 820 MiB |
| `.\backend\mvnw.cmd -o -B -ntp -f backend/identity-security/pom.xml package` | 0 | 7 passed on rerun | 820 → 754 MiB |
| `.\backend\mvnw.cmd -o -B -ntp -f backend/pom.xml package` | 0 | 21 passed | 754 → 734 MiB |

The first Task command in the restricted shell exited 1 because Maven could not create its local repository at `C:\.m2\repository`. CIM also denied access. The approved execution path used the existing Maven cache and reran Task successfully. The final reactor reported zero failures, errors or skipped tests across all services.

Each service ran seven tests covering startup through its main method, service identity and a random loopback port, minimal liveness on both routes, unavailable readiness, denial of other routes and methods, no default user or live infrastructure clients, refusal of the unsupported authenticated environment, and refusal of a wildcard bind. The route test also checks the absence of the test canary in denial responses.

Final review added a common UTF-8 Problem Details response for authorization and CSRF denials. The initial regression run caught Tomcat appending its default ISO-8859-1 charset when using the response writer. The corrected output uses explicit UTF-8 bytes. The offline reactor package rerun exited 0 with 21 tests passed and zero failures, errors or skips. The original independent-build and JAR smoke evidence above concerns unchanged packaging, binding and health behavior.

## Packaged JAR smoke tests

Ran `java -Xms64m -Xmx256m -jar backend/<service>/target/<service>-0.0.1-SNAPSHOT.jar` for one service at a time. Windows listener inspection matched the launched process to the expected IPv4 loopback address. HTTP probes returned liveness 200 and readiness 503. The smoke harness exited 0 and verified all three test processes terminated.

| Service and port | Artifact bytes | Working set after probes / peak | CPU time through probes | Available RAM before → after |
| --- | ---: | ---: | ---: | ---: |
| identity-security 8101 | 24,233,631 | 198 / 204 MiB | 11.78 s | 698 → 678 MiB |
| assistant-conversation 8102 | 46,793,009 | 193 / 205 MiB | 8.83 s | 681 → 677 MiB |
| task-automation 8103 | 46,792,918 | 192 / 203 MiB | 8.84 s | 682 → 676 MiB |

These measurements cover application startup and two local health requests. They do not measure steady-state, concurrent workflows, authentication or the permanent laptop. Maven output and smoke logs are under ignored `target/` directories.

## Remaining gates

Phase 3.5 isolated infrastructure lifecycle acceptance remains pending on an eligible host. Phase 3.16 still requires authenticated Kafka flows, topic and group ACL checks, PostgreSQL role isolation and verified TLS, Flyway and restore testing, implementation and integration of authentication and current authorization, audit and claim failure scenarios, and the other Phase 3.12 gates. The existing Kafka and PostgreSQL instances were left untouched. Permanent-laptop compatibility, Windows servicing and resource measurements remain pending.

## Learning summary

Spring Boot starts each service from its own main class and configures Spring MVC and its embedded server from the classpath. Maven inheritance keeps Java settings and versions aligned. The reactor builds the modules in sequence, while each child packages its own runtime. Spring externalized configuration supports per-process overrides and isolated test settings. Real loopback HTTP tests verify the wiring through the same entry point as a running service. Liveness verifies that the local application responds, while readiness requires evidence that the declared workload can run safely.
