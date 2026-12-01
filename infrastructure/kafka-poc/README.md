# JARVIS — Apache Kafka proof of concept

**Validation date:** 1 December 2026
**Status:** Functional POC and regression tests passed on the temporary development laptop. Permanent-laptop runtime validation and repository finalization remain pending.

## 1. Objectives

Validate mandatory Apache Kafka messaging in the finalized hybrid Java + Python microservices architecture before implementing the application services. Demonstrate Java and Python publishing and consuming, cross-language request/response, restart persistence, basic workload performance and resource feasibility.

This is a local, single-broker POC, not a production deployment. REST remains the planned synchronous transport; Kafka handles asynchronous events. Java retains authority over business rules, permissions and approvals; Python handles AI intelligence and specialized execution. Kafka delivery does not authorize an operation.

## 2. Verified technology baseline

| Component | Version used |
|---|---|
| Java (Eclipse Temurin) | 21.0.13.1 |
| Spring Boot | 4.2.0 |
| Spring Kafka | 4.2.0 |
| Apache Kafka / Java Kafka client | 4.4.0 |
| Kafka metadata version | 4.4-IV2 |
| Python | 3.12.10 |
| confluent-kafka | 2.16.2 |
| Maven Wrapper | 3.3.4 (only-script) |
| Maven | 3.10.2 |
| Mockito | 5.24.0 |
| Byte Buddy / agent | 1.18.17 |
| Maven Surefire | 3.6.1 |
| Maven Dependency Plugin | 3.11.0 |
| Log4j 2 | 2.25.5 |
| PostgreSQL (existing infrastructure) | 18.7 |

PostgreSQL was running during benchmarks but is not used by the Kafka POC itself. pgvector, REST service contracts, AI integrations and application databases are not validated by this POC.

## 3. Hardware and scope

| | Temporary development machine | Permanent target |
|---|---|---|
| Model | HP Pavilion Gaming 15-ec2xxx | HP 15q-ds0017TU |
| CPU | Ryzen 5 5600H, 6 cores/12 threads | i3-7020U, 2 cores/4 threads |
| RAM | 8 GB (7.35 GB usable observed) | 8 GB |
| Graphics | Dedicated GTX 1650, integrated Radeon | Intel HD 620 |
| OS | Windows 11 | Windows 10 (support status must be checked) |
| POC validation | Passed | Pending |

Prefer cloud AI, controlled service startup and conservative memory limits. Do not assume all six planned services can run simultaneously. Verify OS security support before using the permanent machine with sensitive data or remote access.

## 4. Repository structure

```text
infrastructure/kafka-poc/
  README.md
  config/server.properties
  java-client/
    .gitattributes
    .gitignore
    .mvn/wrapper/maven-wrapper.properties
    mvnw
    mvnw.cmd
    pom.xml
    src/main/java/com/jarvis/kafka/
      KafkaPocApplication.java
      producer/KafkaProducerService.java
      consumer/KafkaConsumerService.java
    src/main/resources/application.properties
    src/test/java/com/jarvis/kafka/
      KafkaPocApplicationTests.java
      KafkaIntegrationTests.java
      KafkaCrossLanguageTests.java
  python-client/
    config.py
    producer.py
    consumer.py
    cross_language_handler.py
    benchmark.py
    requirements.txt
    tests/test_kafka_integration.py
  scripts/  (empty at validation; Git does not track empty directories)
```

Kafka distribution and broker data live outside the Git repository. Do not commit `.venv`, `target`, Python caches, generated logs, broker data or credentials.

## 5. Prerequisites and installation (Windows CMD)

Use the pinned versions above for reproduction. Obtain Java, Python and Kafka from their official distribution channels; verify downloads using published checksums/signatures where available. The tested Kafka distribution is `kafka_2.13-4.4.0`. Maven is provisioned by the committed wrapper; first execution may need internet access. Git and a private repository with authorized access are required for cloning.

The commands below assume the tested paths. Adapt them if the permanent laptop uses another drive. Use a short installation path to reduce Windows command-line length problems.

```cmd
java -version
py -3.12 --version
git --version
echo %JAVA_HOME%
```

