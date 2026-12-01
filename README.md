# JARVIS – Personal AI Operating System

JARVIS is a personal AI operating system designed to provide a unified
interface for AI conversations, voice interaction, task automation,
memory and controlled system operations.

## Project Status

Planning and environment preparation.
Application implementation has not started.

## Architecture

JARVIS follows a hybrid Java and Python architecture.

- Backend: Java 21 and Spring Boot
- Supporting services: Python 3.12
- Web frontend: Next.js, React and TypeScript
- Future mobile application: React Native and Expo
- Database: PostgreSQL with planned pgvector integration
- Workflow automation: n8n
- Primary cloud AI provider: Groq
- Optional local AI provider: Ollama
- Speech-to-text: Whisper
- Text-to-speech: Piper

## Architecture Principles

- Java Spring Boot is the central backend.
- Python provides specialised supporting services.
- All frontend applications communicate through backend APIs.
- Start with a modular monolith.
- Use secure authentication and authorization.
- Require approval for sensitive or destructive operations.
- Maintain audit logs and an emergency stop mechanism.
- Prefer free and open-source technologies where practical.
- Evaluate cost, security, licensing and feasibility before integration.

## Repository Structure

- backend/ – Java Spring Boot application
- python-services/ – Python supporting services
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

1. Complete environment preparation.
2. Document and validate the architecture.
3. Build the central Java backend.
4. Add supporting services incrementally.
5. Develop the web frontend.
6. Integrate AI and voice capabilities.
7. Add security, testing and automation.
8. Plan mobile development.

## Important

This project is under active planning. Technologies and integrations
must be validated before implementation.
