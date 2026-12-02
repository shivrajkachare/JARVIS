import json
import os
import socket
import subprocess
import sys

import pytest

from desktop_automation.settings import SERVICE, load_settings


@pytest.fixture(autouse=True)
def isolated_environment(monkeypatch):
    for name in list(os.environ):
        if name.upper().startswith("JARVIS_"):
            monkeypatch.delenv(name)


def run_module():
    return subprocess.run(
        [sys.executable, "-m", "desktop_automation"],
        capture_output=True, text=True, timeout=10, check=False,
    )


def test_default_settings_and_identity():
    settings = load_settings()
    assert SERVICE == "desktop-automation"
    assert settings.environment == "local-foundation"
    assert settings.bind_address == "127.0.0.1"
    assert settings.port == 8203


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
    ("JARVIS_FEATURE_DESKTOP_EXECUTION", "true"),
    ("JARVIS_FEATURE_DESKTOP_DIAGNOSTICS", "true"),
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


def test_worker_self_check_exits_and_does_not_use_the_network(monkeypatch, caplog):
    from desktop_automation.__main__ import main

    def deny_network(*args, **kwargs):
        pytest.fail("Desktop self-check attempted a socket operation")

    monkeypatch.setattr(socket, "socket", deny_network)
    monkeypatch.setitem(sys.modules, "confluent_kafka", None)
    with caplog.at_level("INFO"):
        assert main() == 0
    records = [json.loads(record.message) for record in caplog.records]
    assert [record["eventName"] for record in records] == ["worker.self_check", "worker.stopped"]


def test_worker_run_exits_cleanly():
    result = run_module()
    assert result.returncode == 0
    assert not result.stdout
    assert [json.loads(line)["eventName"] for line in result.stderr.splitlines()] == [
        "worker.self_check", "worker.stopped"
    ]
