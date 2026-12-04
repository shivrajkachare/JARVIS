"""Offline connection factory contract; no real database or credentials."""
import asyncio
from dataclasses import replace
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest

from ai_intelligence.runtime_database import DATABASE, ROLE, DatabaseSettings, create_connection_factory


@pytest.fixture
def settings(tmp_path):
    ca = tmp_path / "fixture-ca.pem"
    ca.write_text("synthetic CA placeholder", encoding="ascii")
    return DatabaseSettings(15432, ca, "synthetic-password")


class Connection:
    def __init__(self, database=DATABASE, user=ROLE):
        self.info = SimpleNamespace(dbname=database, user=user)
        self.exits = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, typ, value, traceback):
        self.exits.append(typ)


def test_lazy_verified_connection_and_cleanup(settings):
    async def run():
        connection = Connection()
        with patch("ai_intelligence.runtime_database._open", new=AsyncMock(return_value=connection)) as opened:
            factory = create_connection_factory(settings)
            opened.assert_not_called()
            async with factory() as actual:
                assert actual is connection
            opened.assert_awaited_once()
            args = opened.await_args.kwargs
            assert args["host"] == args["hostaddr"] == "127.0.0.1"
            assert args["port"] == 15432
            assert (args["dbname"], args["user"]) == (DATABASE, ROLE)
            assert args["sslmode"] == "verify-full"
            assert args["sslrootcert"] == str(settings.ca_file)
            assert args["require_auth"] == "scram-sha-256"
            assert args["channel_binding"] == "require"
            assert args["gssencmode"] == args["sslcertmode"] == "disable"
            assert args["connect_timeout"] == 3
            assert "statement_timeout=2000" in args["options"]
            assert "lock_timeout=1000" in args["options"]
            assert connection.exits == [None]
            assert settings.password not in repr(settings)
    asyncio.run(run())


@pytest.mark.parametrize("changes", [
    {"port": 0}, {"port": 65536}, {"port": True}, {"port": "5432"},
    {"host": "0.0.0.0"}, {"host": "127.0.0.1,evil"}, {"password": ""}, {"password": "a\x00b"},
])
def test_invalid_configuration(settings, changes):
    with pytest.raises(ValueError, match="Incomplete AI database configuration"):
        replace(settings, **changes)


def test_missing_ca(settings):
    with pytest.raises(ValueError):
        replace(settings, ca_file=settings.ca_file.with_name("missing.pem"))


@pytest.mark.parametrize("database,user", [("wrong", ROLE), (DATABASE, "postgres")])
def test_wrong_identity_closes_connection(settings, database, user):
    async def run():
        connection = Connection(database, user)
        with patch("ai_intelligence.runtime_database._open", new=AsyncMock(return_value=connection)):
            with pytest.raises(RuntimeError, match="Unexpected AI database identity"):
                async with create_connection_factory(settings)():
                    pytest.fail("Wrong database identity accepted")
            assert connection.exits == [RuntimeError]
    asyncio.run(run())


def test_connect_failure_redacted(settings):
    async def run():
        with patch("ai_intelligence.runtime_database._open", new=AsyncMock(side_effect=OSError("private diagnostic"))):
            with pytest.raises(RuntimeError, match="^AI database connection unavailable$") as failure:
                async with create_connection_factory(settings)():
                    pytest.fail("Failed connection accepted")
            assert failure.value.__suppress_context__
    asyncio.run(run())


def test_transaction_failure_leaves_context(settings):
    async def run():
        connection = Connection()
        with patch("ai_intelligence.runtime_database._open", new=AsyncMock(return_value=connection)):
            with pytest.raises(ValueError, match="synthetic transaction error"):
                async with create_connection_factory(settings)():
                    raise ValueError("synthetic transaction error")
            assert connection.exits == [ValueError]
    asyncio.run(run())
