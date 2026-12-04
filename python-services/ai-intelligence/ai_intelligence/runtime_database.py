"""Explicit AI-owned PostgreSQL connection factory; no implicit startup or migrations."""
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path


DATABASE = "jarvis_ai_intelligence"
ROLE = "jarvis_ai_intelligence_app"


@dataclass(frozen=True)
class DatabaseSettings:
    port: int
    ca_file: Path
    password: str = field(repr=False)
    host: str = "127.0.0.1"

    def __post_init__(self):
        if (type(self.port) is not int or not 1 <= self.port <= 65535
                or self.host not in ("127.0.0.1", "localhost")
                or not isinstance(self.ca_file, Path) or not self.ca_file.is_absolute()
                or not self.ca_file.is_file() or not isinstance(self.password, str)
                or not self.password or "\x00" in self.password):
            raise ValueError("Incomplete AI database configuration")


async def _open(**kwargs):
    from psycopg import AsyncConnection
    return await AsyncConnection.connect(**kwargs)


def create_connection_factory(settings: DatabaseSettings):
    """Return the async context factory expected by PostgresJournal.

    Call only with owner-provisioned private credentials and CA. A dedicated
    runtime role is mandatory. No connection is opened until a caller uses it.
    The caller must separately accept grants, migrations, and server ownership.
    """
    if not isinstance(settings, DatabaseSettings):
        raise ValueError("Incomplete AI database configuration")

    @asynccontextmanager
    async def connect():
        try:
            connection = await _open(
                host=settings.host, hostaddr="127.0.0.1", port=settings.port,
                dbname=DATABASE, user=ROLE, password=settings.password,
                sslmode="verify-full", sslrootcert=str(settings.ca_file),
                sslcertmode="disable", gssencmode="disable",
                require_auth="scram-sha-256", channel_binding="require",
                connect_timeout=3, application_name="jarvis-ai-intelligence",
                options="-c search_path=pg_catalog -c statement_timeout=2000 "
                        "-c lock_timeout=1000 -c idle_in_transaction_session_timeout=3000",
            )
        except Exception:
            raise RuntimeError("AI database connection unavailable") from None
        async with connection:
            if connection.info.dbname != DATABASE or connection.info.user != ROLE:
                raise RuntimeError("Unexpected AI database identity")
            yield connection

    return connect
