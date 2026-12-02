import asyncio
import json
import os
import socket
import subprocess
import sys
from unittest.mock import patch
from uuid import UUID

import httpx

import pytest

from ai_intelligence.app import create_app
from ai_intelligence.settings import SERVICE, load_settings


@pytest.fixture(autouse=True)
def isolated_environment(monkeypatch):
    for name in list(os.environ):
        if name.upper().startswith("JARVIS_"):
            monkeypatch.delenv(name)


def run_module():
    return subprocess.run(
        [sys.executable, "-m", "ai_intelligence"],
        capture_output=True, text=True, timeout=10, check=False,
    )


def test_default_settings_and_identity():
    settings = load_settings()
    assert SERVICE == "ai-intelligence"
    assert settings.environment == "local-foundation"
    assert settings.bind_address == "127.0.0.1"
    assert settings.port == 8201


def test_configurable_port(monkeypatch):
    monkeypatch.setenv("JARVIS_PORT", "9311")
    assert load_settings().port == 9311


@pytest.mark.parametrize(("name", "value"), [
    ("JARVIS_ENVIRONMENT", ""),
    ("JARVIS_ENVIRONMENT", "local-authenticated"),
    ("JARVIS_PORT", "65536"),
    ("JARVIS_PORT", "-1"),
    ("JARVIS_BIND_ADDRESS", "0.0.0.0"),
    ("JARVIS_BIND_ADDRESS", "::"),
    ("JARVIS_FEATURE_CLOUD_AI", "true"),
])
def test_unsafe_settings_fail_closed(monkeypatch, name, value):
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError):
        load_settings()


def test_cli_configuration_errors_do_not_disclose_values(monkeypatch):
    monkeypatch.setenv("JARVIS_PORT", "synthetic-private-marker")
    result = run_module()
    assert result.returncode == 2
    assert not result.stdout
    assert "synthetic-private-marker" not in result.stderr
    record = json.loads(result.stderr)
    assert record["eventName"] == "configuration.rejected"
    assert record["service"] == SERVICE


def test_kafka_client_imports_without_creating_a_client():
    from confluent_kafka import version

    assert version() == "2.16.2"

def request(app, method, path, **kwargs):
    async def send():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://test"
        ) as client:
            return await client.request(method, path, **kwargs)

    return asyncio.run(send())


def test_health_and_lifespan_without_infrastructure(caplog):
    async def exercise():
        app = create_app()
        with patch.object(socket.socket, "connect", side_effect=AssertionError("Outbound connection")):
            async with app.router.lifespan_context(app), httpx.AsyncClient(
                transport=httpx.ASGITransport(app=app), base_url="http://test"
            ) as client:
                for path in ("/health/live", "/api/v1/health"):
                    response = await client.get(path)
                    assert response.status_code == 200
                    assert response.json() == {"status": "UP"}
                    assert response.headers["Cache-Control"] == "no-store"
                    UUID(response.headers["X-Request-Id"])
                ready = await client.get("/health/ready")
                assert ready.status_code == 503
                assert ready.json() == {"status": "NOT_READY"}
    with caplog.at_level("INFO"):
        asyncio.run(exercise())
    assert '"eventName":"service.started"' in caplog.text
    assert '"eventName":"service.stopped"' in caplog.text


@pytest.mark.parametrize(("method", "path", "status"), [
    ("GET", "/api/v1/private", 404),
    ("GET", "/docs", 404),
    ("GET", "/openapi.json", 404),
    ("POST", "/health/live", 405),
])
def test_unimplemented_operations_are_denied(method, path, status):
    response = request(create_app(), method, path, headers={"X-Request-Id": "synthetic-private-marker"})
    assert response.status_code == status
    assert response.headers["Content-Type"] == "application/problem+json"
    assert response.json()["status"] == status
    assert response.json()["requestId"] == response.headers["X-Request-Id"]
    assert "synthetic-private-marker" not in response.text
    if status == 405:
        assert "GET" in response.headers["Allow"]


def test_unexpected_errors_do_not_disclose_values(caplog):
    app = create_app()

    @app.get("/test-error")
    async def error():
        raise RuntimeError("synthetic-private-marker")

    response = request(app, "GET", "/test-error")
    assert response.status_code == 500
    assert response.json()["code"] == "INTERNAL_ERROR"
    assert "synthetic-private-marker" not in response.text + caplog.text


def test_occupied_port_fails_without_starting_a_server(monkeypatch):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen()
        monkeypatch.setenv("JARVIS_PORT", str(listener.getsockname()[1]))
        result = run_module()
    assert result.returncode == 1
    assert json.loads(result.stderr)["eventName"] == "listener.rejected"
