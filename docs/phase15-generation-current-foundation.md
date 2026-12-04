# Phase 15 — Generation current-authority foundation

The AI workload can ask Identity to recheck an exact previously issued generation grant
over direct mTLS at POST /api/v1/auth/ai-generation/current. Identity compares the
persisted grant's complete metadata to the requested receipt, checks the verified AI
peer, configured route rules, both current permissions, and expiry. The request carries
only grant metadata, not user text. The Python client is loopback HTTPS only, uses
operator-provided TLS trust and client credentials, has a bounded deadline and accepts
only HTTP 204 without redirects.

This is an unbound foundation. It does not activate any route, provision trust,
change an existing security profile, connect to a database, or send text to Groq.
The runtime must configure distinct, reviewed permissions including external disclosure
authorization and retain current Assistant-owned source revision and consent checks.
The Identity decision alone is not a full generation/disclosure policy. The separate
AI journal continues to enforce replay and deletion barriers. Production acceptance
requires actual Identity/AI certificates, durable audit and session storage, consent
and source authority wiring, and negative/revocation tests over live mTLS.

Focused tests: Python tests/test_identity_current.py and Identity
GenerationCurrentReceiptTest. The Python transport tests use synthetic grants and
a mock HTTP transport, not a live Identity server.
