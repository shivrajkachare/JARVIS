import asyncio
import base64
import hashlib
import json
import ssl
import time
from contextlib import aclosing
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from ai_intelligence.app import create_app
from ai_intelligence.generation import PATH, GenerationReceiver
from ai_intelligence.generation_journal import Decision, State
from ai_intelligence.generation_security import GenerationSecurity
from ai_intelligence.groq_provider import ProviderSettings, create_provider
from ai_intelligence.provider import ProviderFailure, ProviderInput


class JournalFixture:
    def __init__(self):
        self.audits = {}
        self.executions = {}
        self.available = True

    async def reserve(self, grant, message, correlation, fingerprint, claim):
        if not self.available:
            raise RuntimeError("private database diagnostic")
        if grant.token_id in self.audits:
            return Decision(State.GRANT_REJECTED)
        self.audits[grant.token_id] = (grant.subject, grant.session, correlation)
        key = (grant.subject, grant.resource, message)
        if key not in self.executions:
            self.executions[key] = (fingerprint, claim, None)
            return Decision(State.RESERVED)
        stored, _, text = self.executions[key]
        if text is not None and stored == fingerprint:
            return Decision(State.COMPLETED, text)
        return Decision(State.CONFLICT)

    async def complete(self, grant, message, claim, text):
        key = (grant.subject, grant.resource, message)
        fingerprint, owner, stored = self.executions[key]
        if owner != claim or stored is not None:
            return False
        self.executions[key] = (fingerprint, owner, text)
        return True


@pytest.fixture(scope="module")
def signing_key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


class Flow:
    def __init__(self, key, transport, *, concurrency=2):
        self.key = key
        self.body = {"schemaVersion": 1, "conversationId": str(uuid4()), "messageId": str(uuid4()),
                     "correlationId": str(uuid4()), "text": "synthetic turn"}
        self.subject, self.session = str(uuid4()), str(uuid4())
        self.journal = JournalFixture()
        self.authorized = True
        self.peer_available = True
        self.policy_phases = []
        peer = Mock(spec=ssl.SSLSocket)
        peer.server_side = True
        peer.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        peer.context.verify_mode = ssl.CERT_REQUIRED
        peer.version.return_value = "TLSv1.3"
        peer.getpeercert.side_effect = lambda binary_form=False: b"synthetic-peer" if binary_form else {
            "notBefore": "Jan  1 00:00:00 2020 GMT", "notAfter": "Jan  1 00:00:00 2040 GMT",
            "subjectAltName": (("URI", "urn:jarvis:service:assistant-conversation"),),
        }
        public = key.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo)
        security = GenerationSecurity(peer=lambda scope: peer if self.peer_available else None,
                                      issuer="fixture-issuer", trust_expires=time.time() + 120,
                                      keys={"fixture": public}, clients=frozenset({"nextjs-bff"}))
        self.provider = create_provider(ProviderSettings(provider="groq", external_disclosure=True),
                                        environment={"GROQ_API_KEY": "fixture-key"},
                                        transport=httpx.MockTransport(transport))
        receiver = GenerationReceiver(security=security, journal=self.journal, provider=self.provider,
                                      policy=self.policy, fingerprint_key=b"f" * 32, concurrency=concurrency)
        self.app = create_app()
        receiver.install(self.app)

    async def policy(self, grant, turn, phase):
        self.policy_phases.append(phase)
        return self.authorized and grant.subject == self.subject and grant.session == self.session

    def token(self, *, kid="fixture", **overrides):
        now = int(time.time())
        thumbprint = base64.urlsafe_b64encode(hashlib.sha256(b"synthetic-peer").digest()).decode().rstrip("=")
        claims = {
            "iss": "fixture-issuer", "aud": "ai-intelligence", "act": {"sub": "assistant-conversation"},
            "sub": self.subject, "sid": self.session, "client_id": "nextjs-bff", "jti": str(uuid4()),
            "scope": "generation.create", "resource": self.body["conversationId"], "cnf": {"x5t#S256": thumbprint},
            "iat": now, "nbf": now, "exp": now + 50,
        }
        return jwt.encode(claims | overrides, self.key, algorithm="RS256",
                          headers={"kid": kid, "typ": "jarvis-delegation+jwt"})

    def client(self):
        return httpx.AsyncClient(transport=httpx.ASGITransport(app=self.app), base_url="http://test")

    async def submit(self, client, token=None, *, body=None, headers=None):
        turn = self.body if body is None else body
        return await client.post(PATH, json=turn, headers={
            "Authorization": "Bearer " + (self.token() if token is None else token),
            "Idempotency-Key": turn["messageId"], "X-Correlation-Id": turn["correlationId"],
            **(headers or {}),
        })