Extract Kafka under `D:\tools\kafka\kafka_2.13-4.4.0` and clone or restore the committed JARVIS repository to `D:\JARVIS`. Confirm the wrapper and Kafka startup scripts exist. Configure `JAVA_HOME` for your actual JDK installation if needed. Do not copy a Python virtual environment from another computer.

```cmd
cd /d D:\JARVIS\infrastructure\kafka-poc\python-client
py -3.12 -m venv .venv
.venv\Scripts\python.exe -m pip install -r requirements.txt
.venv\Scripts\python.exe -m pip check
```

## 6. KRaft configuration and initialization

The committed `config/server.properties` is based on the Apache Kafka distribution configuration. Key settings:

```properties
process.roles=broker,controller
node.id=1
controller.quorum.bootstrap.servers=127.0.0.1:9093
listeners=PLAINTEXT://127.0.0.1:9092,CONTROLLER://127.0.0.1:9093
advertised.listeners=PLAINTEXT://127.0.0.1:9092
inter.broker.listener.name=PLAINTEXT
controller.listener.names=CONTROLLER
listener.security.protocol.map=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT,SSL:SSL,SASL_PLAINTEXT:SASL_PLAINTEXT,SASL_SSL:SASL_SSL
log.dirs=D:/tools/kafka/data
num.partitions=1
num.network.threads=3
num.io.threads=8
num.recovery.threads.per.data.dir=2
offsets.topic.replication.factor=1
share.coordinator.state.topic.replication.factor=1
share.coordinator.state.topic.min.isr=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
log.retention.hours=168
```

**Existing cluster:** If the configured data directory already contains `meta.properties` or Kafka data, do not format, delete, or overwrite it. Check the existing configuration and restart using that storage. The temporary cluster had node ID 1 and cluster ID `uM6YrKYPTxqyAUWDlEVtvA` (recorded for recovery verification only, not a value to reuse for a new cluster).

**New cluster only:** Confirm the broker is stopped, ports 9092/9093 are unused and the configured data directory is new or empty. If migrating and preserving old data, follow a separate backup/restore procedure instead. Run:

```cmd
call D:\tools\kafka\kafka_2.13-4.4.0\bin\windows\kafka-storage.bat random-uuid
```

Copy the generated ID into the following command in place of `PASTE_NEW_CLUSTER_ID`. Do not run with the literal placeholder. This is a one-time initialization, not a startup command.

```cmd
call D:\tools\kafka\kafka_2.13-4.4.0\bin\windows\kafka-storage.bat format --standalone -t PASTE_NEW_CLUSTER_ID -c D:\JARVIS\infrastructure\kafka-poc\config\server.properties
```

Confirm successful initialization and retain the generated metadata. If formatting fails, inspect the error before retrying; never reformat a working cluster to resolve a startup error.

## 7. Broker startup and shutdown

In a dedicated CMD window:

```cmd
title JARVIS - Kafka Broker
set "KAFKA_HEAP_OPTS=-Xms256M -Xmx512M"
call D:\tools\kafka\kafka_2.13-4.4.0\bin\windows\kafka-server-start.bat D:\JARVIS\infrastructure\kafka-poc\config\server.properties
```

Keep this window open. In another CMD window, verify both ports:

```cmd
netstat -ano | findstr ":9092"
netstat -ano | findstr ":9093"
```

Use the Python AdminClient check in section 8 to verify actual broker connectivity, not just listening sockets. Stop Kafka gracefully with Ctrl+C in its broker terminal, confirm shutdown if prompted, and verify both ports are no longer listening. Restart with the same configuration and data; no storage format is required.

## 8. Topic creation and verification

Topic `jarvis.poc.test` has one partition, replication factor 1, minimum ISR 1 and retention override 86,400,000 ms (24 hours). The broker default retention is 168 hours. Topic retention is segment-based, not an exact per-message deletion deadline.

For a new cluster, use the following command once (do not recreate an existing topic):

```cmd
set "KAFKA_HEAP_OPTS=-Xms64M -Xmx128M"
call D:\tools\kafka\kafka_2.13-4.4.0\bin\windows\kafka-topics.bat --bootstrap-server 127.0.0.1:9092 --create --topic jarvis.poc.test --partitions 1 --replication-factor 1 --config retention.ms=86400000
```

