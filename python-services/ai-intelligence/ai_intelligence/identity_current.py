"""Current Identity decision over direct mTLS, not a complete disclosure policy."""
import asyncio
import re
import time
from urllib.parse import urlsplit

import httpx

from security_contracts.delegation import Grant, tls_context


_PATH = "/api/v1/auth/ai-generation/current"
_PHASES = frozenset({"receive", "disclose", "return"})
_UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
_CLIENT = re.compile(r"[a-z][a-z0-9._-]{0,79}")


def _endpoint(origin: str) -> str:
    if not isinstance(origin, str) or not re.fullmatch(
            r"https://(?:127[.]0[.]0[.]1|localhost):[0-9]{1,5}", origin):
        raise ValueError("Identity must use an explicit loopback HTTPS origin")
    port = urlsplit(origin).port
    if port is None or port == 0:
        raise ValueError("Invalid Identity port")
    return origin + _PATH


class IdentityGenerationCurrent:
    """Checks the exact grant at Identity. Compose with current source/consent policy."""

    def __init__(self, origin: str, client: httpx.AsyncClient):
        self._endpoint = _endpoint(origin)
        self._client = client

    async def __call__(self, grant: Grant, turn, phase: str) -> bool:
        if (not isinstance(grant, Grant) or phase not in _PHASES
                or grant.actor != "assistant-conversation" or grant.audience != "ai-intelligence"
                or grant.operation != "generation.create" or grant.resource != turn.conversationId
                or not all(isinstance(value, str) and _UUID.fullmatch(value)
                           for value in (grant.token_id, grant.subject, grant.session, grant.resource))
                or not isinstance(grant.client, str) or not _CLIENT.fullmatch(grant.client)
                or type(grant.expires) is not int or not time.time() < grant.expires):
            return False
        fields = {"grant": grant.token_id, "resource": grant.resource, "subject": grant.subject,
                  "session": grant.session, "client": grant.client, "expires": str(grant.expires)}
        try:
            async with asyncio.timeout(1):
                async with self._client.stream("POST", self._endpoint, data=fields,
                                               follow_redirects=False) as response:
                    return response.status_code == 204 and time.time() < grant.expires
        except (httpx.HTTPError, TimeoutError):
            return False

    async def aclose(self):
        await self._client.aclose()


def create_identity_current(*, origin: str, ca_file: str, certificate: str,
                            private_key: str) -> IdentityGenerationCurrent:
    _endpoint(origin)
    context = tls_context(server=False, ca_file=ca_file, certificate=certificate, private_key=private_key)
    client = httpx.AsyncClient(verify=context, trust_env=False, follow_redirects=False,
                               timeout=httpx.Timeout(1), limits=httpx.Limits(
                                   max_connections=4, max_keepalive_connections=2))
    return IdentityGenerationCurrent(origin, client)