def provider_reply(text="synthetic reply"):
    return httpx.Response(200, json={
        "id": "fixture", "object": "chat.completion", "created": 100, "model": "openai/gpt-oss-20b",
        "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": text}}],
    })


def test_contract_and_successful_replay(signing_key):
    async def run():
        calls = []

        def transport(request):
            assert str(request.url) == "https://api.groq.com/openai/v1/chat/completions"
            assert request.headers["authorization"] == "Bearer fixture-key"
            calls.append(json.loads(request.content))
            return provider_reply()

        flow = Flow(signing_key, transport)
        contract = json.loads((Path(__file__).resolve().parents[3] / "backend/assistant-conversation/src/main/"
                               "resources/contracts/ai-generation-v1.openapi.json").read_text(encoding="utf-8"))
        assert contract["paths"][PATH]["post"]["operationId"] == "generateAssistantReply"
        token = flow.token()
        async with aclosing(flow.provider), flow.client() as client:
            answer = await flow.submit(client, token)
            assert answer.status_code == 200
            assert answer.json() == flow.body | {"text": "synthetic reply"}
            assert set(answer.json()) == set(contract["components"]["schemas"]["GenerationResponse"]["required"])
            assert answer.headers["x-correlation-id"] == flow.body["correlationId"]
            assert (await flow.submit(client, token)).status_code == 401
            fresh = flow.body | {"correlationId": str(uuid4())}
            assert (await flow.submit(client, body=fresh)).json() == fresh | {"text": "synthetic reply"}
            assert (await flow.submit(client, body=fresh | {"text": "changed"})).status_code == 409
        assert len(calls) == 1
        assert calls[0]["messages"] == [{"role": "user", "content": "synthetic turn"}]
        assert "tools" not in calls[0] and "user" not in calls[0] and not calls[0]["include_reasoning"]
        assert calls[0]["max_completion_tokens"] == 512
        assert len(flow.journal.audits) == 3
    asyncio.run(run())


def test_security_and_input_failures_never_reach_provider(signing_key):
    async def run():
        flow = Flow(signing_key, lambda request: pytest.fail("Unexpected provider call"))
        async with aclosing(flow.provider), flow.client() as client:
            flow.peer_available = False
            denied = await flow.submit(client, headers={"X-Client-Cert": "forged-certificate"})
            assert denied.status_code == 401 and denied.headers["www-authenticate"] == "Bearer"
            flow.peer_available = True
            for token in (flow.token(kid="unknown"), flow.token(aud="other"),
                          flow.token(resource=str(uuid4())), flow.token(scope="other"),
                          flow.token(act={"sub": "voice-processing"}), flow.token(cnf={"x5t#S256": "wrong"}),
                          flow.token(exp=int(time.time()) - 1), flow.token()[:-20] + "x" * 20):
                answer = await flow.submit(client, token)
                assert answer.status_code == 401
                assert token not in answer.text and "synthetic turn" not in answer.text
            assert (await flow.submit(client, flow.token(sid=str(uuid4())))).status_code == 403
            assert (await flow.submit(client, headers={"Idempotency-Key": str(uuid4())})).status_code == 400
            for text in ("é" * 8193, "\ud800", "\0", ""):
                if text == "\ud800":
                    assert (await client.post(PATH, content=json.dumps(flow.body | {"text": text}),
                                              headers={"Authorization": "Bearer " + flow.token(),
                                                       "Content-Type": "application/json"})).status_code == 422
                else:
                    assert (await flow.submit(client, body=flow.body | {"text": text})).status_code == 422
            assert (await flow.submit(client, body=flow.body | {"schemaVersion": True})).status_code == 422
            assert (await flow.submit(client, body=flow.body | {"subject": flow.subject})).status_code == 422
            assert (await client.post(PATH, content=b" " * 100_001, headers={
                "Authorization": "Bearer " + flow.token(), "Content-Type": "application/json"})).status_code == 413
            flow.journal.available = False
            unavailable = await flow.submit(client)
            assert unavailable.status_code == 503 and "private database diagnostic" not in unavailable.text
        assert not flow.journal.audits
    asyncio.run(run())


