import asyncio
from dataclasses import replace
from types import SimpleNamespace
from urllib.parse import parse_qs
from uuid import uuid4
import time

import httpx
import pytest

from ai_intelligence.identity_current import IdentityGenerationCurrent, _endpoint
from security_contracts.delegation import Grant


def fixture():
    token, subject, session, resource = (str(uuid4()) for _ in range(4))
    return Grant(token, subject, session, "next-bff", "assistant-conversation",
                 "ai-intelligence", "generation.create", resource, int(time.time()) + 30)


def test_every_phase_checks_current_identity_and_exact_grant():
    async def run():
        grant = fixture()
        calls = []

        def handle(request):
            calls.append(request)
            assert str(request.url) == "https://127.0.0.1:8101/api/v1/auth/ai-generation/current"
            assert request.method == "POST"
            assert parse_qs(request.content.decode("ascii")) == {
                "grant": [grant.token_id], "resource": [grant.resource], "subject": [grant.subject],
                "session": [grant.session], "client": [grant.client], "expires": [str(grant.expires)]}
            return httpx.Response(204 if len(calls) < 3 else 403)

        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as client:
            policy = IdentityGenerationCurrent("https://127.0.0.1:8101", client)
            turn = SimpleNamespace(conversationId=grant.resource)
            assert await policy(grant, turn, "receive")
            assert await policy(grant, turn, "disclose")
            assert not await policy(grant, turn, "return")
            assert len(calls) == 3
    asyncio.run(run())


@pytest.mark.parametrize("origin", [
    "http://127.0.0.1:8101", "https://example.com:8101", "https://localhost",
    "https://localhost:0", "https://127.0.0.1:65536", "https://localhost:8101/path",
    "https://user@localhost:8101", "https://localhost:8101?x=y",
])
def test_rejects_untrusted_origin(origin):
    with pytest.raises(ValueError):
        _endpoint(origin)


@pytest.mark.parametrize("status", [200, 301, 302, 401, 403, 404, 429, 500, 503])
def test_non_204_and_redirect_are_denied(status):
    async def run():
        grant = fixture()
        seen = []
        def handle(request):
            seen.append(request.url)
            return httpx.Response(status, headers={"Location": "https://example.invalid/"})
        async with httpx.AsyncClient(transport=httpx.MockTransport(handle), follow_redirects=True) as client:
            policy = IdentityGenerationCurrent("https://localhost:8101", client)
            assert not await policy(grant, SimpleNamespace(conversationId=grant.resource), "disclose")
            assert len(seen) == 1
    asyncio.run(run())


def test_invalid_grant_resource_and_phase_never_reach_identity():
    async def run():
        grant = fixture()
        async with httpx.AsyncClient(transport=httpx.MockTransport(
                lambda _: pytest.fail("Invalid request reached Identity"))) as client:
            policy = IdentityGenerationCurrent("https://localhost:8101", client)
            turn = SimpleNamespace(conversationId=grant.resource)
            for invalid in (replace(grant, expires=0), replace(grant, audience="voice-processing"),
                            replace(grant, actor="nextjs-bff"), replace(grant, operation="other"),
                            replace(grant, token_id="invalid")):
                assert not await policy(invalid, turn, "receive")
            assert not await policy(grant, SimpleNamespace(conversationId=str(uuid4())), "receive")
            assert not await policy(grant, turn, "other")
    asyncio.run(run())


def test_network_error_fails_closed():
    async def run():
        grant = fixture()
        def handle(request):
            raise httpx.ConnectError("synthetic failure", request=request)
        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as client:
            policy = IdentityGenerationCurrent("https://localhost:8101", client)
            assert not await policy(grant, SimpleNamespace(conversationId=grant.resource), "disclose")
    asyncio.run(run())


def test_deadline_fails_closed():
    async def run():
        grant = fixture()
        async def handle(_request):
            await asyncio.sleep(10)
            pytest.fail("Deadline did not cancel the request")
        async with httpx.AsyncClient(transport=httpx.MockTransport(handle)) as client:
            policy = IdentityGenerationCurrent("https://localhost:8101", client)
            assert not await policy(grant, SimpleNamespace(conversationId=grant.resource), "disclose")
    asyncio.run(run())
