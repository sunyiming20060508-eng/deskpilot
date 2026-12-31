import asyncio
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.api.routes import router
from app.clients.java_client import java_client
from app.config import get_settings
from app.db.checkpointer import checkpointer_manager
from app.db.pg_pool import db
from app.llm.provider import llm_provider
from app.rag.indexer import ensure_missing_kb_indexes
from app.worker.stream_consumer import TicketStreamConsumer


@asynccontextmanager
async def lifespan(app_instance: FastAPI):
    settings = get_settings()
    db.open()
    checkpointer_manager.open()
    app_instance.state.index_sync_status = {"status": "PENDING", "error": None}
    try:
        sync_res = await ensure_missing_kb_indexes()
        app_instance.state.index_sync_status = {"status": "OK", **sync_res, "error": None}
    except Exception as ex:
        app_instance.state.index_sync_status = {"status": "FAILED", "error": str(ex)}

    consumer: TicketStreamConsumer | None = None
    worker_task: asyncio.Task[None] | None = None
    if settings.enable_stream_worker:
        consumer = TicketStreamConsumer()
        worker_task = asyncio.create_task(consumer.run_forever())

    app_instance.state.stream_consumer = consumer
    app_instance.state.worker_task = worker_task

    try:
        yield
    finally:
        if consumer is not None:
            consumer.stop()
        if worker_task is not None:
            worker_task.cancel()
            try:
                await worker_task
            except asyncio.CancelledError:
                pass
        if consumer is not None:
            await consumer.close()
        await java_client.aclose()
        await llm_provider.aclose()
        checkpointer_manager.close()
        db.close()


app = FastAPI(
    title="DeskPilot AI Engine",
    version="0.1.0",
    lifespan=lifespan,
)
app.include_router(router)
