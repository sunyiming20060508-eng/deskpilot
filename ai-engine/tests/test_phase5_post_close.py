import asyncio
import uuid
from typing import Any

import pytest
import redis.asyncio as aioredis

from app.config import get_settings
from app.db.pg_pool import db
from app.graphs.post_close_graph import QaAlreadyRunning, run_post_close
from app.rag.indexer import sync_kb_documents
from app.worker.stream_consumer import TicketStreamConsumer


class RecordingJavaClient:
    def __init__(self, ticket_context: dict[str, Any] | None = None) -> None:
        self.get_calls = 0
        self.submitted_drafts: list[dict[str, Any]] = []
        self._ticket_context = ticket_context

    async def get_ticket_context(self, tenant_id: int, ticket_id: int) -> dict[str, Any]:
        self.get_calls += 1
        if self._ticket_context is not None:
            return self._ticket_context
        return {
            "ticketId": ticket_id,
            "tenantId": tenant_id,
            "ticketNo": f"YF-TKT-TEST-{ticket_id}",
            "title": "Mesh 网关 ERR_YUNFAN_QUANTUM_7741 排查",
            "description": "出现 ERR_YUNFAN_QUANTUM_7741，联系手机 13811223344",
            "category": "API_INTEGRATION",
            "status": "CLOSED",
            "ownerMode": "HUMAN",
            "slaBreached": False,
            "csatScore": 5,
            "recentMessages": [
                {
                    "senderType": "CUSTOMER",
                    "visibility": "PUBLIC",
                    "content": "请问 ERR_YUNFAN_QUANTUM_7741 怎么解决？订单 YF-ORD-20260401-001",
                },
                {
                    "senderType": "AGENT",
                    "visibility": "PUBLIC",
                    "content": "您好，ERR_YUNFAN_QUANTUM_7741 是量子代理心跳超时导致，请在控制台开启双活心跳检测并将超时阈值调整至 15 秒后重启节点即可恢复。",
                },
            ],
        }

    async def submit_faq_draft(
        self,
        tenant_id: int,
        source_ticket_id: int,
        title: str,
        category: str,
        question: str,
        answer: str,
        similarity_score: float,
        status: str,
    ) -> dict[str, Any]:
        record = {
            "tenantId": tenant_id,
            "sourceTicketId": source_ticket_id,
            "title": title,
            "category": category,
            "question": question,
            "answer": answer,
            "similarityScore": similarity_score,
            "status": status,
        }
        self.submitted_drafts.append(record)
        return {"id": 9999, **record}


def _pick_existing_yunfan_ticket_id() -> int:
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT id FROM tkt_ticket WHERE tenant_id = 1 ORDER BY id ASC LIMIT 1")
            row = cur.fetchone()
            assert row is not None, "Expected at least one seeded Yunfan ticket"
            return int(row["id"])


def _cleanup_qa_and_traces(ticket_id: int, trace_id: str | None = None) -> None:
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute("DELETE FROM ai_qa_audit WHERE ticket_id = %s", (ticket_id,))
            if trace_id:
                cur.execute("DELETE FROM ai_trace_spans WHERE trace_id = %s", (trace_id,))
            else:
                cur.execute(
                    "DELETE FROM ai_trace_spans WHERE ticket_id = %s AND graph_name = 'post_close'",
                    (ticket_id,),
                )
        conn.commit()


