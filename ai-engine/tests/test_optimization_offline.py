import asyncio
import json
from contextlib import contextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import pytest
from langgraph.checkpoint.memory import InMemorySaver
from fastapi import FastAPI, HTTPException
from starlette.requests import Request

from app.api import routes
from app.clients.java_client import JavaInternalClient
from app.config import Settings
from app.graphs import hitl_tool_graph as hitl_graph
from app.worker import stream_consumer
from app.llm.provider import LlmProvider
from app.rag import indexer
from app.security.hmac_auth import InternalHmacAuth
from app.worker.stream_consumer import TicketStreamConsumer


def request_for(body, headers):
    scope = {"type": "http", "method": "POST", "path": "/test", "query_string": b"", "headers": [(k.lower().encode(), v.encode()) for k, v in headers.items()]}
    async def receive():
        return {"type": "http.request", "body": body, "more_body": False}
    return Request(scope, receive)


@pytest.mark.asyncio
async def test_hmac_fail_closed_ttl_and_invalid_utf8(monkeypatch):
    settings = Settings(internal_hmac_allowed_skew_seconds=400)
    monkeypatch.setattr(routes, "get_settings", lambda: settings)
    redis = SimpleNamespace(set=AsyncMock(return_value=True))
    monkeypatch.setattr(routes, "_get_nonce_redis", lambda: redis)
    auth = InternalHmacAuth(settings.internal_hmac_secret, 400)
    headers = auth.build_headers("POST", "/test", 1, "{}")
    assert await routes.verify_internal_hmac(request_for(b"{}", headers)) == 1
    assert redis.set.await_args.kwargs["ex"] >= 830
    redis.set.side_effect = ConnectionError("offline")
    with pytest.raises(HTTPException) as error:
        await routes.verify_internal_hmac(request_for(b"{}", headers))
    assert error.value.status_code == 503
    with pytest.raises(HTTPException) as error:
        await routes.verify_internal_hmac(request_for(b"\xff", headers))
    assert error.value.status_code == 400


class FakeRedis:
    def __init__(self):
        self.values = {}
        self.acks = []
        self.added = []
        self.race = False

    async def get(self, key):
        return self.values.get(key)

    async def set(self, key, value, nx=False, ex=None):
        if nx and self.race:
            self.values[key] = "PROCESSING:other"
        if nx and key in self.values:
            return False
        self.values[key] = value
        return True

    async def eval(self, script, count, key, value, *args):
        if self.values.get(key) != value:
            return 0
        if "'DEL'" in script:
            del self.values[key]
        elif "'SET'" in script:
            self.values[key] = "DONE"
        return 1

    async def xack(self, *args):
        self.acks.append(args)

    async def xadd(self, *args, **kwargs):
        self.added.append(args)

    async def xautoclaim(self, *args, **kwargs):
        return ("0-0", [("1-0", fields())])

    async def xpending_range(self, *args, **kwargs):
        return [{"times_delivered": 99}]


def fields():
    return {"event_id": "e1", "event_type": "TICKET_CREATED", "tenant_id": "1", "aggregate_id": "2"}


@pytest.mark.asyncio
async def test_stream_race_and_active_lease_are_not_acked_or_dlq():
    redis = FakeRedis()
    redis.race = True
    consumer = TicketStreamConsumer(redis_client=redis)
    assert not await consumer.handle_message("1-0", fields())
    assert redis.acks == []
    await consumer.reclaim_pending()
    assert redis.acks == [] and redis.added == []


@pytest.mark.asyncio
async def test_stream_failure_cannot_delete_another_owner():
    redis = FakeRedis()
    async def fail(*args):
        redis.values["deskpilot:ai:processed:e1"] = "PROCESSING:other"
        raise RuntimeError("failed")
    consumer = TicketStreamConsumer(redis_client=redis, client=SimpleNamespace(get_ticket_context=fail))
    with pytest.raises(RuntimeError):
        await consumer.process_event(fields())
    assert redis.values["deskpilot:ai:processed:e1"] == "PROCESSING:other"


