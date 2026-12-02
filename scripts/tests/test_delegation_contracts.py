import base64
import hashlib
from pathlib import Path
import ssl
import sys
import unittest
from unittest.mock import Mock, patch
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "python-services"))
from security_contracts.delegation import authorize, tls_context


class DelegationContractTests(unittest.TestCase):
    def setUp(self):
        self.socket = Mock(spec=ssl.SSLSocket, server_side=True)
        self.socket.context = Mock(verify_mode=ssl.CERT_REQUIRED)
        self.socket.version.return_value = "TLSv1.3"
        self.certificate = {
            "notBefore": "Jan  1 00:00:00 2026 GMT",
            "notAfter": "Jan  1 00:00:00 2027 GMT",
            "subjectAltName": (("URI", "urn:jarvis:service:assistant-conversation"),),
        }
        der = b"synthetic certificate bytes from transport double"
        self.socket.getpeercert.side_effect = lambda binary_form=False: der if binary_form else self.certificate
        self.now = int(ssl.cert_time_to_seconds("Jun  1 00:00:00 2026 GMT"))
        thumbprint = base64.urlsafe_b64encode(hashlib.sha256(der).digest()).rstrip(b"=").decode("ascii")
        self.header = {"alg": "RS256", "typ": "jarvis-delegation+jwt", "kid": "local-a"}
        self.claims = {
            "iss": "https://identity.example.invalid", "aud": ["ai-intelligence"],
            "act": {"sub": "assistant-conversation"}, "cnf": {"x5t#S256": thumbprint},
            "jti": str(uuid4()), "sub": str(uuid4()), "sid": str(uuid4()),
            "resource": str(uuid4()), "scope": "generate", "client_id": "next-bff",
            "iat": self.now, "nbf": self.now, "exp": self.now + 60,
        }
        self.used = set()

    def check(self, **overrides):
        def consume(grant):
            if grant.token_id in self.used:
                return False
            self.used.add(grant.token_id)
            return True

        options = {
            "issuer": "https://identity.example.invalid", "trust_expires": self.now + 120,
            "keys": frozenset({"local-a"}), "audience": "ai-intelligence", "operation": "generate",
            "allowed_operations": {"generate": frozenset({"next-bff"})}, "resource": self.claims["resource"],
            "verify_rs256": lambda token: (self.header, self.claims),
            "local_policy": lambda grant: True, "use_once_with_audit": consume, "clock": lambda: self.now,
        }
        compact = overrides.pop("compact", "abc.def.ghi")
        return authorize(self.socket, compact, **(options | overrides))

    def test_valid_bound_grant_is_consumed_once(self):
        self.assertTrue(self.check())
        self.assertFalse(self.check())
        self.assertEqual(self.used, {self.claims["jti"]})

    def test_rejects_identity_audience_scope_time_and_trust_mismatches(self):
        for name, invalid in {
            "act": {"sub": "task-automation"}, "cnf": {"x5t#S256": "other"},
            "aud": ["ai-intelligence", "voice-processing"], "scope": "synthesize",
            "sub": "invalid", "sid": "invalid", "client_id": "other-bff",
            "nbf": self.now + 1, "exp": self.now + 61,
        }.items():
            previous = self.claims[name]
            with self.subTest(claim=name):
                self.claims[name] = invalid
                self.assertFalse(self.check())
            self.claims[name] = previous
        self.assertFalse(self.check(trust_expires=self.now))
        self.assertFalse(self.check(keys=frozenset({"unknown"})))
        self.assertFalse(self.check(clock=lambda: self.now + 60))
        self.assertFalse(self.check(resource=str(uuid4())))
        self.assertFalse(self.check(compact=""))
        self.assertFalse(self.used)

    def test_requires_tls_certificate_and_fails_closed_on_verifier_policy_or_audit_failure(self):
        self.socket.context.verify_mode = ssl.CERT_OPTIONAL
        self.assertFalse(self.check())
        self.socket.context.verify_mode = ssl.CERT_REQUIRED
        self.certificate["subjectAltName"] += (("URI", "urn:jarvis:service:task-automation"),)
        self.assertFalse(self.check())
        self.certificate["subjectAltName"] = self.certificate["subjectAltName"][:1]
        self.certificate["notAfter"] = "May 31 23:59:59 2026 GMT"
        self.assertFalse(self.check())
        self.certificate["notAfter"] = "Jan  1 00:00:00 2027 GMT"

        def unavailable(_):
            raise RuntimeError("synthetic sensitive detail")

        self.assertFalse(self.check(verify_rs256=unavailable))
        self.assertFalse(self.check(local_policy=lambda grant: False))
        self.assertFalse(self.check(use_once_with_audit=unavailable))
        self.assertFalse(self.used)

    def test_contexts_require_verified_tls_and_client_hostname_checks(self):
        with (patch.object(ssl.SSLContext, "load_verify_locations") as load_ca,
              patch.object(ssl.SSLContext, "load_cert_chain") as load_chain):
            for server in (False, True):
                settings = tls_context(server=server, ca_file="test-ca", certificate="test-leaf", private_key="test-key")
                self.assertEqual(settings.verify_mode, ssl.CERT_REQUIRED)
                self.assertEqual(settings.minimum_version, ssl.TLSVersion.TLSv1_2)
                self.assertEqual(settings.check_hostname, not server)
            load_ca.assert_called_with(cafile="test-ca")
            load_chain.assert_called_with("test-leaf", "test-key")


if __name__ == "__main__":
    unittest.main(verbosity=2)
