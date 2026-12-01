# JARVIS – Personal AI Operating System

JARVIS is a personal AI operating system designed to provide a unified
interface for AI conversations, voice interaction, personal memory,
task automation and controlled system operations.

## Project Status

Architecture finalized and temporary development environment prepared.

The Apache Kafka KRaft proof of concept has been implemented and
successfully validated using Java 21, Spring Boot and Python 3.12.

Completed Kafka validations:

- Kafka broker installation and KRaft configuration.
- Java and Python producer/consumer integration.
- Bidirectional Java and Python communication through Kafka.
- Broker restart, recovery and message persistence.
- Automated regression testing: 4 tests passed.
- Initial CPU and RAM benchmarking.
- Infrastructure security review.

See [Kafka POC Documentation](infrastructure/kafka-poc/README.md)
for implementation details, configuration, benchmark results,
known limitations and migration instructions.

Core JARVIS application implementation has not started.

Permanent target laptop compatibility testing remains pending.

## Finalized Architecture

JARVIS follows a Hybrid Java + Python Microservices Architecture.

### Java – Core Application

- Java 21 and Spring Boot
- Identity, authentication and authorization
- Assistant and conversation management
- Tasks, scheduling and approval workflows
- Business rules, integrations and audit logging

### Python – AI and Specialised Capabilities

- Python 3.12
- AI intelligence, LLM integration and orchestration
- RAG, embeddings and semantic retrieval
- AI memory processing and agents
- Voice processing using Whisper and Piper
- Desktop automation, OCR and specialised processing

### Messaging and Data

- Apache Kafka is mandatory from the first implementation.
- Kafka uses KRaft mode without ZooKeeper.
- REST is used for synchronous communication.
- Kafka is used for asynchronous events.
- PostgreSQL is the primary database.
- pgvector integration is planned, subject to feasibility validation.

### AI Providers

- Primary cloud AI provider: Groq
- Optional local AI provider: Ollama

### Client Applications

- Web: Next.js, React and TypeScript
- Future mobile application: React Native and Expo

## Initial Microservices

**Java services**

1. Identity and Security Service
2. Assistant and Conversation Service
3. Task and Automation Service

**Python services**

4. AI Intelligence Service
5. Voice Processing Service
6. Desktop Automation Service

Memory responsibilities initially belong to the Assistant and AI
Intelligence services. A separate Memory Service is not required
for the initial implementation.

## Architecture Principles

- Keep Java authoritative for business logic, permissions and approvals.
- Use Python for AI intelligence and specialised capabilities.
- Use REST for synchronous requests and Kafka for asynchronous events.
- Do not allow AI-generated instructions to bypass security controls.
- Require approval for sensitive or destructive operations.
- Maintain audit logs and an emergency stop mechanism.
- Design for the permanent 8 GB RAM development laptop.
- Prefer cloud AI initially and benchmark local processing.
- Prefer free and open-source technologies where practical.
- Evaluate cost, security, licensing and feasibility before integration.

## Repository Structure

- backend/ – Java Spring Boot services
- python-services/ – Python AI and supporting services
- frontend/ – Next.js web application
- mobile/ – Future React Native application
- infrastructure/ – Infrastructure and deployment configuration
- docs/ – Architecture and technical documentation
- scripts/ – Utility scripts

## Development Environment

- Java: 21
- Python: 3.12
- Node.js: 26
- PostgreSQL: 18
- Git: installed and configured
- IDE: IntelliJ IDEA

## Development Approach

1. Finalize and validate architecture documentation.
2. Define service boundaries, APIs and data ownership.
3. Build and benchmark the Kafka KRaft proof of concept.
4. Establish Java and Python microservice foundations.
5. Implement REST and Kafka communication.
6. Add security, AI intelligence and memory.
7. Develop the web frontend.
8. Add voice and controlled desktop automation.
9. Perform security, reliability and performance testing.
10. Plan mobile development and deployment.

## Hardware Compatibility

The permanent target is the HP 15q-ds0017TU with an Intel i3-7020U,
8 GB RAM and Intel HD 620 graphics.

The temporary development laptop must not determine the minimum
hardware requirements.

Cloud AI is preferred initially. Local AI and simultaneous service
execution must be benchmarked on the permanent target machine.

## Important

Architecture decisions are finalized.

The Kafka proof of concept has been implemented and validated on
the temporary development laptop.

Core application implementation, permanent laptop compatibility,
production security and remaining technology integrations must
be independently validated before being marked complete.
