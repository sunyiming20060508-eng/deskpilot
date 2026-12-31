import json
import uuid
from unittest.mock import AsyncMock

import httpx
import pytest

from app.config import get_settings
from app.db.checkpointer import CheckpointManager
from app.db.pg_pool import db
from app.graphs.hitl_tool_graph import (
    resume_hitl_tool_workflow,
    start_hitl_tool_workflow,
)
from app.graphs.l1_triage_graph import run_l1_triage
from app.main import app as fastapi_app
from app.rag.indexer import sync_kb_documents
from app.security.hmac_auth import InternalHmacAuth


@pytest.mark.asyncio
async def test_l1_read_tools_query_order_and_quota():
    fake_client = AsyncMock()
    fake_client.execute_tool = AsyncMock(
        return_value={
            "executed": True,
            "idempotentHit": False,
            "result": {
                "orders": [
                    {
                        "orderNo": "YF-ORD-20260401-001",
                        "productName": "云帆开放平台 企业版年付订阅 (500 QPS)",
                        "amountCents": 2880000,
                        "refundAmountCents": 0,
                        "refundableCents": 2880000,
                        "status": "PAID",
                    }
                ]
            },
        }
    )
    fake_client.post_ai_reply = AsyncMock(
        return_value={"deliveredToCustomer": True, "visibility": "PUBLIC", "messageId": 901, "msgSeq": 2}
    )

    state = await run_l1_triage(
        tenant_id=1,
        ticket_id=1001,
        expected_epoch=1,
        expected_msg_seq=42,
        raw_query="请帮我查一下订单 YF-ORD-20260401-001 的当前状态",
        category="BILLING_REFUND",
        client=fake_client,
        enable_java_callback=True,
    )

    assert state["final_action"] == "REPLIED"
    fake_client.execute_tool.assert_awaited_once()
    call_kwargs = fake_client.execute_tool.await_args.kwargs
    assert call_kwargs["tool_name"] == "query_order"
    assert call_kwargs["args"]["orderNo"] == "YF-ORD-20260401-001"
    assert "YF-ORD-20260401-001" in state["draft_answer"]
    fake_client.post_ai_reply.assert_awaited_once()
    assert fake_client.post_ai_reply.await_args.kwargs["expected_msg_seq"] == 42

    # Also verify query_api_quota
    fake_client2 = AsyncMock()
    fake_client2.execute_tool = AsyncMock(
        return_value={
            "executed": True,
            "idempotentHit": False,
            "result": {
                "quotas": [
                    {
                        "appId": "app_yf_jiguang_prod",
                        "planTier": "ENTERPRISE",
                        "dailyLimit": 5000000,
                        "dailyUsed": 4128500,
                        "qpsLimit": 500,
                        "apiKeyMasked": "yf_live_9f8a********4e2c",
                        "keyVersion": 3,
                        "status": "ACTIVE",
                    }
                ]
            },
        }
    )
    fake_client2.post_ai_reply = AsyncMock(return_value={"deliveredToCustomer": True, "visibility": "PUBLIC"})

    state2 = await run_l1_triage(
        tenant_id=1,
        ticket_id=1001,
        expected_epoch=1,
        expected_msg_seq=42,
        raw_query="请查询一下我的 app_yf_jiguang_prod 的 API 配额和 QPS 用量",
        category="QUOTA_SUBSCRIPTION",
        client=fake_client2,
        enable_java_callback=True,
    )
    assert state2["final_action"] == "REPLIED"
    assert fake_client2.post_ai_reply.await_args.kwargs["expected_msg_seq"] == 42
    assert fake_client2.execute_tool.await_args.kwargs["tool_name"] == "query_api_quota"
    assert "app_yf_jiguang_prod" in state2["draft_answer"]
    assert "500" in state2["draft_answer"]


