# JARVIS – Architecture Overview

**Document status:** Architecture baseline with validated Kafka POC
**Version:** 0.3
**Project status:** Architecture finalized; infrastructure validation in progress
**Implementation status:** Kafka POC implemented; core application not started

---

## 1. Project Vision

JARVIS is a personal AI operating system intended to provide a unified
interface for:

- AI-powered conversations
- Voice interaction
- Personal memory and information retrieval
- Task and workflow automation
- Controlled desktop operations
- Secure interaction with external services
- Future web and mobile access

The system must be modular, secure, maintainable and suitable for
development on resource-constrained hardware.

## 2. Architecture Strategy

JARVIS uses a **Hybrid Java + Python Microservices Architecture**.

Apache Kafka is a mandatory architectural component from the first
application implementation.

### 2.1 Java – Core Application Services

Java 21 with Spring Boot owns the core application and business logic.

Initial Java services:

1. Identity and Security Service
2. Assistant and Conversation Service
3. Task and Automation Service

Java responsibilities include:

- Authentication and authorization
- User, role and permission management
- Main application REST APIs
- Conversation and message persistence
- Task management and scheduling
- Approval workflows
- Business rules and integration coordination
- Audit logging
- Kafka event coordination for core business workflows

Java remains the authoritative security and approval layer.

### 2.2 Python – AI Intelligence and Specialised Capabilities

Python 3.12 owns AI-related processing and specialised capabilities.

Initial Python services:

1. AI Intelligence Service
2. Voice Processing Service
3. Desktop Automation Service

AI Intelligence responsibilities include:

- LLM provider integration, including Groq and optional Ollama
- AI reasoning and response generation
- Prompt construction and context processing
- AI model selection and routing
- AI agents and tool selection
- Retrieval-augmented generation (RAG)
- Embeddings and semantic retrieval
- AI memory understanding, extraction and summarisation
- Image understanding, OCR and document processing
- AI evaluation and specialised processing

Voice Processing responsibilities include:

- Speech-to-text using Whisper
- Text-to-speech using Piper
- Audio capture and processing
- Voice-related utilities

Desktop Automation responsibilities include:

- Controlled desktop and application automation
- Keyboard and mouse operations
- Screenshot processing
- OCR-assisted screen interaction
- Restricted file and operating-system operations

Python is responsible for specialised AI execution, not independent
application security or approval decisions.

### 2.3 Service Communication

JARVIS uses both REST and Apache Kafka.

- REST handles synchronous request/response operations.
- Kafka handles asynchronous events and decoupled workflows.
- Java and Python services may publish or consume Kafka events when
  their responsibilities require it.
- Service APIs and event contracts must be documented and versioned.

Kafka is mandatory from the first application implementation.
A minimal Kafka proof of concept and resource benchmark must be
completed before expanding the service deployment.

Use Kafka KRaft mode without ZooKeeper.

### 2.4 Security Boundary

Java services remain authoritative for authentication, permissions
and user approvals.

Python services must not independently approve sensitive operations.

Before desktop automation or other restricted operations execute,
the relevant Java service must validate the user's permissions and
required approval.

Kafka event delivery does not itself authorize an operation.

### 2.5 Microservices and Resource Strategy

The initial architecture has six logical deployable services.

The number of services does not mean every service must run
continuously on the development laptop.

Use controlled startup, shutdown and resource-aware testing.

Avoid unnecessary service splitting. Additional services may be
introduced only when justified by clear functional or operational
requirements.

## 3. High-Level System Architecture

The following diagram represents the intended service boundaries
and communication model.

```text
                    USER
                      |
             +--------+--------+
             |                 |
          Web App          Future Mobile
          Next.js          React Native
             |                 |
             +--------+--------+
                      |
                 HTTPS / REST
                      |
        +-------------+-------------+
        |       JAVA SERVICES       |
        |                           |
        | Identity & Security       |
        | Assistant & Conversation  |
        | Task & Automation         |
        +-------------+-------------+
                      |
              REST + Apache Kafka
                      |
        +-------------+-------------+
        |      PYTHON SERVICES     |
        |                           |
        | AI Intelligence           |
        | Voice Processing          |
        | Desktop Automation        |
        +-------------+-------------+
                      |
              External AI Providers
                 |           |
              Groq API    Ollama
                          Optional

             APACHE KAFKA (KRaft)
             Asynchronous Events

                 POSTGRESQL
             Persistent Application Data
```