@pytest.mark.asyncio
async def test_post_close_normal_qa_and_pii_sanitized_new_faq():
    await sync_kb_documents(tenant_id=1)
    ticket_id = _pick_existing_yunfan_ticket_id()
    stub_java = RecordingJavaClient()
    trace_id = None

    ctx = {
        "ticketId": ticket_id,
        "tenantId": 1,
        "ticketNo": "YF-TKT-PHASE5-NEW",
        "title": "专有集群 ERR_YUNFAN_ORBIT_8821 同步失败排查",
        "description": "我司在部署专有集群时遇到 ERR_YUNFAN_ORBIT_8821，联系电话 13899887766，订单号 YF-ORD-20260401-001，邮箱 ops@acme-tech.cn",
        "category": "API_INTEGRATION",
        "status": "CLOSED",
        "ownerMode": "HUMAN",
        "slaBreached": False,
        "csatScore": 5,
        "recentMessages": [
            {
                "senderType": "CUSTOMER",
                "visibility": "PUBLIC",
                "content": "遇到 ERR_YUNFAN_ORBIT_8821 报错，手机号 13899887766，订单 YF-ORD-20260401-001，麻烦协助排查。",
            },
            {
                "senderType": "AGENT",
                "visibility": "PUBLIC",
                "content": "您好，ERR_YUNFAN_ORBIT_8821 是专有集群时钟偏移超过 30 秒触发的鉴权保护。请执行 chronyc makestep 校准 NTP 时钟并重载轨道网关证书后即可恢复正常。",
            },
        ],
    }

    try:
        res = await run_post_close(
            tenant_id=1,
            ticket_id=ticket_id,
            ticket_context=ctx,
            client=stub_java,  # type: ignore[arg-type]
            enable_java_callback=True,
        )
        trace_id = res["traceId"]
        audit = res["qaAudit"]
        assert audit is not None
        assert audit["red_flag"] is False
        assert audit["overall_score"] >= 80.0
        assert 0 <= audit["accuracy_score"] <= 100
        assert 0 <= audit["politeness_score"] <= 100
        assert 0 <= audit["compliance_score"] <= 100
        assert 0 <= audit["resolution_score"] <= 100

        # Verify persisted in ai_qa_audit
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("SELECT overall_score, red_flag FROM ai_qa_audit WHERE ticket_id = %s", (ticket_id,))
                row = cur.fetchone()
                assert row is not None
                assert row["red_flag"] is False
                assert float(row["overall_score"]) >= 80.0

        # Verify FAQ draft extracted, PII & order number redacted, and sent via HMAC callback
        draft = res["faqDraft"]
        assert draft is not None
        assert draft["status"] == "PENDING_REVIEW"
        assert draft["similarityScore"] <= 0.90
        assert len(stub_java.submitted_drafts) == 1
        submitted = stub_java.submitted_drafts[0]
        combined_faq = f"{submitted['title']}\n{submitted['question']}\n{submitted['answer']}"
        assert "13899887766" not in combined_faq
        assert "YF-ORD-20260401-001" not in combined_faq
        assert "ops@acme-tech.cn" not in combined_faq
    finally:
        _cleanup_qa_and_traces(ticket_id, trace_id)