@pytest.mark.asyncio
@pytest.mark.parametrize("java_receipt", [False, True])
async def test_l2_hitl_postgres_saver_persists_and_resumes_across_restart(java_receipt):
    thread_id = f"test-hitl-restart-{uuid.uuid4().hex[:12]}"
    idem_key = f"idem-test-{uuid.uuid4().hex[:12]}"

    # Step 1: Process 1 starts HITL workflow and suspends at interrupt()
    mgr1 = CheckpointManager()
    saver1 = mgr1.open()

    client1 = AsyncMock()
    client1.create_approval = AsyncMock(return_value={"id": 8801, "status": "PENDING"})

    start_res = await start_hitl_tool_workflow(
        tenant_id=1,
        ticket_id=1001,
        expected_epoch=1,
        expected_msg_seq=42,
        tool_name="refund_order",
        tool_args={"orderNo": "YF-ORD-20260401-001", "amountCents": 50000, "reason": "单元测试退款"},
        summary="订单退款 50000 分",
        thread_id=thread_id,
        idempotency_key=idem_key,
        checkpointer=saver1,
        client=client1,
        enable_java_callback=True,
    )

    assert start_res["status"] == "WAITING_APPROVAL"
    assert start_res["interrupted"] is True
    assert start_res["approvalRequestId"] == 8801
    client1.create_approval.assert_awaited_once()

    # Verify PostgreSQL checkpoints table actually persisted this thread_id
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT COUNT(*) AS cnt FROM checkpoints WHERE thread_id = %s", (thread_id,))
            cp_cnt = int(cur.fetchone()["cnt"])
    assert cp_cnt >= 1

    # Step 2: Destroy original checkpointer & pool completely to simulate Python process restart
    mgr1.close()
    del saver1
    del mgr1

    # Step 3: Brand-new CheckpointManager & fresh Graph instance resume from PG Checkpoint
    mgr2 = CheckpointManager()
    saver2 = mgr2.open()
    try:
        client2 = AsyncMock()
        client2.execute_tool = AsyncMock(
            return_value={
                "notificationHandledByJava": java_receipt,
                "executed": True,
                "idempotentHit": False,
                "result": {
                    "orderNo": "YF-ORD-20260401-001",
                    "refundedThisTimeCents": 50000,
                    "refundAmountCents": 50000,
                    "totalAmountCents": 2880000,
                    "orderStatus": "REFUND_PENDING",
                },
            }
        )
        client2.post_ai_reply = AsyncMock(
            return_value={"deliveredToCustomer": True, "visibility": "PUBLIC", "messageId": 999, "msgSeq": 5}
        )

        resume_res = await resume_hitl_tool_workflow(
            tenant_id=1,
            thread_id=thread_id,
            approval_request_id=8801,
            decision="APPROVED",
            approval_token="tok-verified-123456",
            comment="核实无误批准退款",
            checkpointer=saver2,
            client=client2,
            enable_java_callback=True,
        )

        assert resume_res["status"] == "EXECUTED"
        assert resume_res["decision"] == "APPROVED"
        client2.execute_tool.assert_awaited_once()
        exec_kwargs = client2.execute_tool.await_args.kwargs
        assert exec_kwargs["tool_name"] == "refund_order"
        assert exec_kwargs["approval_request_id"] == 8801
        assert exec_kwargs["approval_token"] == "tok-verified-123456"
        assert exec_kwargs["idempotency_key"] == idem_key
        if java_receipt:
            client2.post_ai_reply.assert_not_awaited()
        else:
            client2.post_ai_reply.assert_awaited_once()
            assert client2.post_ai_reply.await_args.kwargs["expected_msg_seq"] == 42
        assert "500.00 元" in resume_res["replyContent"]
    finally:
        mgr2.close()
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("DELETE FROM checkpoint_writes WHERE thread_id = %s", (thread_id,))
                cur.execute("DELETE FROM checkpoint_blobs WHERE thread_id = %s", (thread_id,))
                cur.execute("DELETE FROM checkpoints WHERE thread_id = %s", (thread_id,))
            conn.commit()