This is a conceptual architecture, not an implemented system.

### 3.1 REST Communication

REST is used when a service needs an immediate response, such as:

- Frontend requests to Java APIs
- Authentication and permission checks
- Synchronous AI processing requests where appropriate
- Service health and configuration operations

### 3.2 Kafka Event Communication

Kafka is used for asynchronous communication.

Initial event candidates include:

- `AI_PROCESSING_REQUESTED`
- `AI_PROCESSING_COMPLETED`
- `AI_PROCESSING_FAILED`
- `TASK_REQUESTED`
- `TASK_APPROVAL_GRANTED`
- `TASK_EXECUTION_REQUESTED`
- `TASK_COMPLETED`
- `TASK_FAILED`
- `VOICE_PROCESSING_REQUESTED`
- `VOICE_PROCESSING_COMPLETED`

These are proposed event names. Exact schemas, topic names,
partitioning, retention and retry policies must be validated during
the Kafka proof of concept and implementation design.

### 3.3 Event Reliability

Kafka consumers must be designed for:

- Duplicate delivery and idempotent processing
- Controlled retries
- Dead-letter handling
- Correlation and trace identifiers
- Event schema compatibility
- Appropriate retention
- Sensitive-data minimisation

Events must not contain credentials or unnecessary personal data.

### 3.4 Database Ownership

Use one PostgreSQL instance initially where practical.

Each service must have clearly defined ownership of its data.
Service-owned schemas or equivalent logical boundaries should prevent
uncontrolled direct access to another service's data.

Cross-service data access should use documented APIs or events.

The physical database and deployment arrangement must be validated
against the permanent laptop's resource constraints.

## 4. Technology Baseline

| Area | Planned technology | Status |
|---|---|---|
| Core application | Java 21, Spring Boot | Selected |
| Architecture | Hybrid Java + Python microservices | Finalized |
| Java services | Spring Boot | Selected |
| Python services | Python 3.12 | Selected |
| Messaging | Apache Kafka, KRaft mode | Mandatory from first implementation |
| Synchronous communication | REST APIs | Selected |
| Web frontend | Next.js, React, TypeScript | Selected |
| Future mobile | React Native, Expo | Planned |
| Database | PostgreSQL | Selected |
| Vector search | pgvector | Planned; feasibility pending |
| Primary cloud AI | Groq | Selected; API limits and costs to verify |
| Optional local AI | Ollama | Optional; hardware feasibility pending |
| Speech recognition | Whisper | Selected; implementation approach pending |
| Speech synthesis | Piper | Selected; implementation approach pending |
| Workflow automation | n8n | Planned; deployment and licensing to verify |
| Database migrations | Flyway | Planned |
| API documentation | OpenAPI / Swagger | Planned |
| Backend testing | JUnit 5, Mockito | Planned |
| Python testing | pytest | Planned |
| Frontend testing | Playwright | Planned |
| API testing | Postman | Planned |
| Version control | Git and private GitHub repository | Set up and verified |
| Containerization | Docker | Deferred pending feasibility |

Technology selection does not mean installation, integration or testing
has been completed.

Kafka is an architectural requirement. Its minimal proof of concept,
client compatibility and hardware performance must be validated before
the full service implementation.

## 5. Initial Microservices and Responsibilities

The initial system contains six services.

### 5.1 Java Services

**1. Identity and Security Service**

- User authentication
- Authorization and permissions
- Roles and access policies
- Security-related APIs

**2. Assistant and Conversation Service**

- Main assistant APIs
- Conversation and message management
- Conversation persistence
- Coordination with Python AI Intelligence
- User-facing response coordination

