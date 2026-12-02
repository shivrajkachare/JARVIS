"""Real TLS and signed delegation with BIOs and an in-process ASGI fixture."""

import asyncio
import base64
import hashlib
import ssl
import time
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import jwt
import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID
from fastapi import FastAPI, Request, Response

from ai_intelligence.generation_security import GenerationSecurity
from security_contracts.delegation import tls_context
from tls_test_workspace import private_root

PEM = serialization.Encoding.PEM


def issue(common_name, *, issuer=None, san=None, usage=None, expired=False):
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])
    now = datetime.now(UTC)
    builder = (x509.CertificateBuilder().subject_name(name).issuer_name(issuer[0].subject if issuer else name)
               .public_key(key.public_key()).serial_number(x509.random_serial_number())
               .not_valid_before(now - timedelta(days=2))
               .not_valid_after(now + timedelta(days=-1 if expired else 1))
               .add_extension(x509.BasicConstraints(ca=issuer is None, path_length=None), critical=True)
               .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
               .add_extension(x509.KeyUsage(digital_signature=True, content_commitment=False, key_encipherment=False,
                                            data_encipherment=False, key_agreement=False, key_cert_sign=issuer is None,
                                            crl_sign=issuer is None, encipher_only=False, decipher_only=False),
                              critical=True))
    if issuer:
        builder = (builder.add_extension(x509.SubjectAlternativeName([san]), critical=False)
                   .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(issuer[1].public_key()),
                                  critical=False)
                   .add_extension(x509.ExtendedKeyUsage([usage]), critical=False))
    return builder.sign(issuer[1] if issuer else key, hashes.SHA256()), key


def write_identity(directory, label, identity):
    cert, key = identity
    certificate, private = directory / f"{label}.crt", directory / f"{label}.key"
    certificate.write_bytes(cert.public_bytes(PEM))
    private.write_bytes(key.private_bytes(PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption()))
    return str(certificate), str(private)


@pytest.fixture(scope="module")
def trust():
    ca, wrong_ca = issue("fixture CA"), issue("other CA")
    server = issue("localhost", issuer=ca, san=x509.DNSName("localhost"), usage=ExtendedKeyUsageOID.SERVER_AUTH)
    clients = {}
    for label, authority, identity in (("valid", ca, "assistant-conversation"),
                                       ("wrong-ca", wrong_ca, "assistant-conversation"),
                                       ("wrong-san", ca, "voice-processing"), ("expired", ca, "assistant-conversation")):
        clients[label] = issue(label, issuer=authority, san=x509.UniformResourceIdentifier(f"urn:jarvis:service:{identity}"),
                               usage=ExtendedKeyUsageOID.CLIENT_AUTH, expired=label == "expired")
    # CPython loads the certificate and key from paths. Remove test-only files before the handshakes.
    with private_root() as (directory, files):
        files.update({'ca.crt', 'server.crt', 'server.key'})
        authority = directory / "ca.crt"
        authority.write_bytes(ca[0].public_bytes(PEM))
        cert, key = write_identity(directory, "server", server)
        server_context = tls_context(server=True, ca_file=str(authority), certificate=cert, private_key=key)
        client_contexts = {"missing": ssl.create_default_context(cafile=str(authority))}
        for label, identity in clients.items():
            files.update({f'{label}.crt', f'{label}.key'})
            cert, key = write_identity(directory, label, identity)
            client_contexts[label] = tls_context(server=False, ca_file=str(authority), certificate=cert, private_key=key)
    return server_context, client_contexts, clients["valid"][0]


def handshake(server_context, client_context):
    server_in, server_out, client_in, client_out = (ssl.MemoryBIO() for _ in range(4))
    server = server_context.wrap_bio(server_in, server_out, server_side=True)
    client = client_context.wrap_bio(client_in, client_out, server_hostname="localhost")
    peers = [(client, client_out, server_in), (server, server_out, client_in)]
    completed = set()
    for _ in range(16):
        for peer, outgoing, incoming in peers:
            if peer not in completed:
                try:
                    peer.do_handshake()
                    completed.add(peer)
                except ssl.SSLWantReadError:
                    pass
            if outgoing.pending:
                incoming.write(outgoing.read())
        if len(completed) == 2:
            return server
    pytest.fail("Fixture TLS handshake did not complete")


@pytest.mark.parametrize("kind", ["missing", "wrong-ca", "expired"])
def test_tls_rejects_unverified_certificates(trust, kind):
    server, clients, _ = trust
    with pytest.raises(ssl.SSLError):
        handshake(server, clients[kind])


def test_actual_tls_peer_is_bound_to_rs256_grant_and_forged_headers_have_no_authority(trust):
    server, clients, certificate = trust
    valid = handshake(server, clients["valid"])
    wrong_san = handshake(server, clients["wrong-san"])
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    public = key.public_key().public_bytes(PEM, serialization.PublicFormat.SubjectPublicKeyInfo)
    resource = str(uuid4())
    now = int(time.time())
    fingerprint = base64.urlsafe_b64encode(certificate.fingerprint(hashes.SHA256())).decode().rstrip("=")

    def token(thumbprint):
        return jwt.encode({
            "iss": "fixture", "aud": "ai-intelligence", "act": {"sub": "assistant-conversation"},
            "sub": str(uuid4()), "sid": str(uuid4()), "client_id": "nextjs-bff", "jti": str(uuid4()),
            "scope": "generation.create", "resource": resource, "cnf": {"x5t#S256": thumbprint},
            "iat": now, "nbf": now, "exp": now + 40,
        }, key, algorithm="RS256", headers={"kid": "fixture", "typ": "jarvis-delegation+jwt"})

    security = GenerationSecurity(peer=lambda scope: scope.get("fixture_verified_peer"), issuer="fixture",
                                  trust_expires=now + 90, keys={"fixture": public},
                                  clients=frozenset({"nextjs-bff"}))
    app = FastAPI()

    @app.post("/fixture")
    async def protected(request: Request):
        compact = request.headers["Authorization"].removeprefix("Bearer ")
        grant = security.authenticate(request.scope, compact, resource)
        return Response(status_code=204 if grant else 401)

    async def status(peer, compact):
        async def connector(scope, receive, send):
            await app({**scope, "fixture_verified_peer": peer}, receive, send)
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=connector), base_url="https://localhost") as client:
            response = await client.post("/fixture", headers={
                "Authorization": f"Bearer {compact}", "X-Client-Cert": fingerprint,
                "X-Verified-Service": "assistant-conversation",
            })
            return response.status_code

    async def run():
        bound = token(fingerprint)
        assert await status(valid, bound) == 204
        assert await status(valid, token("wrong-thumbprint")) == 401
        wrong_san_fingerprint = base64.urlsafe_b64encode(
            hashlib.sha256(wrong_san.getpeercert(binary_form=True)).digest()).decode().rstrip("=")
        assert await status(wrong_san, token(wrong_san_fingerprint)) == 401
        assert await status(None, bound) == 401
        assert await status({"client_cert_chain": [certificate.public_bytes(PEM)]}, bound) == 401

    # Use the same selector-loop class required by Psycopg on Windows, without changing process policy.
    with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
        runner.run(run())