@pytest.mark.asyncio
async def test_l2_hitl_rejected_never_executes_write_tool():
    thread_id = f"test-hitl-reject-{uuid.uuid4().hex[:12]}"
    idem_key = f"idem-rej-{uuid.uuid4().hex[:12]}"
    mgr = CheckpointManager()
    saver = mgr.open()

    try:
        client = AsyncMock()
        client.create_approval = AsyncMock(return_value={"id": 8802, "status": "PENDING"})
        client.execute_tool = AsyncMock()
        client.post_ai_reply = AsyncMock(return_value={"deliveredToCustomer": True, "visibility": "PUBLIC"})

        start_res = await start_hitl_tool_workflow(
            tenant_id=1,
            ticket_id=1001,
            expected_epoch=1,
            expected_msg_seq=42,
            tool_name="reset_api_key",
            tool_args={"appId": "app_yf_jiguang_prod", "reason": "测试驳回"},
            thread_id=thread_id,
            idempotency_key=idem_key,
            checkpointer=saver,
            client=client,
            enable_java_callback=True,
        )
        assert start_res["status"] == "WAITING_APPROVAL"

        resume_res = await resume_hitl_tool_workflow(
            tenant_id=1,
            thread_id=thread_id,
            approval_request_id=8802,
            decision="REJECTED",
            approval_token=None,
            comment="未完成企业安全身份二次核验",
            checkpointer=saver,
            client=client,
            enable_java_callback=True,
        )

        assert resume_res["status"] == "REJECTED"
        client.execute_tool.assert_not_awaited()
        client.post_ai_reply.assert_not_awaited()
        assert resume_res["javaReplyResult"]["skipped"] is True
        assert resume_res["javaReplyResult"]["reason"] == "HANDLED_BY_JAVA_REJECT_TX"
    finally:
        mgr.close()
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("DELETE FROM checkpoint_writes WHERE thread_id = %s", (thread_id,))
                cur.execute("DELETE FROM checkpoint_blobs WHERE thread_id = %s", (thread_id,))
                cur.execute("DELETE FROM checkpoints WHERE thread_id = %s", (thread_id,))
            conn.commit()


@pytest.mark.asyncio
async def test_copilot_sse_stream_hmac_isolation_and_trace(prepare_sample_index):
    await sync_kb_documents()
    settings = get_settings()
    hmac_auth = InternalHmacAuth(settings.internal_hmac_secret, settings.internal_hmac_allowed_skew_seconds)

    path = "/internal/v1/copilot/draft/stream"
    payload = {
        "tenantId": 1,
        "ticketId": 1004,
        "ticketNo": "YF-TKT-20260420-004",
        "title": "Webhook 回调验签报错 ERR_WEBHOOK_SIG_MISMATCH",
        "description": "升级 Java SDK 后验签总是失败",
        "category": "API_INTEGRATION",
        "agentHint": "提醒客户核对原始字节流与时间戳偏差",
        "recentMessages": [
            {"msgSeq": 1, "senderType": "CUSTOMER", "content": "X-Yunfan-Signature 一直不匹配怎么排查？"}
        ],
    }
    body_str = json.dumps(payload, ensure_ascii=False)
    headers = hmac_auth.build_headers("POST", path, 1, body_str)
    headers["Content-Type"] = "application/json"

    transport = httpx.ASGITransport(app=fastapi_app)
    async with httpx.AsyncClient(transport=transport, base_url="http://testserver") as client:
        # 1. Missing HMAC -> 401
        unauth = await client.post(path, content=body_str.encode("utf-8"), headers={"Content-Type": "application/json"})
        assert unauth.status_code == 401

        # 2. Valid HMAC -> SSE stream with citations -> multiple tokens -> meta -> done
        resp = await client.post(path, content=body_str.encode("utf-8"), headers=headers)
        assert resp.status_code == 200
        assert "text/event-stream" in resp.headers.get("content-type", "")

        raw_frames = [f.strip() for f in resp.text.split("\n\n") if f.strip()]
        events: list[tuple[str, object]] = []
        for frame in raw_frames:
            ev_name = ""
            data_str = ""
            for line in frame.splitlines():
                if line.startswith("event:"):
                    ev_name = line[6:].strip()
                elif line.startswith("data:"):
                    data_str = line[5:].strip()
            if ev_name and data_str:
                events.append((ev_name, json.loads(data_str)))

        ev_names = [e[0] for e in events]
        assert ev_names[0] == "citations"
        assert ev_names[-2] == "meta"
        assert ev_names[-1] == "done"

        token_events = [e[1] for e in events if e[0] == "token"]
        assert len(token_events) >= 3

        citations = events[0][1]
        assert isinstance(citations, list) and len(citations) >= 1
        # Tenant 1 must NEVER leak Tenant 2 (XH-) docs
        for c in citations:
            assert str(c["docCode"]).startswith("YF-")

        meta = events[-2][1]
        assert isinstance(meta, dict)
        trace_id = meta["traceId"]
        assert trace_id.startswith("cp-")
        assert len(meta["suggestedTags"]) >= 1

    # Verify ai_trace_spans persisted agent_copilot span
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT graph_name, status FROM ai_trace_spans WHERE trace_id = %s AND graph_name = 'agent_copilot'",
                (trace_id,),
            )
            row = cur.fetchone()
    assert row is not None
    assert row["status"] == "OK"