@pytest.mark.asyncio
async def test_embedding_dimensions_and_batch_order():
    provider = LlmProvider()
    provider._settings = Settings(llm_mock_mode=False, embedding_api_key="key", embedding_dim=2)
    create = AsyncMock(return_value=SimpleNamespace(data=[SimpleNamespace(index=0, embedding=[1])]))
    provider._embed_client = SimpleNamespace(embeddings=SimpleNamespace(create=create))
    with pytest.raises(ValueError):
        await provider.embed("x")
    async def batch(**kwargs):
        return SimpleNamespace(data=[SimpleNamespace(index=i, embedding=[float(i), 0]) for i in reversed(range(len(kwargs["input"])))])
    create.side_effect = batch
    result = await provider.embed_batch(["a", "b", "c"], batch_size=2)
    assert result == [[0, 0], [1, 0], [0, 0]]
    assert create.await_count == 3


@pytest.mark.asyncio
async def test_index_metadata_and_rebuild_mode(monkeypatch):
    doc = {"id": 7, "tenant_id": 1, "doc_code": "D", "title": "T", "category": "C", "summary": "", "content": "content", "tags_json": "[]", "status": "PUBLISHED", "version": 1}
    calls = []
    class Cursor:
        rowcount = 0
        def __enter__(self): return self
        def __exit__(self, *args): pass
        def execute(self, sql, params=None):
            calls.append((sql, params))
            self.sql = sql
        def fetchone(self):
            return {"status": "PUBLISHED", "version": 1} if "SELECT status, version" in self.sql else doc
        def fetchall(self):
            return [{"tenant_id": 1, "doc_id": 7}]
    class Conn:
        def cursor(self): return Cursor()
        def commit(self): pass
    @contextmanager
    def connection(): yield Conn()
    monkeypatch.setattr(indexer.db, "connection", connection)
    monkeypatch.setattr(indexer.llm_provider, "embed_batch", AsyncMock(side_effect=lambda texts: [[0.0] for _ in texts]))
    await indexer.sync_kb_documents(tenant_id=1, doc_id=7)
    row = next(params for sql, params in calls if "INSERT INTO ai_kb_chunks" in sql)
    meta = json.loads(row[-1])
    settings = indexer.get_settings()
    assert meta["embed_mode"] == ("mock" if indexer.llm_provider.mock_mode else "real")
    assert meta["embed_model"] == settings.embedding_model and meta["embed_dim"] == settings.embedding_dim
    monkeypatch.setattr(indexer.llm_provider._settings, "llm_mock_mode", False)
    monkeypatch.setattr(indexer, "sync_kb_documents", AsyncMock(return_value={"synced_docs": 1, "synced_chunks": 1}))
    result = await indexer.ensure_missing_kb_indexes(tenant_id=1)
    sql, params = next((sql, params) for sql, params in calls if "BOOL_AND" in sql)
    assert params[0] == "real" and "NOT COALESCE(c.embed_matches, FALSE)" in sql
    assert result["missing_found"] == 1


@pytest.mark.asyncio
async def test_route_passes_expected_message_sequence(monkeypatch):
    triage = AsyncMock(return_value={})
    hitl = AsyncMock(return_value={})
    monkeypatch.setattr(routes, "run_l1_triage", triage)
    monkeypatch.setattr(routes, "start_hitl_tool_workflow", hitl)
    await routes.triage_run(routes.TriageRunRequest(tenant_id=1, ticket_id=2, query="q", callback_java=True, expected_msg_seq=42), 1)
    await routes.hitl_start(routes.HitlStartRequest(tenantId=1, ticketId=2, toolName="tool", expectedMsgSeq=42), 1)
    assert triage.await_args.kwargs["expected_msg_seq"] == 42
    assert hitl.await_args.kwargs["expected_msg_seq"] == 42


@pytest.mark.asyncio
async def test_callback_sequence_required_only_when_enabled(monkeypatch):
    app = FastAPI()
    app.include_router(routes.router)
    app.dependency_overrides[routes.verify_internal_hmac] = lambda: 1
    monkeypatch.setattr(routes, "run_l1_triage", AsyncMock(return_value={}))
    monkeypatch.setattr(routes, "start_hitl_tool_workflow", AsyncMock(return_value={}))
    triage = dict(tenant_id=1, ticket_id=2, query="q")
    hitl = dict(tenantId=1, ticketId=2, toolName="tool")
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as http:
        assert (await http.post("/internal/v1/triage/run", json=dict(triage, callback_java=True))).status_code == 422
        assert (await http.post("/internal/v1/hitl/start", json=hitl)).status_code == 422
        assert (await http.post("/internal/v1/triage/run", json=triage)).status_code == 200
        assert (await http.post("/internal/v1/hitl/start", json=dict(hitl, callbackJava=False))).status_code == 200


