"""Offline TLS and delegation policy shared by AI and Voice adapters.

The transport supplies its own verified TLS peer and the JOSE adapter
supplies signature-verified claims. No ASGI headers cross either boundary.
"""

import base64
import hashlib
import re
import ssl
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass

_UUID4 = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
_IDENTIFIER = re.compile(r"[a-z][a-z0-9._-]{0,79}")
_COMPACT = re.compile(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
_TYPE = "jarvis-delegation+jwt"
TlsPeer = ssl.SSLSocket | ssl.SSLObject


@dataclass(frozen=True)
class VerifiedPeer:
    """Evidence produced by an owned TLS connector after client authentication."""
    identity: str
    thumbprint: str
    expires: float


@dataclass(frozen=True)
class Grant:
    token_id: str
    subject: str
    session: str
    client: str
    actor: str
    audience: str
    operation: str
    resource: str
    expires: int


def tls_context(*, server: bool, ca_file: str, certificate: str, private_key: str) -> ssl.SSLContext:
    """Load only operator-supplied trust. Clients must pass the expected server hostname."""
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER if server else ssl.PROTOCOL_TLS_CLIENT)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.verify_mode = ssl.CERT_REQUIRED
    context.verify_flags |= ssl.VERIFY_X509_STRICT
    context.load_verify_locations(cafile=ca_file)
    context.load_cert_chain(certificate, private_key)
    return context


def verified_peer(socket: TlsPeer, identity: str, now: float) -> tuple[str, float]:
    """Check the exact client SAN on a direct server-side TLS connection."""
    if not (isinstance(socket, (ssl.SSLSocket, ssl.SSLObject)) and socket.server_side
            and socket.context.verify_mode == ssl.CERT_REQUIRED
            and socket.version() in {"TLSv1.2", "TLSv1.3"}):
        raise ValueError("Unverified service peer")
    cert = socket.getpeercert()
    der = socket.getpeercert(binary_form=True)
    if not cert or not der:
        raise ValueError("Unverified service peer")
    expiry = ssl.cert_time_to_seconds(cert["notAfter"])
    starts = ssl.cert_time_to_seconds(cert["notBefore"])
    uris = [value for kind, value in cert.get("subjectAltName", ()) if kind == "URI"]
    if uris != [f"urn:jarvis:service:{identity}"] or not starts <= now < expiry:
        raise ValueError("Unverified service peer")
    digest = base64.urlsafe_b64encode(hashlib.sha256(der).digest()).rstrip(b"=")
    return digest.decode("ascii"), expiry


def verify_grant(
    socket: TlsPeer | VerifiedPeer,
    compact: str,
    *,
    issuer: str,
    trust_expires: float,
    keys: frozenset[str],
    audience: str,
    operation: str,
    allowed_operations: Mapping[str, frozenset[str]],
    resource: str,
    verify_rs256: Callable[[str], tuple[Mapping[str, object], Mapping[str, object]]],
    clock: Callable[[], float] = time.time,
) -> Grant | None:
    """Verify the peer and signed grant before local authorization and durable consumption."""
    try:
        now = clock()
        actor = "assistant-conversation"
        if (audience not in {"ai-intelligence", "voice-processing"}
                or operation not in allowed_operations
                or not isinstance(compact, str) or len(compact) > 4096
                or not _COMPACT.fullmatch(compact)
                or not now < trust_expires):
            return None
        if isinstance(socket, VerifiedPeer):
            if socket.identity != actor or not now < socket.expires:
                return None
            thumbprint, cert_expires = socket.thumbprint, socket.expires
        else:
            thumbprint, cert_expires = verified_peer(socket, actor, now)
        header, claims = verify_rs256(compact)
        client = claims.get("client_id")
        aud = claims.get("aud")
        issued, expiry = claims.get("iat"), claims.get("exp")
        identifiers = [claims.get(name) for name in ("jti", "sub", "sid", "resource")]
        if (set(header) != {"alg", "typ", "kid"} or header["alg"] != "RS256"
                or header["typ"] != _TYPE or header["kid"] not in keys
                or claims.get("iss") != issuer or aud not in (audience, [audience])
                or claims.get("act") != {"sub": actor}
                or claims.get("cnf") != {"x5t#S256": thumbprint}
                or claims.get("scope") != operation or claims.get("resource") != resource
                or not isinstance(client, str) or not _IDENTIFIER.fullmatch(client)
                or client not in allowed_operations[operation]
                or not all(isinstance(value, str) and _UUID4.fullmatch(value) for value in identifiers)
                or type(issued) is not int or type(claims.get("nbf")) is not int
                or type(expiry) is not int or issued != claims["nbf"]
                or not issued <= now < expiry <= min(issued + 60, trust_expires, cert_expires)):
            return None
        return Grant(*identifiers[:3], client, actor, audience, operation, resource, expiry)
    except Exception:
        # Driver and decoder failures may include credential values.
        return None


def authorize(
    socket: TlsPeer,
    compact: str,
    *,
    issuer: str,
    trust_expires: float,
    keys: frozenset[str],
    audience: str,
    operation: str,
    allowed_operations: Mapping[str, frozenset[str]],
    resource: str,
    verify_rs256: Callable[[str], tuple[Mapping[str, object], Mapping[str, object]]],
    local_policy: Callable[[Grant], bool],
    use_once_with_audit: Callable[[Grant], bool],
    clock: Callable[[], float] = time.time,
) -> bool:
    """Verify, authorize and atomically consume the grant with its required audit."""
    grant = verify_grant(
        socket, compact, issuer=issuer, trust_expires=trust_expires, keys=keys, audience=audience,
        operation=operation, allowed_operations=allowed_operations, resource=resource,
        verify_rs256=verify_rs256, clock=clock,
    )
    try:
        return (grant is not None and local_policy(grant) is True and clock() < grant.expires
                and use_once_with_audit(grant) is True)
    except Exception:
        return False