@pytest.mark.asyncio
async def test_java_client_reuses_loop_safely_across_hitl_start_resume_and_new_loops():
    import asyncio as _asyncio

    from app.clients.java_client import JavaInternalClient

    call_log: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        call_log.append(f"{request.method} {request.url.path}")
        if request.url.path == "/api/v1/internal/approvals":
            return httpx.Response(200, json={"code": 0, "data": {"id": 9911, "status": "PENDING"}})
        if request.url.path == "/api/v1/internal/tools/execute":
            return httpx.Response(
                200,
                json={
                    "code": 0,
                    "data": {
                        "executed": True,
                        "idempotentHit": False,
                        "result": {
                            "orderNo": "YF-ORD-20260401-001",
                            "refundedThisTimeCents": 1000,
                            "refundAmountCents": 1000,
                            "orderStatus": "REFUND_PENDING",
                        },
                    },
                },
            )
        if request.url.path.endswith("/ai-reply"):
            body = json.loads(request.content)
            if body.get("expectedMsgSeq") is None or body.get("expectedEpoch") is None:
                return httpx.Response(400)
            assert body["expectedMsgSeq"] == 42
            return httpx.Response(
                200,
                json={"code": 0, "data": {"deliveredToCustomer": True, "visibility": "PUBLIC", "messageId": 999}},
            )
        return httpx.Response(404, json={"code": 404, "message": "not found"})

    real_client = JavaInternalClient(base_url="http://mock-java.local")
    real_client._client = httpx.AsyncClient(
        base_url="http://mock-java.local",
        transport=httpx.MockTransport(handler),
    )
    real_client._client_loop = _asyncio.get_running_loop()

    mgr = CheckpointManager()
    saver = mgr.open()
    try:
        tid = f"test-loop-safe-{uuid.uuid4().hex[:12]}"
        s_res = await start_hitl_tool_workflow(
            tenant_id=1,
            ticket_id=1001,
            expected_epoch=1,
            expected_msg_seq=42,
            tool_name="refund_order",
            tool_args={"orderNo": "YF-ORD-20260401-001", "amountCents": 1000, "reason": "事件循环复用回归测试"},
            thread_id=tid,
            checkpointer=saver,
            client=real_client,
            enable_java_callback=True,
        )
        assert s_res["status"] == "WAITING_APPROVAL"

        # Missing threadId must raise LookupError instead of crashing with 500
        with pytest.raises(LookupError):
            await resume_hitl_tool_workflow(
                tenant_id=1,
                thread_id="non-existent-thread-id",
                approval_request_id=9911,
                decision="APPROVED",
                approval_token="tok",
                checkpointer=saver,
                client=real_client,
            )

        # Cross-tenant thread resume must raise PermissionError
        with pytest.raises(PermissionError):
            await resume_hitl_tool_workflow(
                tenant_id=2,
                thread_id=tid,
                approval_request_id=9911,
                decision="APPROVED",
                approval_token="tok",
                checkpointer=saver,
                client=real_client,
            )

        # Second call on the SAME real JavaInternalClient instance must not throw Event loop is closed
        r_res = await resume_hitl_tool_workflow(
            tenant_id=1,
            thread_id=tid,
            approval_request_id=9911,
            decision="APPROVED",
            approval_token="tok-loop-safe",
            checkpointer=saver,
            client=real_client,
            enable_java_callback=True,
        )
        assert r_res["status"] == "EXECUTED"
        assert len(call_log) == 3
    finally:
        await real_client.aclose()
        mgr.close()
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("DELETE FROM checkpoint_writes WHERE thread_id = %s", (tid,))
                cur.execute("DELETE FROM checkpoint_blobs WHERE thread_id = %s", (tid,))
                cur.execute("DELETE FROM checkpoints WHERE thread_id = %s", (tid,))
            conn.commit()
