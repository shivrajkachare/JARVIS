from collections.abc import Callable, Mapping

import jwt
from cryptography.hazmat.primitives.asymmetric.rsa import RSAPublicKey
from cryptography.hazmat.primitives.serialization import load_pem_public_key

from security_contracts.delegation import Grant, TlsPeer, VerifiedPeer, verify_grant

AUDIENCE = "ai-intelligence"
OPERATION = "generation.create"


class GenerationSecurity:
    def __init__(self, *, peer: Callable[[dict], TlsPeer | VerifiedPeer | None], issuer: str,
                 trust_expires: float, keys: Mapping[str, bytes], clients: frozenset[str]):
        if not callable(peer) or not issuer or not keys or not clients:
            raise ValueError("Generation trust configuration is incomplete")
        self._peer = peer
        self._issuer = issuer
        self._expires = trust_expires
        self._clients = frozenset(clients)
        self._keys = {}
        for kid, pem in keys.items():
            try:
                key = load_pem_public_key(pem)
                if not isinstance(key, RSAPublicKey) or key.key_size < 2048:
                    raise ValueError()
            except (ValueError, TypeError):
                raise ValueError("Invalid generation trust key") from None
            self._keys[kid] = key

    def authenticate(self, scope: dict, token: str, conversation_id: str) -> Grant | None:
        # Only a trusted connector implements this resolver. No header fallback is supported.
        peer = self._peer(scope)
        if peer is None:
            return None
        return verify_grant(
            peer, token, issuer=self._issuer, trust_expires=self._expires, keys=frozenset(self._keys),
            audience=AUDIENCE, operation=OPERATION, allowed_operations={OPERATION: self._clients},
            resource=conversation_id, verify_rs256=self._decode,
        )

    def _decode(self, token: str) -> tuple[dict, dict]:
        header = jwt.get_unverified_header(token)
        if set(header) != {"alg", "typ", "kid"} or header["typ"] != "jarvis-delegation+jwt":
            raise ValueError("Invalid generation grant header")
        decoded = jwt.decode_complete(
            token, self._keys[header["kid"]], algorithms=["RS256"], issuer=self._issuer, audience=AUDIENCE,
            options={"require": ["iss", "aud", "sub", "sid", "iat", "nbf", "exp", "jti"]},
        )
        return decoded["header"], decoded["payload"]