Verify in the Python project:

```cmd
cd /d D:\JARVIS\infrastructure\kafka-poc\python-client
.venv\Scripts\python.exe -c "from confluent_kafka.admin import AdminClient; m=AdminClient({'bootstrap.servers':'127.0.0.1:9092'}).list_topics(timeout=10); t=m.topics['jarvis.poc.test']; p=t.partitions[0]; assert t.error is None and len(t.partitions)==1 and p.leader==1 and p.replicas==[1] and p.isrs==[1]; print('Cluster:',m.cluster_id,'Leader:',p.leader,'ISR:',p.isrs)"
```

The CLI `--describe --topic jarvis.poc.test` command independently confirmed the 24-hour retention override. CLI logging limitations are described below. Use a fresh CMD for CLI environment settings rather than assuming `setlocal` isolates an interactive session.

## 9. Java implementation

`KafkaProducerService` publishes String key/value records via Spring Kafka `KafkaTemplate` and returns a `CompletableFuture<SendResult<String,String>>` for acknowledgement. `KafkaConsumerService` receives records through `@KafkaListener` and logs topic, partition, offset, key and message. This POC is non-web (`spring.main.web-application-type=none`).

Broker `127.0.0.1:9092`, topic `jarvis.poc.test`, group `jarvis-java-poc`, earliest offset reset, String serializers/deserializers and producer `acks=all` are configured in `application.properties`.

The test JVM defaults to `-Xms64m -Xmx256m`; set `MAVEN_OPTS=-Xms64m -Xmx256m` for the Maven process. Maven Dependency Plugin resolves the Mockito JAR path and Surefire supplies it as an explicit startup Java agent, avoiding dynamic attachment. Do not bypass that configuration with a replacement Surefire argument line.

## 10. Python implementation

`config.py` supports `KAFKA_BOOTSTRAP_SERVERS`, `KAFKA_TOPIC` and `KAFKA_GROUP_ID` environment overrides. Defaults match the local broker and topic. Producer acknowledgements are `all`, idempotence is enabled, and message timeout is 10 seconds. Consumers use earliest offset reset and disable auto-commit.

`KafkaProducerService.send_message` verifies delivery acknowledgement; `KafkaConsumerService` polls, exposes records, commits synchronously when requested and closes the consumer. Test groups are unique where appropriate. Idempotent producer delivery does not guarantee exactly-once business processing.

## 11. Cross-language communication

```text
Java producer -> Kafka -> Python handler -> Kafka -> Java consumer
```

The Java test publishes a fresh UUID-based request key with value `Request from JARVIS Java`. Python validates the request, publishes a response using the request key plus `-response` and value `Processed by JARVIS Python`, and commits the request after publishing. Java verifies the correlation key, value, topic, partition and a response offset greater than the request offset.

The test launches the Python handler with the project virtual environment. Output and errors are merged and redirected to a correlation-specific file under `target/surefire-reports`; Java reads and prints the result safely. The test enforces a subprocess timeout and destroys a still-running process on exit.

This is a simple request/response demonstration using one topic, not the final event contract or service deployment. Production workflows will require separate event contracts, idempotent consumers, controlled retries, dead-letter handling, tracing, authorization and data minimization.

## 12. Automated testing and regression

Keep Kafka running. Run Java tests first, followed by Python tests to limit memory pressure.

```cmd
cd /d D:\JARVIS\infrastructure\kafka-poc\java-client
set "MAVEN_OPTS=-Xms64m -Xmx256m"
call mvnw.cmd -B -ntp clean test
echo Java regression exit code: %ERRORLEVEL%
```

```cmd
cd /d D:\JARVIS\infrastructure\kafka-poc\python-client
.venv\Scripts\python.exe -m pip check
.venv\Scripts\python.exe -m unittest discover -s tests -v
echo Python regression exit code: %ERRORLEVEL%
.venv\Scripts\python.exe -m py_compile config.py producer.py consumer.py cross_language_handler.py benchmark.py
echo Syntax verification exit code: %ERRORLEVEL%
```

