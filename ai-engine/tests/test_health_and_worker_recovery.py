import asyncio
from unittest.mock import AsyncMock

import httpx
import pytest

from app.main import app
from app.worker.stream_consumer import TicketStreamConsumer


@pytest.mark.asyncio
async def test_ready_endpoint_distinguishes_worker_states_and_http_semantics():
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://testserver") as client:
        # 1. Worker crashed -> /ready must return 503
        done_task = asyncio.get_running_loop().create_future()
        done_task.set_result(None)
        app.state.worker_task = done_task
        app.state.stream_consumer = None
        app.state.index_sync_status = {"status": "OK", "synced_docs": 0}

        resp_crashed = await client.get("/ready")
        assert resp_crashed.status_code == 503
        assert resp_crashed.json()["worker"] == "CRASHED"

        # 2. Worker healthy & idle (no recent messages) -> /ready returns 200 READY
        running_task = asyncio.get_running_loop().create_future()
        fake_consumer = AsyncMock()
        fake_consumer.get_health_snapshot = AsyncMock(
            return_value={
                "redis_ok": True,
                "running": True,
                "group_ready": True,
                "stream_length": 0,
                "dlq_length": 0,
                "pending_count": 0,
                "acked_count": 0,
                "failed_count": 0,
                "dlq_count": 0,
                "last_error": None,
            }
        )
        app.state.worker_task = running_task
        app.state.stream_consumer = fake_consumer

        resp_ready = await client.get("/ready")
        assert resp_ready.status_code == 200
        body = resp_ready.json()
        assert body["status"] == "READY"
        assert body["worker"] == "READY"
        assert body["metrics"]["dlq_length"] == 0

        # 3. /health stays lightweight 200
        resp_health = await client.get("/health")
        assert resp_health.status_code == 200
        assert resp_health.json()["postgres"] == "UP"


@pytest.mark.asyncio
async def test_stream_consumer_retries_group_init_until_redis_recovers():
    attempts = 0
    fake_redis = AsyncMock()

    async def flaky_xgroup_create(*_args, **_kwargs):
        nonlocal attempts
        attempts += 1
        if attempts == 1:
            raise ConnectionError("Redis starting up")
        return True

    fake_redis.xgroup_create = AsyncMock(side_effect=flaky_xgroup_create)
    fake_redis.xautoclaim = AsyncMock(return_value=("0-0", []))

    consumer = TicketStreamConsumer(redis_client=fake_redis, consumer_name="test-retry-worker")

    async def stop_after_read(*_args, **_kwargs):
        consumer.stop()
        return []

    fake_redis.xreadgroup = AsyncMock(side_effect=stop_after_read)
    await consumer.run_forever()

    assert attempts == 2
    assert consumer.group_ready is True
    assert consumer.last_error is None


@pytest.mark.asyncio
async def test_r05_llm_provider_fails_explicitly_when_mock_disabled_and_keys_missing():
    from app.config import Settings
    from app.llm.provider import LlmProvider

    prod_settings = Settings(llm_mock_mode=False, llm_api_key="", embedding_api_key="")
    provider = LlmProvider()
    provider._settings = prod_settings

    with pytest.raises(RuntimeError, match="EMBEDDING_API_KEY"):
        await provider.embed("测试向量化")

    with pytest.raises(RuntimeError, match="LLM_API_KEY"):
        await provider.generate_grounded_reply(
            "测试提问",
            [{"doc_code": "KB-1", "doc_title": "文档1", "content": "内容", "rerank_score": 0.9}],
        )

    # 显式开启 mock 模式仍可模拟
    mock_provider = LlmProvider()
    mock_provider._settings = Settings(llm_mock_mode=True, llm_api_key="", embedding_api_key="")
    vec = await mock_provider.embed("测试向量化")
    assert len(vec) == prod_settings.embedding_dim
    reply, _, _ = await mock_provider.generate_grounded_reply(
        "测试提问",
        [{"doc_code": "KB-1", "doc_title": "文档1", "content": "内容", "rerank_score": 0.9}],
    )
    assert "[C1]" in reply