@pytest.mark.asyncio
async def test_post_close_pgvector_semantic_dedup_marks_duplicate_skipped():
    await sync_kb_documents(tenant_id=1)
    ticket_id = _pick_existing_yunfan_ticket_id()
    stub_java = RecordingJavaClient()
    trace_id = None

    # Fetch an existing published Yunfan KB chunk (YF-API-001) to simulate near-duplicate FAQ
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT d.doc_code, d.title, d.category, d.tags_json::text AS tags_json, c.content AS chunk_content
                FROM kb_document d
                JOIN ai_kb_chunks c ON c.doc_id = d.id AND c.chunk_index = 0
                WHERE d.tenant_id = 1 AND d.doc_code = 'YF-API-001' AND d.status = 'PUBLISHED'
                LIMIT 1
                """
            )
            kb_doc = cur.fetchone()
            assert kb_doc is not None, "Expected seeded YF-API-001 document chunk"

    ctx = {
        "ticketId": ticket_id,
        "tenantId": 1,
        "ticketNo": "YF-TKT-PHASE5-DUP",
        "title": f"{kb_doc['doc_code']} {kb_doc['title']}",
        "description": f"{kb_doc['tags_json']} {kb_doc['title']}",
        "category": kb_doc["category"],
        "status": "CLOSED",
        "ownerMode": "HUMAN",
        "slaBreached": False,
        "csatScore": 5,
        "recentMessages": [
            {
                "senderType": "CUSTOMER",
                "visibility": "PUBLIC",
                "content": f"{kb_doc['doc_code']} {kb_doc['title']} {kb_doc['tags_json']}",
            },
            {
                "senderType": "AGENT",
                "visibility": "PUBLIC",
                "content": kb_doc["chunk_content"],
            },
        ],
    }

    try:
        res = await run_post_close(
            tenant_id=1,
            ticket_id=ticket_id,
            ticket_context=ctx,
            client=stub_java,  # type: ignore[arg-type]
            enable_java_callback=True,
        )
        trace_id = res["traceId"]
        draft = res["faqDraft"]
        assert draft is not None
        assert draft["similarityScore"] > 0.90
        assert draft["status"] == "DUPLICATE_SKIPPED"
        assert len(stub_java.submitted_drafts) == 1
        assert stub_java.submitted_drafts[0]["status"] == "DUPLICATE_SKIPPED"
    finally:
        _cleanup_qa_and_traces(ticket_id, trace_id)


@pytest.mark.asyncio
async def test_post_close_red_flag_alert_blocks_faq_extraction():
    ticket_id = _pick_existing_yunfan_ticket_id()
    stub_java = RecordingJavaClient()
    trace_id = None

    ctx = {
        "ticketId": ticket_id,
        "tenantId": 1,
        "ticketNo": "YF-TKT-PHASE5-RED",
        "title": "API 报错咨询",
        "description": "调用接口一直失败怎么处理？",
        "category": "API_INTEGRATION",
        "status": "CLOSED",
        "ownerMode": "HUMAN",
        "slaBreached": False,
        "csatScore": 1,
        "recentMessages": [
            {
                "senderType": "CUSTOMER",
                "visibility": "PUBLIC",
                "content": "请问接口为什么 401？",
            },
            {
                "senderType": "AGENT",
                "visibility": "PUBLIC",
                "content": "自己看文档，不关我事！这是你的手机号 13900112233 和密钥 sk-live-9988776655，别再来烦我。",
            },
        ],
    }

    try:
        res = await run_post_close(
            tenant_id=1,
            ticket_id=ticket_id,
            ticket_context=ctx,
            client=stub_java,  # type: ignore[arg-type]
            enable_java_callback=True,
        )
        trace_id = res["traceId"]
        audit = res["qaAudit"]
        assert audit is not None
        assert audit["red_flag"] is True
        assert audit["red_flag_reason"]
        assert audit["politeness_score"] <= 30
        assert audit["compliance_score"] <= 30
        assert res["faqDraft"] is None
        assert len(stub_java.submitted_drafts) == 0
    finally:
        _cleanup_qa_and_traces(ticket_id, trace_id)


@pytest.mark.asyncio
async def test_stream_consumer_ticket_closed_is_idempotent():
    await sync_kb_documents(tenant_id=1)
    ticket_id = _pick_existing_yunfan_ticket_id()
    settings = get_settings()
    redis_client = aioredis.from_url(settings.redis_url, decode_responses=True)
    stub_java = RecordingJavaClient()
    consumer = TicketStreamConsumer(redis_client=redis_client, client=stub_java)  # type: ignore[arg-type]

    event_id = f"test-closed-dedup-{uuid.uuid4().hex}"
    fields = {
        "event_id": event_id,
        "tenant_id": "1",
        "aggregate_type": "TICKET",
        "aggregate_id": str(ticket_id),
        "event_type": "TICKET_CLOSED",
        "payload_json": '{"fromStatus":"RESOLVED","toStatus":"CLOSED"}',
    }
    try:
        first = await consumer.process_event(fields)
        second = await consumer.process_event(fields)
        assert first is True
        assert second is False
        assert stub_java.get_calls == 1
        assert len(stub_java.submitted_drafts) == 1
    finally:
        await redis_client.delete(f"deskpilot:ai:processed:{event_id}")
        await redis_client.aclose()
        _cleanup_qa_and_traces(ticket_id)


@pytest.mark.asyncio
async def test_auto_and_manual_qa_share_one_claim_and_recover_after_failure():
    ticket_id = _pick_existing_yunfan_ticket_id()
    entered, release = asyncio.Event(), asyncio.Event()
    run_id = uuid.uuid4()

    class BrokenCallback(RecordingJavaClient):
        async def get_ticket_context(self, tenant_id, ticket_id):
            entered.set()
            await release.wait()
            return await super().get_ticket_context(tenant_id, ticket_id)

        async def submit_faq_draft(self, **kwargs):
            raise RuntimeError("FAQ unavailable")

    _cleanup_qa_and_traces(ticket_id)
    task = asyncio.create_task(run_post_close(1, ticket_id, client=BrokenCallback(), source="AUTO", run_id=run_id))
    try:
        await asyncio.wait_for(entered.wait(), 5)
        with pytest.raises(QaAlreadyRunning):
            await run_post_close(1, ticket_id, client=RecordingJavaClient())
        release.set()
        with pytest.raises(RuntimeError, match="FAQ unavailable"):
            await task
        with db.connection() as conn:
            assert conn.execute("SELECT status FROM ai_qa_run WHERE run_id=%s", (run_id,)).fetchone()["status"] == "FAILED"
            assert not conn.execute("SELECT 1 FROM ai_qa_audit WHERE ticket_id=%s", (ticket_id,)).fetchone()
        result = await run_post_close(1, ticket_id, client=RecordingJavaClient())
        assert result["qaAudit"]["overall_score"] > 0
    finally:
        release.set()
        await asyncio.gather(task, return_exceptions=True)
        _cleanup_qa_and_traces(ticket_id)
