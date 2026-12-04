"""Offline source and documentation checks. Starts no services and uses no sockets."""

import json
import re
import unittest
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
JAVA = {
    "identity-security": ("identity", 8101),
    "assistant-conversation": ("conversation", 8102),
    "task-automation": ("automation", 8103),
}
PYTHON = {"ai-intelligence": 8201, "voice-processing": 8202, "desktop-automation": 8203}
ROUTES = ("/health/live", "/api/v1/health", "/health/ready")
EVENTS = {
    "conversation.memory-source-updated": ("conversation.changes", "assistant-conversation"),
    "conversation.memory-source-invalidated": ("conversation.changes", "assistant-conversation"),
    "desktop.execution-requested": ("desktop.execution-requests", "task-automation"),
    "desktop.execution-reported": ("desktop.execution-results", "desktop-automation"),
}


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def java_source(service, file):
    package, _ = JAVA[service]
    return read(f"backend/{service}/src/main/java/com/jarvis/{package}/{file}.java")


def python_source(service, file):
    return read(f"python-services/{service}/{service.replace('-', '_')}/{file}.py")


class FoundationContracts(unittest.TestCase):
    def test_maven_properties_reserve_flyway_namespace(self):
        poms = [ROOT / "infrastructure/kafka-poc/java-client/pom.xml"]
        poms.extend(path for path in (ROOT / "backend").rglob("pom.xml")
                    if "target" not in path.relative_to(ROOT).parts)
        for path in poms:
            with self.subTest(pom=path.relative_to(ROOT)):
                pom = ET.parse(path).getroot()
                for scope in [pom, *pom.findall("{*}profiles/{*}profile")]:
                    properties = scope.findall("{*}properties/*")
                    self.assertFalse(
                        [prop.tag.split("}")[-1] for prop in properties
                         if prop.tag.split("}")[-1].startswith("flyway.")],
                        "Use plugin configuration for Flyway and a jarvis.* name for project properties.",
                    )

    def test_identities_and_ports(self):
        ports = read("docs/service-ports.md")
        for name, (_, port) in JAVA.items():
            with self.subTest(service=name):
                config = read(f"backend/{name}/src/main/resources/application.properties").splitlines()
                self.assertIn(f"spring.application.name={name}", config)
                self.assertIn(f"server.port={port}", config)
                self.assertIn("server.address=127.0.0.1", config)
                pom = ET.fromstring(read(f"backend/{name}/pom.xml"))
                self.assertEqual(pom.findtext("{*}artifactId"), name)
                self.assertRegex(ports, rf"`{name}`[^\n]*\b{port}\b")
        for name, port in PYTHON.items():
            with self.subTest(service=name):
                settings = python_source(name, "settings")
                self.assertIn(f'SERVICE = "{name}"', settings)
                self.assertIn(f"Field(default={port},", settings)
                self.assertIn('Literal["127.0.0.1"]', settings)
                self.assertIn('env_prefix="JARVIS_"', settings)
                self.assertRegex(ports, rf"`{name}`[^\n]*\b{port}\b")

    def test_health_source_contract(self):
        for name in JAVA:
            with self.subTest(service=name):
                source = java_source(name, "HealthController")
                for route in ROUTES:
                    self.assertIn(f'"{route}"', source)
                self.assertIn('health(HttpStatus.OK, "UP", HealthObservations.Check.LIVE)', source)
                self.assertIn('health(HttpStatus.SERVICE_UNAVAILABLE, "NOT_READY", HealthObservations.Check.READY)', source)
                self.assertIn('ResponseEntity.status(status)', source)
                self.assertIn('Map.of("status", state)', source)
        for name in ("ai-intelligence", "voice-processing"):
            with self.subTest(service=name):
                source = python_source(name, "app")
                for route in ROUTES:
                    self.assertIn(f'@app.get("{route}"', source)
                self.assertIn('return {"status": "UP"}', source)
                self.assertIn('return {"status": "NOT_READY"}', source)
                self.assertIn('"/health/ready", status_code=503', source)

    def test_denial_settings_and_request_id_markers(self):
        for name in JAVA:
            with self.subTest(service=name):
                source = java_source(name, "FoundationConfiguration")
                settings = source
                if name == "identity-security":
                    self.assertIn("IdentityRuntimeSettings.from(", source)
                    self.assertIn("factory.setAddress(settings.address())", source)
                    settings = java_source(name, "IdentityRuntimeSettings")
                self.assertIn('"local-foundation"', settings)
                self.assertIn('"127.0.0.1"', settings)
                for marker in (
                    ".anyRequest().denyAll()",
                    "application/problem+json", "StandardCharsets.UTF_8",
                    "UUID.randomUUID()", "X-Request-Id", '"requestId"',
                ):
                    self.assertIn(marker, source)
        for name in ("ai-intelligence", "voice-processing"):
            with self.subTest(service=name):
                source = python_source(name, "app")
                for marker in (
                    "openapi_url=None", "docs_url=None", "application/problem+json",
                    "request.state.request_id, request.state.correlation_id = ingress_ids()",
                    'response.headers["X-Request-Id"] = request.state.request_id',
                    '"requestId": request.state.request_id', '"status": status',
                ):
                    self.assertIn(marker, source)
                ids = python_source(name, "http_observations")
                self.assertIn("return str(uuid4()), str(uuid4())", ids)
                settings = python_source(name, "settings")
                self.assertIn('Literal["local-foundation"]', settings)
                entry = python_source(name, "__main__")
                self.assertIn("listener.bind((settings.bind_address, settings.port))", entry)
                self.assertIn("proxy_headers=False", entry)

    def test_desktop_worker_stays_diagnostic_only(self):
        entry = python_source("desktop-automation", "__main__")
        settings = python_source("desktop-automation", "settings")
        self.assertIn("worker.self_check", entry)
        self.assertIn("worker.stopped", entry)
        self.assertIn("feature_desktop_execution: bool = False", settings)
        self.assertIn("feature_desktop_diagnostics: bool = False", settings)
        self.assertIn("if settings.feature_desktop_execution or settings.feature_desktop_diagnostics:", settings)
        self.assertNotRegex(entry, r"\b(socket|uvicorn|FastAPI|Consumer|Producer)\b")

    def test_topic_catalog_and_acl_documentation_agree(self):
        catalog = read("docs/kafka-event-contracts.md")
        security = read("docs/security-and-configuration.md")
        expected = {
            "conversation.changes": "jarvis.ai-intelligence.memory-projection.v1",
            "desktop.execution-requests": "jarvis.desktop-automation.execution.v1",
            "desktop.execution-results": "jarvis.task-automation.desktop-results.v1",
        }
        for document in (catalog, security):
            rows = re.findall(
                r"^\| `(jarvis\.app\.[^ `]+)`[^\n]*?`(jarvis\.[^ `]+\.v1)`",
                document, re.MULTILINE,
            )
            self.assertCountEqual(rows, [(f"jarvis.app.{topic}.v1", group) for topic, group in expected.items()])
        for topic, writer in (
            ("conversation.changes", "Assistant and Conversation"),
            ("desktop.execution-requests", "Task and Automation"),
            ("desktop.execution-results", "Desktop Automation"),
        ):
            self.assertIn(f"| `jarvis.app.{topic}.v1` | {writer} |", security)

    def test_documented_event_examples(self):
        catalog = read("docs/kafka-event-contracts.md")
        pairs = re.findall(r"^Key `([^`]+)`[^\n]*\n\n```json\n(.*?)\n```", catalog, re.M | re.S)
        self.assertEqual(len(pairs), len(EVENTS))
        event_ids = set()
        event_types = set()
        for key, raw in pairs:
            record = json.loads(raw)
            kind = record["eventType"]
            with self.subTest(event=kind):
                topic, writer = EVENTS[kind]
                row = next(line for line in catalog.splitlines() if line.startswith(f"| `jarvis.app.{topic}.v1`"))
                self.assertIn(f"`{kind}`", row)
                self.assertEqual(set(record), {
                    "eventId", "eventType", "schemaVersion", "occurredAt", "producer",
                    "correlationId", "causationId", "aggregateId", "payload",
                })
                self.assertEqual(record["aggregateId"], key)
                self.assertEqual(record["producer"], writer)
                for field in ("eventId", "correlationId", "aggregateId"):
                    self.assertIsInstance(record[field], str)
                    self.assertTrue(record[field].strip(), field)
                self.assertIs(type(record["schemaVersion"]), int)
                self.assertEqual(record["schemaVersion"], 1)
                self.assertTrue(record["occurredAt"].endswith("Z"))
                datetime.fromisoformat(record["occurredAt"])
                self.assertLessEqual(len(raw.encode("utf-8")), 16 * 1024)
                self.assertIsInstance(record["payload"], dict)
                self.assertNotIn(record["eventId"], event_ids)
                event_ids.add(record["eventId"])
                event_types.add(kind)
        self.assertEqual(event_types, set(EVENTS))


if __name__ == "__main__":
    unittest.main(verbosity=2)
