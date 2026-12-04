"""Opt-in, loopback-only Anycorn transport for isolated acceptance."""

import base64
import ssl
from datetime import UTC, datetime

from anycorn import Config, serve
from cryptography import x509
from cryptography.hazmat.primitives import hashes
from cryptography.x509.oid import ExtendedKeyUsageOID

from security_contracts.delegation import VerifiedPeer, tls_context

_ASSISTANT = "assistant-conversation"


class _PrivateConfig(Config):
    def create_ssl_context(self):
        context = tls_context(server=True, ca_file=self.ca_certs, certificate=self.certfile, private_key=self.keyfile)
        context.set_alpn_protocols(["http/1.1"])
        return context


class NativeTlsConnector:
    def __init__(self, *, ca_file: str, certificate: str, private_key: str, port: int = 0):
        if not all((ca_file, certificate, private_key)):
            raise ValueError("Private TLS configuration is required")
        if type(port) is not int or not 0 <= port <= 65535:
            raise ValueError("Invalid loopback TLS port")
        self._port = port
        self._files = (ca_file, certificate, private_key)
        self._peer_key = object()

    def peer(self, scope: dict) -> VerifiedPeer | None:
        evidence = scope.get(self._peer_key)
        return evidence if isinstance(evidence, VerifiedPeer) else None

    @staticmethod
    def _extract(scope: dict) -> VerifiedPeer | None:
        if scope.get("scheme") != "https":
            return None
        tls = scope.get("extensions", {}).get("tls", {})
        if tls.get("tls_version") not in (ssl.TLSVersion.TLSv1_2, ssl.TLSVersion.TLSv1_3) or tls.get("client_cert_error"):
            return None
        chain = tls.get("client_cert_chain")
        if not isinstance(chain, (tuple, list)) or not chain or not isinstance(chain[0], str) or len(chain[0]) > 8192:
            return None
        try:
            leaf = x509.load_pem_x509_certificate(chain[0].encode("ascii"))
            names = leaf.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
            usage = leaf.extensions.get_extension_for_class(x509.ExtendedKeyUsage).value
            if (names.get_values_for_type(x509.UniformResourceIdentifier) != [f"urn:jarvis:service:{_ASSISTANT}"]
                    or ExtendedKeyUsageOID.CLIENT_AUTH not in usage
                    or not leaf.not_valid_before_utc <= datetime.now(UTC) < leaf.not_valid_after_utc):
                return None
            thumbprint = base64.urlsafe_b64encode(leaf.fingerprint(hashes.SHA256())).decode("ascii").rstrip("=")
            return VerifiedPeer(_ASSISTANT, thumbprint, leaf.not_valid_after_utc.timestamp())
        except (ValueError, x509.ExtensionNotFound):
            return None

    async def run(self, app, *, stop, task_status):
        # Only this owned TLS listener marks certificate metadata as connector evidence.
        async def owned_app(scope, receive, send):
            if scope["type"] == "http":
                scope = {**scope, self._peer_key: self._extract(scope)}
            await app(scope, receive, send)

        config = _PrivateConfig()
        config.ca_certs, config.certfile, config.keyfile = self._files
        config.bind = [f"127.0.0.1:{self._port}"]
        config.insecure_bind = []
        config.quic_bind = []
        config.ssl_handshake_timeout = 2
        config.read_timeout = 3
        config.keep_alive_timeout = 1
        config.graceful_timeout = 2
        config.startup_timeout = 3
        config.shutdown_timeout = 3
        config.backlog = 8
        config.errorlog = None
        await serve(owned_app, config, shutdown_trigger=stop, task_status=task_status, mode="asgi")