Final observed results on 1 December 2026:

| Test | Result |
|---|---|
| KafkaPocApplicationTests | Passed |
| KafkaIntegrationTests | Passed |
| KafkaCrossLanguageTests | Passed |
| Python KafkaIntegrationTests | Passed |
| pip check | No broken requirements |
| Python syntax | Passed |
| Java clean test | 3 tests, 0 failures/errors/skips; 18.402 s build |
| Python regression | 1 test passed; 3.198 s |

Python final regression published at offset 115 and committed offset 116. Offsets will differ on future runs. The Java full regression excerpt confirmed success, not every line of warning output; targeted warning-correction runs confirmed the relevant warnings were absent.

## 13. Restart persistence and recovery

After the observed broker restart, the original cluster ID, broker ID 1, partition leader and ISR were verified. A read-only consumer assigned partition 0 at offset 0 without auto-commit. All seven original records at offsets 0–6 matched the recorded expected values and printed keys. Watermarks were 0 and 7. No missing records were observed.

This result applies to the observed restart only. Replication factor 1 and no redundant broker mean this is not a high-availability or power-failure durability guarantee. For a new test, record its own expected keys and offsets rather than assuming the historical offsets still exist. Retention can remove older records.

## 14. CPU and RAM benchmarks

Measurements were taken from Windows process working sets and sampled total-system CPU. They include test startup overhead, not a production service footprint. Shared memory can be counted more than once, and brief peaks between samples may be missed. The hybrid monitoring output supplied was incomplete, so results are observed sample peaks only.

| Metric | Java test | Python test | Hybrid test |
|---|---:|---:|---:|
| Spring Boot test peak | 221.29 MB | — | 222.77 MB |
| Python processes peak combined | — | 29.95 MB | 28.07 MB |
| Maven peak | 178.27 MB | — | 189.12 MB |
| Kafka peak during supplied monitoring | 441.76 MB | 449.21 MB* | 450.52 MB |
| Peak system CPU during workload samples | 17% | 6% | 25% |
| Minimum free RAM during workload | 761.09 MB | 1079.07 MB | 845.54 MB |
| Test duration | 6.414 s | 3.220 s | 13.11 s |

*Kafka reached 442.15 MB while Python processes were observed; 449.21 MB was observed after Python finished. Baseline Kafka was 433.21 MB; PostgreSQL summed working sets were 110.59 MB. The maximum observed simultaneous hybrid working-set sum was 834.76 MB including Maven (676.77 MB excluding Maven at that same sample). PostgreSQL and the OS are additional to this sum.

The Java and Python tests differ in framework initialization and workload; timings are not a controlled language-speed comparison. CPU readings are system-wide, not process-specific. Actual performance on the HP i3 target remains unmeasured.

## 15. 100-message workload benchmark

```cmd
cd /d D:\JARVIS\infrastructure\kafka-poc\python-client
.venv\Scripts\python.exe benchmark.py
echo Benchmark exit code: %ERRORLEVEL%
```

Observed results:

| Metric | Result |
|---|---:|
| Published | 100 |
| Received | 100 |
| Missing | 0 |
| Publishing time | 0.579 s |
| End-to-end time | 3.235 s |
| Publishing throughput | 172.71 messages/s |
| End-to-end throughput | 30.91 messages/s |
| Exit code | 0 |

The benchmark verifies unique expected keys and values and detects duplicate keys encountered before completion. It does not prove that no duplicates can arrive later. It includes sequential acknowledged publishing, consumer initialization, historical-record filtering and offset commit. It is not a sustained maximum-throughput or production capacity test. The Java consumer also subsequently logged the 100 benchmark records at offsets 11–110.

## 16. Infrastructure security

