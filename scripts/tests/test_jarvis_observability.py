import json
from pathlib import Path
import sys
import unittest
import uuid
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import jarvis_observability as obs


class ObservabilityTests(unittest.TestCase):
    def test_health_classification(self):
        self.assertEqual(obs.classify('/health/live', 200, 'application/json', b'{"status":"UP"}'), 'UP')
        self.assertEqual(obs.classify('/health/ready', 503, 'application/json', b'{"status":"NOT_READY"}'), 'NOT_READY')
        self.assertEqual(obs.classify('/health/ready', 200, 'application/json; charset=utf-8', b'{"status":"READY"}'), 'READY')
        self.assertEqual(obs.classify('/health/ready', 403, '', b''), 'ACCESS_DENIED')

    def test_malformed_and_oversized_responses(self):
        for body in (b'[]', b'{', b'\xff', b'{"status":"UP","status":"UP"}', b'x' * 1025, b'{"status":"UP","other":NaN}'):
            with self.subTest(body=body[:20]):
                self.assertEqual(obs.classify('/health/live', 200, 'application/json', body), 'UNEXPECTED_RESPONSE')
        self.assertEqual(obs.classify('/health/live', 200, 'text/html', b'{"status":"UP"}'), 'UNEXPECTED_RESPONSE')
        self.assertEqual(obs.classify('/health/live', 302, 'application/json', b'{"status":"UP"}'), 'UNEXPECTED_RESPONSE')

    def test_bounded_targets_and_no_credentials(self):
        with patch.object(obs.http.client, 'HTTPConnection') as connection:
            for port, path in ((5432, '/health/live'), (9092, '/health/live'), (8101, '/private')):
                with self.assertRaises(ValueError):
                    obs.request(port, path)
            connection.assert_not_called()

    def test_report_correlation_and_metrics(self):
        calls = []
        def transport(port, path):
            calls.append((port, path))
            return (200, 'application/json', b'{"status":"UP","secret":"PRIVATE_MARKER"}') if path.endswith('live') else (503, 'application/json', b'{"status":"NOT_READY"}')
        report = obs.collect(transport, lambda: 1.0)
        self.assertEqual(calls, [(p, route) for _, p in obs.HTTP_SERVICES for route in obs.HEALTH_PATHS])
        self.assertEqual(report['counts'], {'UP': 5, 'NOT_READY': 5})
        self.assertNotIn('PRIVATE_MARKER', json.dumps(report))
        self.assertEqual(len({r['snapshotId'] for r in report['probes']}), 1)
        self.assertEqual(len({r['probeId'] for r in report['probes']}), 10)
        for row in report['probes']:
            self.assertEqual(uuid.UUID(row['probeId']).version, 4)
            self.assertGreaterEqual(row['durationMs'], 0)

    def test_transport_failure_is_sanitized(self):
        def fail(*args):
            raise OSError('SECRET_DSN')
        report = obs.collect(fail)
        self.assertEqual(report['counts'], {'UNREACHABLE_OR_PROTOCOL_ERROR': 10})
        self.assertNotIn('SECRET_DSN', json.dumps(report))
        self.assertEqual(report['desktop'], 'NO_HTTP_LISTENER_BY_DESIGN')

    def test_request_closes_and_bounds_read(self):
        with patch.object(obs.http.client, 'HTTPConnection') as factory:
            connection = factory.return_value
            response = connection.getresponse.return_value.__enter__.return_value
            response.status = 200
            response.getheader.return_value = 'application/json'
            response.read.return_value = b'{"status":"UP"}'
            self.assertEqual(obs.request(8101, '/health/live')[0], 200)
            factory.assert_called_once_with('127.0.0.1', 8101, timeout=0.5)
            response.read.assert_called_once_with(obs.MAX_BODY + 1)
            connection.close.assert_called_once()


if __name__ == '__main__':
    unittest.main()