**3. Task and Automation Service**

- Task management and scheduling
- Approval workflows
- Permission validation before restricted execution
- Integration coordination
- Execution status and audit records

### 5.2 Python Services

**4. AI Intelligence Service**

- LLM provider integration
- AI reasoning and response generation
- Prompt and context processing
- AI agents and tool selection
- RAG and embeddings
- Semantic retrieval
- AI memory extraction and summarisation
- Image, OCR and document intelligence

**5. Voice Processing Service**

- Whisper-based speech-to-text
- Piper-based text-to-speech
- Audio processing

**6. Desktop Automation Service**

- Controlled desktop automation
- Keyboard and mouse operations
- Screenshot and screen interaction
- Restricted application and file operations

### 5.3 Memory Responsibility

Memory is initially a responsibility shared across defined service
boundaries rather than a separate deployable service.

- Assistant and Conversation Service owns conversation persistence.
- AI Intelligence Service owns AI-based memory understanding,
  extraction, embeddings and semantic retrieval logic.
- PostgreSQL stores persistent data using defined ownership boundaries.

A separate Memory Service may be considered later if scale or
independent deployment requirements justify it.

### 5.4 Service Design Principles

- Keep service responsibilities clearly separated.
- Avoid duplicate business logic.
- Use REST for synchronous operations.
- Use Kafka for asynchronous event-driven workflows.
- Document API and event contracts.
- Keep Java as the authority for permissions and approvals.
- Keep Python services focused on AI and specialised capabilities.
- Avoid unnecessary service splitting on resource-constrained hardware.

The six services are initial logical deployment boundaries.
Their runtime arrangement must be benchmarked on the permanent laptop.

## 6. AI Provider Strategy

Python's AI Intelligence Service owns AI provider integration and
AI-related processing.

### Primary provider

Groq is the selected primary cloud AI provider.

The Python service must use a provider abstraction so that AI logic
is not tightly coupled to one provider.

### Optional local provider

Ollama is a possible local AI provider.

Its use depends on model requirements, available memory, CPU/GPU
compatibility and acceptable response time.

Local AI is optional, not a mandatory first-stage dependency.

### AI responsibilities

Python is responsible for:

- LLM requests and response processing
- Prompt construction and context preparation
- AI reasoning and agent workflows
- Model selection and routing
- RAG and embeddings
- Semantic retrieval and AI memory processing
- AI output evaluation and error handling

Java remains responsible for application-level security, business
rules, user permissions, approvals and persistence boundaries.

### Important requirements

- Keep API keys and credentials out of frontend applications.
- Store provider secrets securely.
- Handle provider timeouts, rate limits and failures.
- Provide a controlled fallback strategy where appropriate.
- Validate data privacy before sending personal information to an
  external AI provider.
- Do not assume that free-tier API access is unlimited or permanent.
- Do not allow AI output to bypass Java authorization controls.

## 7. Voice Architecture

Voice processing belongs to the Python Voice Processing Service.

Planned voice pipeline:

1. Capture user audio.
2. Send audio to the Python Voice Processing Service.
3. Convert speech to text using Whisper.
4. Send recognised text through the Java application APIs.
5. Java coordinates conversation and application workflows.
6. Python AI Intelligence processes the AI request.
7. Convert the response to speech using Piper.
8. Return audio to the user.

REST or another validated audio transport may be used for synchronous
audio operations. Kafka may be used for asynchronous voice-processing
events where appropriate.

A text-based interaction path must remain available if voice services
are unavailable.

Wake-word detection is a later feature, not a first-stage dependency.

The exact audio transport, model selection, processing location and
hardware requirements must be assessed before implementation.

## 8. Database and Memory

PostgreSQL is the selected primary relational database.

Expected data areas include:

- Users and access permissions
- Conversations and messages
- Tasks and task execution status
- Approval records
- Integration configuration
- Audit events
- Memory metadata and references
- AI-related memory and retrieval metadata

Service data ownership must be defined before implementation.