- Kafka broker and controller bind only to 127.0.0.1. PLAINTEXT is permitted for this local development POC only; do not expose these listeners remotely.
- JMX diagnostics reported local connection type, local-only protection true and no active remote management agent. A wildcard ephemeral RMI listener was observed; remote reachability was not independently tested.
- Windows Firewall was enabled for all profiles; specific firewall rules and remote access were not comprehensively audited.
- PostgreSQL 18.7 authenticated successfully. All six inspected HBA rules used SCRAM-SHA-256 and local addresses (or local connections). `listen_addresses=*` binds all interfaces. Keep the friend's machine unchanged; recommend `listen_addresses='localhost'` on the permanent machine, after checking dependencies and backing up configuration.
- Never commit passwords, provider API keys, private keys, real personal data or broker data. `.gitignore` alone is not a content-based secret scan.
- Application services must use least-privilege database accounts and explicit Java authorization. This POC does not establish production security.

## 17. Known warnings and limitations

| Issue | Disposition |
|---|---|
| Surefire corrupted native output channel | Resolved in targeted regression by replacing `inheritIO()` with file redirection |
| Mockito dynamic agent warning | Resolved in targeted regression using an explicit startup agent |
| OpenJDK CDS warning | Non-blocking; retain default behavior |
| Surefire manifest classpath diagnostic (`other has different root`) | Non-blocking in final successful build; consistent with project and dependencies on different drives; do not disable classpath validation merely to hide it |
| Kafka Windows CLI Log4j warning/error | Unresolved but non-blocking; default CLI reports reconfiguration error, explicit Log4j 2 YAML reports legacy-config warning, both describe calls returned 0 |
| PostgreSQL wildcard listener | Hardening recommended on permanent target |
| Full six-service runtime | Not benchmarked |

The running Kafka broker uses Log4j 2.25.5 and `log4j2.yaml`. The Windows batch script's early `%ERRORLEVEL%` expansion is a likely reason for the CLI false deprecation warning, not a proven upstream fix. Keep vendor scripts and JARs unchanged. Prefer Python AdminClient for routine programmatic administration.

## 18. Permanent laptop migration and acceptance

1. Verify repository is committed and pushed before relying on it as a source-code backup. Verify permanent disk space, Java/Python versions, OS support and security settings.
2. Clone the repository and install pinned tools. Recreate the Python environment and download Maven dependencies. Adapt absolute paths in the broker config if needed.
3. Choose a new empty cluster or a separately planned backup/restore of existing data. Git does not contain broker data. Never format restored or existing storage.
4. Start Kafka with the same initial heap limits. Verify metadata, topic and listener health. Repeat the Java and Python tests and the 100-message benchmark.
5. Record free RAM and CPU before, during and after tests. Compare with temporary-machine observations. Use sequential tests if memory is constrained; avoid disabling security software to free resources.
6. Verify restart persistence using fresh expected records. Check PostgreSQL local binding and authenticated connectivity.
7. Benchmark actual service foundations, REST, database, AI, RAG and voice individually and in practical runtime profiles before approving all-service deployment.

Permanent laptop acceptance is pending; the temporary-machine benchmark is not proof of compatibility.

## 19. Troubleshooting

| Symptom | Action |
|---|---|
| Connection refused | Check broker process, 9092/9093 and broker terminal logs |
| Cluster ID mismatch | Check `log.dirs` and existing metadata; never reformat to fix mismatch |
| Topic not found | Verify broker and topic creation on the correct cluster |
| `mvnw.cmd` not recognized | Change to the Java project directory |
| Python executable missing | Recreate `.venv` in the Python project |
| Python subprocess failed | Inspect correlation-specific log in Java `target/surefire-reports` |
| Low available RAM | Close unnecessary applications, run tests sequentially, retain security protections |
| Log4j CLI warning | Check exit code and metadata using AdminClient; see section 17 |
| PostgreSQL password failure | Use the authorized local password; do not reset shared credentials without permission |

## 20. Conclusion and next stage

Functional Kafka POC, Java/Python interoperability, observed restart persistence, resource sampling and a 100-message workload passed on the temporary laptop. Keep Kafka mandatory from the first application implementation using KRaft, REST for synchronous requests and Kafka for asynchronous events. No architecture redesign is indicated by these results.

Remaining: finish documentation and staged-content review, commit/push, validate the permanent laptop, define initial service/API/data ownership and versioned event contracts, and implement the actual JARVIS service foundations. Production security, reliability and performance remain separate future validation tasks.
