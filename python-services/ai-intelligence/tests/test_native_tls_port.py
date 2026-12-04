"""Listener configuration tests; no sockets, credentials or external calls."""
import unittest
from unittest.mock import AsyncMock, patch

from ai_intelligence.native_tls import NativeTlsConnector


class NativeTlsPortTest(unittest.IsolatedAsyncioTestCase):
    async def test_default_ephemeral_and_explicit_loopback(self):
        for kwargs, expected in (({}, 0), ({"port": 8201}, 8201), ({"port": 65535}, 65535)):
            with self.subTest(port=expected):
                connector = NativeTlsConnector(ca_file="ca.pem", certificate="cert.pem",
                                               private_key="key.pem", **kwargs)
                with patch("ai_intelligence.native_tls.serve", new_callable=AsyncMock) as serve:
                    async def stop():
                        pass
                    async def app(scope, receive, send):
                        pass
                    await connector.run(app, stop=stop, task_status=None)
                    serve.assert_awaited_once()
                    config = serve.await_args.args[1]
                    self.assertEqual(config.bind, [f"127.0.0.1:{expected}"])
                    self.assertEqual(config.insecure_bind, [])
                    self.assertEqual(config.quic_bind, [])
                    self.assertEqual((config.ca_certs, config.certfile, config.keyfile),
                                     ("ca.pem", "cert.pem", "key.pem"))
                    self.assertIs(serve.await_args.kwargs["shutdown_trigger"], stop)
                    self.assertEqual(serve.await_args.kwargs["mode"], "asgi")

    def test_invalid_port_rejected(self):
        for port in (-1, 65536, True, False, "8201", 8201.0, None):
            with self.subTest(port=port):
                with self.assertRaisesRegex(ValueError, "Invalid loopback TLS port"):
                    NativeTlsConnector(ca_file="ca.pem", certificate="cert.pem",
                                       private_key="key.pem", port=port)

    def test_tls_files_still_required(self):
        with self.assertRaisesRegex(ValueError, "Private TLS configuration is required"):
            NativeTlsConnector(ca_file="", certificate="cert.pem", private_key="key.pem", port=8201)
