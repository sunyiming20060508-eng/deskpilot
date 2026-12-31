from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool
from langgraph.checkpoint.postgres import PostgresSaver

from app.config import get_settings


class CheckpointManager:
    """
    管理 LangGraph PostgresSaver 及其独立的 autocommit psycopg 连接池。
    在 FastAPI lifespan 启动时自动执行 setup() 初始化 checkpoints 系列表。
    """

    def __init__(self, dsn: str | None = None) -> None:
        self._dsn = dsn
        self._pool: ConnectionPool | None = None
        self._saver: PostgresSaver | None = None

    def open(self, dsn: str | None = None) -> PostgresSaver:
        if self._saver is not None and self._pool is not None:
            return self._saver

        conninfo = dsn or self._dsn or get_settings().postgres_dsn
        self._pool = ConnectionPool(
            conninfo=conninfo,
            min_size=1,
            max_size=8,
            open=True,
            kwargs={
                "autocommit": True,
                "prepare_threshold": 0,
                "row_factory": dict_row,
            },
        )
        self._saver = PostgresSaver(self._pool)
        self._saver.setup()
        return self._saver

    def get_saver(self) -> PostgresSaver:
        if self._saver is None or self._pool is None:
            return self.open()
        return self._saver

    def close(self) -> None:
        if self._pool is not None:
            self._pool.close()
        self._pool = None
        self._saver = None


checkpointer_manager = CheckpointManager()
