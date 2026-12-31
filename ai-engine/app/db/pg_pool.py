from contextlib import contextmanager
from typing import Iterator

import psycopg
from pgvector.psycopg import register_vector
from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool

from app.config import get_settings


class PgDatabase:
    def __init__(self, dsn: str | None = None) -> None:
        self._dsn = dsn or get_settings().postgres_dsn
        self._pool: ConnectionPool | None = None

    def open(self) -> None:
        if self._pool is not None:
            return

        def _configure(conn: psycopg.Connection) -> None:
            register_vector(conn)

        self._pool = ConnectionPool(
            conninfo=self._dsn,
            min_size=2,
            max_size=12,
            open=True,
            configure=_configure,
            kwargs={"row_factory": dict_row},
        )

    def close(self) -> None:
        if self._pool is not None:
            self._pool.close()
            self._pool = None

    @contextmanager
    def connection(self) -> Iterator[psycopg.Connection]:
        if self._pool is None:
            self.open()
        assert self._pool is not None
        with self._pool.connection() as conn:
            yield conn


db = PgDatabase()
