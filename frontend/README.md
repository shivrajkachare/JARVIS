# JARVIS Web

The web client uses Next.js App Router, React and strict TypeScript. It is a lightweight chat-shell foundation; authentication and live Assistant access remain gated.

Pinned versions validated here: Next.js 16.4.6, React/React DOM 19.3.1, TypeScript 5.9.3, ESLint 10.16.0 and the Next.js 16.4.6, React Hooks 7.1.1 and TypeScript ESLint 8.74.0 plugins. Node.js 26.14.0 and npm 11.21.3 meet the framework requirements. ESLint 10 uses the compatible plugins directly; the full Next.js preset includes plugins that declare support through ESLint 9. The lockfile also pins the React and Node type packages.

## Run locally

From `D:\JARVIS\frontend` in PowerShell:

```powershell
npm.cmd ci
$env:JARVIS_FRONTEND_MODE = "fixture"
npm.cmd run dev
```

Open `http://127.0.0.1:3000`. Fixture conversations and generated replies are synthetic and stay in component memory for the current browser session. They are labeled as fixture output and do not call Java, Python or Groq.

`JARVIS_FRONTEND_MODE` is server-only. Copy `.env.example` to a local `.env` if desired. Only the exact value `fixture` in a non-production environment enables the fixture. An absent or unknown value disables messaging, and production always disables fixture mode. `backend` selects the same-origin BFF path, but its route deliberately returns an RFC 9457 `503` until verified BFF authentication, session/CSRF handling, Identity handoff and Assistant acceptance are implemented. The browser receives no backend URL or bearer token. Do not use request headers or payloads as caller identity, add `NEXT_PUBLIC_` authentication settings, or store real credentials in browser storage.

## Checks

Run sequentially to suit available resources:

```powershell
npm.cmd run typecheck
npm.cmd run lint
npm.cmd test
npm.cmd run build
```

The tests use Node's built-in test runner. The frontend binds development and start servers to loopback. No real credentials or external services are needed for fixture mode.

## Contract and scope

Frontend DTOs follow the Assistant v1 OpenAPI conversation/message shapes. The API adapter uses `/api/v1/conversations`; its Next.js handler is intentionally unavailable until the approved server-side BFF trust and authentication flow is ready. Assistant remains authoritative for conversation ownership and Identity remains authoritative for authentication and permissions. Memory, retrieval, provider integrations and external actions are outside this milestone.