Use service-owned schemas or equivalent logical boundaries initially.
Services must not directly modify another service's owned data.

pgvector is planned for semantic/vector search.

It is not installed yet. Its compatibility, Windows installation
approach, resource usage and alternatives must be assessed before
implementation.

Database schema changes will be managed through Flyway.

Sensitive credentials must not be stored as ordinary plaintext data.

Kafka is for event communication, not a replacement for PostgreSQL
as the primary persistent application database.

## 9. Frontend Strategy

### Web

Next.js, React and TypeScript will provide the initial user interface.

The web application will communicate with the Java backend through
documented APIs.

It must not independently implement central business rules.

### Mobile

React Native with Expo is planned for a future Android application.

The mobile application will use the same backend APIs rather than
creating a separate backend.

Mobile implementation will begin only after the core backend contracts
and security model are stable.

## 10. Security and User Approval

Security is a foundational requirement.

The system must include:

- Authentication and authorization
- Least-privilege access
- Secure credential storage
- HTTPS for remote communication
- Input validation
- Audit logging
- Controlled file and system access
- Approval before sensitive or destructive actions
- Emergency stop mechanism
- Backup and recovery strategy

Actions such as deleting files, executing powerful system commands,
sending external messages or changing important settings must require
appropriate explicit authorization.

Desktop automation must operate within defined permission boundaries.

No AI-generated instruction should automatically bypass these controls.

## 11. Hardware and Deployment Constraints

### Permanent development laptop

The primary target machine is:

- HP 15q-ds0017TU
- Intel Core i3-7020U, 7th generation
- 2 cores / 4 threads
- 8 GB RAM
- SSD; capacity still to be confirmed
- Intel HD 620 integrated graphics
- Windows 10

**Operating system support risk:**

Microsoft ended standard support for Windows 10 on 14 October 2025
for the affected editions. Extended Security Updates and certain
LTSC editions have separate support arrangements.

Before using this laptop as a secure long-term JARVIS host, verify
its Windows edition, ESU enrollment (if applicable), and Windows 11
upgrade compatibility.

Until its security-support status is confirmed, treat it as a
development machine. Do not expose JARVIS services directly to the
public internet or store sensitive production data on it.

Design and development decisions must account for this hardware
and operating-system constraint.

Initial strategy:

- Prefer cloud AI over heavy local models.
- Avoid running many resource-intensive services together.
- Avoid depending on an Android emulator.
- Prefer testing Android on a physical device.
- Keep background services and memory consumption controlled.

### Temporary development laptop

The current temporary machine is:

- HP Pavilion Gaming Laptop 15-ec2xxx
- AMD Ryzen 5 5600H
- 8 GB RAM
- NVIDIA GTX 1650 4 GB
- 512 GB SSD
- Windows 11

It may be used for temporary setup and proof-of-concept work.

It is not the permanent hardware target. JARVIS must not depend on
its dedicated GPU or higher CPU performance.

Project files must remain backed up in the private GitHub repository.

## 12. Cost and Licensing Principles

- Prefer free and open-source tools where practical.
- Target zero recurring infrastructure cost initially.
- Do not introduce paid services without explicit approval.
- Verify licenses and commercial-use restrictions before adopting
  dependencies.
- Check API quotas, rate limits and possible usage charges.
- Evaluate hosting and remote-access costs before deployment.
- Do not assume a free tier will remain available indefinitely.

## 13. Development and Validation Strategy

Development should proceed incrementally while preserving the
finalized Hybrid Java + Python Microservices + Kafka architecture.

1. Finalize and commit architecture documentation.
2. Validate the Java, Python and frontend project foundations.
3. Define initial service boundaries, API contracts and data ownership.
4. Build a minimal Apache Kafka KRaft proof of concept.
5. Validate Java and Python Kafka producer/consumer interoperability.
6. Benchmark Kafka and PostgreSQL resource usage on the permanent
   8 GB RAM laptop.