@pytest.mark.asyncio
async def test_java_reply_http_contract(monkeypatch):
    def handler(request):
        body = json.loads(request.content)
        if body.get("expectedMsgSeq") is None or body.get("expectedEpoch") is None:
            return httpx.Response(400)
        assert body["expectedMsgSeq"] == 42 and body["expectedEpoch"] == 3
        return httpx.Response(200, json={"data": {"messageId": 5}})

    client = JavaInternalClient()
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler), base_url="http://java") as http:
        monkeypatch.setattr(client, "_get_client", lambda: http)
        assert (await http.post("/api/v1/internal/tickets/2/ai-reply", json={"expectedEpoch": 3})).status_code == 400
        assert await client.post_ai_reply(1, 2, 3, "reply", [], "trace", expected_msg_seq=42) == {"messageId": 5}


@pytest.mark.asyncio
async def test_grounded_query_limit():
    provider = LlmProvider()
    provider._settings = Settings(llm_mock_mode=True)
    _, size, _ = await provider.generate_grounded_reply("x" * 4001, [{"doc_code": "D", "doc_title": "T"}])
    assert size == 4000


@pytest.mark.asyncio
async def test_missing_sequence_blocks_client_and_skips_stream(monkeypatch):
    client = JavaInternalClient()
    http = AsyncMock()
    monkeypatch.setattr(client, "_get_client", lambda: http)
    with pytest.raises(ValueError, match="expected_msg_seq"):
        await client.post_ai_reply(1, 2, 1, "reply", [], "trace")
    http.post.assert_not_awaited()
    monkeypatch.setattr(client, "get_ticket_context", AsyncMock(return_value={"ownerMode": "AI_AUTO"}))
    triage = AsyncMock()
    monkeypatch.setattr(stream_consumer, "run_l1_triage", triage)
    redis = FakeRedis()
    consumer = TicketStreamConsumer(redis, client)
    assert not await consumer.handle_message("1-0", fields())
    assert len(redis.acks) == 1 and redis.values["deskpilot:ai:processed:e1"] == "DONE"
    triage.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("branch", ["missing", "denied", "resume"])
async def test_hitl_without_sequence_preserves_result(monkeypatch, branch, caplog):
    monkeypatch.setattr(hitl_graph, "_record_hitl_trace", lambda *a, **kw: None)
    client = AsyncMock()
    client.create_approval.return_value = {"id": 9}
    client.execute_tool.return_value = {"result": {}}
    if branch == "denied":
        client.create_approval.side_effect = ValueError("denied")
    saver = InMemorySaver()
    result = await hitl_graph.start_hitl_tool_workflow(
        1, 2, 1, "refund_order", {}, checkpointer=saver, client=client,
        missing_fields=["orderNo"] if branch == "missing" else [],
    )
    if branch == "resume":
        assert result["status"] == "WAITING_APPROVAL"
        result = await hitl_graph.resume_hitl_tool_workflow(
            1, result["threadId"], 9, "APPROVED", checkpointer=saver, client=client,
        )
        assert result["status"] == "EXECUTED" and result["javaReplyResult"]["skipped"]
        client.execute_tool.assert_awaited_once()
    else:
        assert result["status"] == "INVALID_ARGS"
    assert result["replyContent"] and "expected_msg_seq" in caplog.text
    client.post_ai_reply.assert_not_awaited()


@pytest.mark.asyncio
async def test_no_eval_checks_ownership():
    redis = FakeRedis()
    redis.eval = None
    redis.delete = AsyncMock(side_effect=redis.values.pop)
    consumer = TicketStreamConsumer(redis)
    redis.values["k"] = "owner"
    assert await consumer._renew_lease_once("k", "owner")
    assert not await consumer._renew_lease_once("k", "other")
    await consumer._release_lease("k", "other")
    with pytest.raises(RuntimeError):
        await consumer._finish_lease("k", "other")
    await consumer._finish_lease("k", "owner")
    assert redis.values["k"] == "DONE"
    redis.values["k"] = "new"
    await consumer._release_lease("k", "new")
    assert "k" not in redis.values


