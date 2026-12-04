import asyncio
import json
import unittest
from time import monotonic_ns
from uuid import UUID

from voice_processing.app import create_app
from voice_processing.http_observations import HttpObservations, ingress_ids


async def request(app, path, supplied=b"untrusted-secret"):
    messages = []
    received = False
    async def receive():
        nonlocal received
        if not received:
            received = True
            return {"type": "http.request", "body": b"", "more_body": False}
        await asyncio.Event().wait()
    async def send(message):
        messages.append(message)
    scope = {"type": "http", "asgi": {"version": "3.0", "spec_version": "2.4"},
             "http_version": "1.1", "method": "GET", "scheme": "http", "path": path,
             "raw_path": path.encode(), "query_string": b"secret=hidden", "root_path": "",
             "headers": [(b"x-request-id", supplied), (b"x-correlation-id", supplied)],
             "client": ("127.0.0.1", 1), "server": ("127.0.0.1", 80)}
    await asyncio.wait_for(app(scope, receive, send), 3)
    start = next(m for m in messages if m["type"] == "http.response.start")
    body = b"".join(m.get("body", b"") for m in messages if m["type"] == "http.response.body")
    return start["status"], dict(start["headers"]), body


class HttpObservationsTests(unittest.IsolatedAsyncioTestCase):
    async def test_health_contract_and_untrusted_ids(self):
        app = create_app()
        status, headers, body = await request(app, "/health/live")
        self.assertEqual((status, json.loads(body)), (200, {"status": "UP"}))
        self.assertEqual(headers[b"cache-control"], b"no-store")
        req, corr = (headers[k].decode() for k in (b"x-request-id", b"x-correlation-id"))
        self.assertEqual(UUID(req).version, 4)
        self.assertEqual(UUID(corr).version, 4)
        self.assertNotEqual(req, corr)
        self.assertNotIn(b"untrusted-secret", headers.values())
        status, _, body = await request(app, "/health/ready")
        self.assertEqual((status, json.loads(body)), (503, {"status": "NOT_READY"}))
        metrics = app.state.http_observations.snapshot()["health"]
        self.assertEqual((metrics["requests"], metrics["serverErrors"]), (2, 1))

    async def test_concurrent_requests_and_unknown_paths(self):
        app = create_app()
        responses = await asyncio.gather(*(request(app, "/private-secret-" + str(i)) for i in range(8)))
        ids = set()
        for status, headers, body in responses:
            self.assertEqual(status, 404)
            self.assertEqual(json.loads(body)["requestId"], headers[b"x-request-id"].decode())
            ids.update((headers[b"x-request-id"], headers[b"x-correlation-id"]))
        self.assertEqual(len(ids), 16)
        snapshot = app.state.http_observations.snapshot()
        self.assertEqual(set(snapshot), {"health", "other"})
        self.assertEqual(snapshot["other"]["clientErrors"], 8)
        snapshot["other"]["requests"] = 999
        self.assertEqual(app.state.http_observations.snapshot()["other"]["requests"], 8)

    async def test_safe_debug_payload(self):
        obs = HttpObservations("synthetic", "test")
        req, corr = ingress_ids()
        with self.assertLogs("voice_processing.http_observations.completion", "DEBUG") as captured:
            obs.complete("/secret-path", 400, monotonic_ns(), req, corr)
        record = json.loads(captured.records[0].getMessage())
        self.assertNotIn("secret-path", captured.records[0].getMessage())
        self.assertEqual(record["correlationId"], corr)
        self.assertEqual(record["outcome"], "rejected")
        self.assertGreaterEqual(record["durationMs"], 0)
