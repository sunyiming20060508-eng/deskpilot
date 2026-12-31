import uuid
from typing import Any

import pytest
import redis.asyncio as aioredis

from app.config import get_settings
from app.worker.stream_consumer import TicketStreamConsumer


class StubJavaClient:
    def __init__(self) -> None:
        self.get_calls = 0

    async def get_ticket_context(self, tenant_id: int, ticket_id: int) -> dict[str, Any]:
        self.get_calls += 1
        return {
            "ticketId": ticket_id,
            "tenantId": tenant_id,
            "title": "转人工测试",
            "description": "请直接转人工处理",
            "category": "ACCOUNT_AUTH",
            "status": "IN_PROGRESS",
            "ownerMode": "HUMAN",  # Already HUMAN so graph won't run callbacks
            "assignmentEpoch": 2,
            "recentMessages": [],
        }


@pytest.mark.asyncio
async def test_stream_consumer_deduplicates_identical_event_id():
    settings = get_settings()
    redis_client = aioredis.from_url(settings.redis_url, decode_responses=True)
    stub_java = StubJavaClient()
    consumer = TicketStreamConsumer(redis_client=redis_client, client=stub_java)  # type: ignore[arg-type]

    event_id = f"test-dedup-{uuid.uuid4().hex}"
    fields = {
        "event_id": event_id,
        "tenant_id": "1",
        "aggregate_type": "TICKET",
        "aggregate_id": "1004",
        "event_type": "TICKET_CREATED",
        "payload_json": "{}",
    }
    try:
        # First delivery acquires dedup lock and calls Java
        await consumer.process_event(fields)
        # Duplicate delivery MUST be skipped by Redis SET NX
        second = await consumer.process_event(fields)
        assert second is False
        assert stub_java.get_calls == 1
        assert await redis_client.get(f"deskpilot:ai:processed:{event_id}") == "DONE"
    finally:
        await redis_client.delete(f"deskpilot:ai:processed:{event_id}")
        await redis_client.aclose()


class FlakyJavaClient(StubJavaClient):
    def __init__(self) -> None:
        super().__init__()
        self.failed_once = False

    async def get_ticket_context(self, tenant_id: int, ticket_id: int) -> dict[str, Any]:
        if not self.failed_once:
            self.failed_once = True
            raise RuntimeError("Transient Java Server 503")
        return await super().get_ticket_context(tenant_id, ticket_id)


@pytest.mark.asyncio
async def test_stream_consumer_releases_lock_and_does_not_xack_on_failure_then_retries_successfully():
    settings = get_settings()
    redis_client = aioredis.from_url(settings.redis_url, decode_responses=True)
    flaky_java = FlakyJavaClient()
    test_stream = f"deskpilot:test:stream:{uuid.uuid4().hex}"
    consumer = TicketStreamConsumer(redis_client=redis_client, client=flaky_java)  # type: ignore[arg-type]

    event_id = f"test-retry-{uuid.uuid4().hex}"
    fields = {
        "event_id": event_id,
        "tenant_id": "1",
        "aggregate_type": "TICKET",
        "aggregate_id": "1004",
        "event_type": "TICKET_CREATED",
        "payload_json": "{}",
    }
    try:
        await redis_client.xgroup_create(test_stream, "deskpilot-ai-workers", id="0", mkstream=True)
        msg_id = await redis_client.xadd(test_stream, fields)
        # Deliver via xreadgroup so message enters PEL
        entries = await redis_client.xreadgroup(
            groupname="deskpilot-ai-workers",
            consumername="test-worker",
            streams={test_stream: ">"},
            count=1,
        )
        assert entries

        # First attempt fails -> MUST NOT XACK and MUST release dedup lock
        await consumer.handle_message(msg_id, fields, stream_key=test_stream)
        assert await redis_client.get(f"deskpilot:ai:processed:{event_id}") is None
        pending = await redis_client.xpending_range(test_stream, "deskpilot-ai-workers", min=msg_id, max=msg_id, count=1)
        assert len(pending) == 1

        # Second attempt succeeds -> MUST mark DONE and XACK
        await consumer.handle_message(msg_id, fields, stream_key=test_stream)
        assert await redis_client.get(f"deskpilot:ai:processed:{event_id}") == "DONE"
        pending_after = await redis_client.xpending_range(test_stream, "deskpilot-ai-workers", min=msg_id, max=msg_id, count=1)
        assert len(pending_after) == 0
        assert flaky_java.get_calls == 1
    finally:
        await redis_client.delete(test_stream, f"deskpilot:ai:processed:{event_id}")
        await redis_client.aclose()