@pytest.mark.parametrize("concurrency, expected", [(1, 429), (2, 409)])
def test_concurrency_bounds_and_duplicate_reservation(signing_key, concurrency, expected):
    async def run():
        entered, release = asyncio.Event(), asyncio.Event()

        async def transport(request):
            entered.set()
            await release.wait()
            return provider_reply()

        flow = Flow(signing_key, transport, concurrency=concurrency)
        async with aclosing(flow.provider), flow.client() as client:
            first = asyncio.create_task(flow.submit(client))
            await asyncio.wait_for(entered.wait(), 2)
            try:
                assert (await flow.submit(client)).status_code == expected
            finally:
                release.set()
                assert (await first).status_code == 200
    asyncio.run(run())


@pytest.mark.parametrize("failure, expected", [("timeout", 504), ("rate", 429), ("malformed", 503), ("oversized", 503)])
def test_provider_errors_do_not_repeat_ambiguous_work(signing_key, failure, expected):
    async def run():
        count = 0

        def transport(request):
            nonlocal count
            count += 1
            if failure == "timeout":
                raise httpx.ReadTimeout("private timeout", request=request)
            if failure == "rate":
                return httpx.Response(429, headers={"Retry-After": "60"}, json={"error": "private response"})
            return httpx.Response(200, content=b"x" * 65537 if failure == "oversized" else b"{broken",
                                  headers={"Content-Type": "application/json"})

        flow = Flow(signing_key, transport)
        async with aclosing(flow.provider), flow.client() as client:
            answer = await flow.submit(client)
            assert answer.status_code == expected
            assert "private" not in answer.text
            if failure == "rate":
                assert answer.headers["retry-after"] == "60"
            assert (await flow.submit(client)).status_code == 409
        assert count == 1
    asyncio.run(run())


def test_groq_retry_rechecks_disclosure_and_missing_credentials_fail_closed(signing_key):
    settings = ProviderSettings(provider="groq", external_disclosure=True)
    with pytest.raises(ProviderFailure, match="PROVIDER_CREDENTIAL_UNAVAILABLE"):
        create_provider(settings, environment={})
    with pytest.raises(ProviderFailure, match="PROVIDER_DISABLED"):
        create_provider(ProviderSettings(provider="ollama"), environment={})

    async def run():
        count = 0

        def transport(request):
            nonlocal count
            count += 1
            flow.authorized = False
            return httpx.Response(429, headers={"Retry-After": "0"}, json={"error": "synthetic"})

        flow = Flow(signing_key, transport)
        async with aclosing(flow.provider), flow.client() as client:
            assert (await flow.submit(client)).status_code == 403
        assert count == 1
    asyncio.run(run())


def test_connect_retry_is_bounded_and_context_limit_blocks_transport(signing_key):
    async def run():
        attempts = 0

        def transport(request):
            nonlocal attempts
            attempts += 1
            if attempts == 1:
                raise httpx.ConnectError("fixture connection failure")
            return provider_reply()

        flow = Flow(signing_key, transport)
        async with aclosing(flow.provider), flow.client() as client:
            assert (await flow.submit(client)).status_code == 200
            assert attempts == 2 and flow.policy_phases.count("disclose") == 3

            async def deny():
                pytest.fail("Oversized context reached the authorization boundary")

            with pytest.raises(ProviderFailure, match="PROVIDER_CONTEXT_LIMIT"):
                await flow.provider.generate(ProviderInput("é" * 4096), deny)
            assert attempts == 2
    asyncio.run(run())