@pytest.mark.asyncio
@pytest.mark.parametrize("failure", [False, True])
async def test_renewal_stops_work(monkeypatch, failure):
    redis = FakeRedis()
    cancelled = asyncio.Event()

    async def blocked(*args):
        try:
            await asyncio.Event().wait()
        finally:
            cancelled.set()

    async def renew(script, count, key, value, *args):
        if failure:
            raise ConnectionError("redis down")
        redis.values[key] = "PROCESSING:other"
        return 0

    redis.eval = renew
    consumer = TicketStreamConsumer(redis, SimpleNamespace(get_ticket_context=blocked))
    monkeypatch.setattr(stream_consumer, "asyncio", SimpleNamespace(
        create_task=asyncio.create_task, Event=asyncio.Event, sleep=lambda _: asyncio.sleep(0),
        CancelledError=asyncio.CancelledError,
    ))
    with pytest.raises(RuntimeError, match="Processing lease lost during execution"):
        await asyncio.wait_for(consumer.process_event(fields()), 2)
    assert cancelled.is_set() and not redis.acks
    assert redis.values["deskpilot:ai:processed:e1"].startswith("PROCESSING:")


@pytest.mark.asyncio
async def test_release_error_preserves_business_error():
    redis = FakeRedis()
    redis.eval = AsyncMock(side_effect=ConnectionError("lua failed"))
    redis.delete = AsyncMock()
    client = SimpleNamespace(get_ticket_context=AsyncMock(side_effect=ValueError("business")))
    with pytest.raises(ValueError, match="business"):
        await TicketStreamConsumer(redis, client).process_event(fields())
    redis.delete.assert_not_awaited()


@pytest.mark.asyncio
async def test_done_race_acks_without_counting():
    redis = FakeRedis()
    redis.get = AsyncMock(side_effect=[None, "DONE", None, "DONE"])
    redis.set = AsyncMock(return_value=False)
    consumer = TicketStreamConsumer(redis)
    assert not await consumer.process_event(fields())
    assert not await consumer.handle_message("1-0", fields())
    assert redis.set.await_count == 2 and len(redis.acks) == 1
    assert consumer.acked_count == consumer.failed_count == 0


@pytest.mark.asyncio
@pytest.mark.parametrize("operation", ["get", "xack"])
async def test_precheck_errors_are_counted(operation):
    redis = FakeRedis()
    redis.values["deskpilot:ai:processed:e1"] = "DONE"
    setattr(redis, operation, AsyncMock(side_effect=ConnectionError()))
    consumer = TicketStreamConsumer(redis)
    assert not await consumer.handle_message("1-0", fields())
    assert consumer.failed_count == 1


@pytest.mark.asyncio
async def test_batch_waits_before_clearing_locks(caplog):
    redis = FakeRedis()
    consumer = TicketStreamConsumer(redis)
    consumer.group_ready = True
    consumer.reclaim_pending = AsyncMock()
    messages = [(kind, dict(fields(), aggregate_type=kind)) for kind in ("TICKET", "KB_DOCUMENT")]
    redis.xreadgroup = AsyncMock(return_value=[("stream", messages)])
    started = asyncio.Event()
    finish = asyncio.Event()

    async def handle(msg_id, data):
        if msg_id == "TICKET":
            await started.wait()
            consumer.stop()
            raise ValueError("batch error")
        started.set()
        await finish.wait()

    consumer.handle_message = handle
    task = asyncio.create_task(consumer.run_forever())
    try:
        await asyncio.wait_for(consumer._stop_event.wait(), 2)
        await asyncio.sleep(0)
        assert set(consumer._ticket_locks) == {"TICKET:2", "KB_DOCUMENT:2"}
        assert not task.done()
    finally:
        finish.set()
        await asyncio.wait_for(task, 2)
    assert not consumer._ticket_locks and "batch error" in caplog.text