7. Create the initial Java Spring Boot services.
8. Create the initial Python service foundations.
9. Implement authentication, authorization and approval boundaries.
10. Implement REST communication and initial Kafka event workflows.
11. Integrate Python AI Intelligence with the selected AI provider.
12. Add conversation persistence and AI memory capabilities.
13. Add voice and controlled desktop automation incrementally.
14. Build the web frontend against documented APIs.
15. Perform security, reliability and performance testing.
16. Plan mobile development and deployment.

Kafka is mandatory from the first application implementation.
The proof of concept is a validation stage, not a reason to defer
Kafka from the architecture.

Each major integration must have its prerequisites, risks and
proof-of-concept requirements assessed before full implementation.

Do not assume that all services can run simultaneously on the
permanent laptop. Measure resource usage and define practical
development and runtime profiles.

## 14. Open Technical Decisions

The following implementation details remain to be validated.
They do not change the finalized architecture.

- Exact Spring Boot version and dependency compatibility
- Java and Python service API contracts
- REST API conventions and versioning
- Kafka version and client-library compatibility
- Kafka topic names, schemas and versioning
- Kafka partitions, retention, retries and dead-letter strategy
- Kafka authentication and local security configuration
- Service-owned PostgreSQL schemas and data contracts
- Authentication mechanism and account model
- Remote access and deployment strategy
- PostgreSQL and pgvector installation approach
- Groq model selection, quotas and pricing
- Ollama model feasibility on the permanent laptop
- Whisper model and inference strategy
- Piper deployment and voice selection
- n8n deployment, licensing and resource usage
- Docker necessity and feasibility
- Backup, recovery and data-retention policy
- Service startup, shutdown and resource-management strategy

Each detail must be validated when its implementation stage approaches.

The following architecture decisions are already finalized:

- Hybrid Java and Python architecture
- Microservices architecture
- Java owns core application logic and security
- Python owns AI intelligence and specialised processing
- Apache Kafka is mandatory from the first implementation
- REST and Kafka serve different communication needs
- PostgreSQL is the primary database
- The permanent 8 GB RAM laptop is a hardware compatibility target

## 15. Current Project Status

Completed:

- Initial project workspace
- Project directory structure
- README and .gitignore
- Local Git repository
- Private GitHub repository
- Initial commits pushed and verified
- Temporary laptop development environment preparation
- Apache Kafka 4.4.0 KRaft proof of concept
- Java and Python Kafka interoperability
- Broker restart and message persistence validation
- Automated regression testing: four tests passed
- Initial resource benchmarking on the temporary laptop
- Infrastructure security review

Not yet completed:

- Architecture implementation
- Spring Boot application
- Python services
- Frontend application
- Database schema
- AI integration
- Voice pipeline
- Automation workflows
- Production deployment

---

**Architecture principle:** Build a secure, modular and resource-aware
system. Validate each major technical decision before committing to
implementation.

## 16. Kafka POC Validation

Validated on 1 December 2026 using the temporary development laptop.

| Component | Verified result |
|---|---|
| Apache Kafka | 4.4.0, single-node KRaft |
| Java | 21 |
| Spring Boot | 4.2.0 |
| Spring Kafka | 4.2.0 |
| Kafka Java client | 4.4.0 |
| Python | 3.12.10 |
| Python Kafka client | confluent-kafka 2.16.2 |
| PostgreSQL | 18.7 |
| Broker JVM heap | 256 MB initial, 512 MB maximum |
| Automated tests | 4 passed |
| Workload benchmark | 100 messages sent and received |
| Message persistence | Verified after broker restart |
| Kafka network binding | Localhost only |

The Kafka POC validates Java and Python interoperability and provides preliminary resource measurements. It does not establish production readiness or permanent laptop compatibility.

The finalized Hybrid Java + Python Microservices + Kafka architecture remains unchanged.

Permanent laptop validation, production event contracts, authentication, authorization, retry policies, dead-letter handling and service-level performance testing remain pending.

Detailed implementation, benchmark results, known limitations and migration instructions are available in [Kafka POC Documentation](../infrastructure/kafka-poc/README.md).
