import asyncio
import logging
from uuid import UUID
from typing import Any

import redis.asyncio as aioredis
from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, Field, model_validator

from app.config import get_settings
from app.db.pg_pool import db
from app.graphs.copilot_stream import stream_copilot_draft
from app.graphs.hitl_tool_graph import resume_hitl_tool_workflow, start_hitl_tool_workflow
from app.graphs.l1_triage_graph import run_l1_triage
from app.graphs.post_close_graph import QaAlreadyRunning, run_post_close
from app.rag.indexer import sync_kb_documents
from app.rag.retriever import hybrid_search
from app.security.hmac_auth import InternalHmacAuth

logger = logging.getLogger("deskpilot.routes")
router = APIRouter()


class KbSyncRequest(BaseModel):
    tenant_id: int | None = None
    tenantId: int | None = None
    doc_id: int | None = None
    docId: int | None = None


class PostCloseRunRequest(BaseModel):
    runId: UUID | None = None
    tenantId: int
    ticketId: int


class RagSearchRequest(BaseModel):
    tenant_id: int
    query: str = Field(..., min_length=1, max_length=4000)
    top_k: int = Field(default=5, ge=1, le=20)


class TriageRunRequest(BaseModel):
    tenant_id: int
    ticket_id: int
    expected_epoch: int = 1
    expected_msg_seq: int | None = None
    query: str = Field(..., min_length=1, max_length=8000)
    category: str = Field(default="", max_length=128)
    callback_java: bool = False

    @model_validator(mode="after")
    def require_callback_sequence(self):
        if self.callback_java and self.expected_msg_seq is None:
            raise ValueError("expected_msg_seq is required for Java callbacks")
        return self


class HitlStartRequest(BaseModel):
    tenantId: int
    ticketId: int
    expectedEpoch: int = 1
    toolName: str = Field(..., min_length=1)
    args: dict[str, Any] = Field(default_factory=dict)
    expectedMsgSeq: int | None = None
    summary: str = Field(default="", max_length=2000)
    threadId: str | None = None
    idempotencyKey: str | None = None
    callbackJava: bool = True

    @model_validator(mode="after")
    def require_callback_sequence(self):
        if self.callbackJava and self.expectedMsgSeq is None:
            raise ValueError("expectedMsgSeq is required for Java callbacks")
        return self


class HitlResumeRequest(BaseModel):
    tenantId: int
    threadId: str = Field(..., min_length=1)
    approvalRequestId: int
    decision: str = Field(..., min_length=1)
    approvalToken: str | None = None
    comment: str = Field(default="", max_length=2000)


class CopilotDraftStreamRequest(BaseModel):
    tenantId: int
    ticketId: int
    ticketNo: str = ""
    title: str = Field(default="", max_length=500)
    description: str = Field(default="", max_length=8000)
    category: str = ""
    priority: str = "P2"
    agentHint: str = Field(default="", max_length=2000)
    recentMessages: list[dict[str, Any]] = Field(default_factory=list, max_length=50)


_nonce_redis_client: aioredis.Redis | None = None
_nonce_redis_loop: object | None = None


def _get_nonce_redis() -> aioredis.Redis:
    import asyncio as _asyncio

    global _nonce_redis_client, _nonce_redis_loop
    try:
        current_loop = _asyncio.get_running_loop()
    except RuntimeError:
        current_loop = None

    if _nonce_redis_client is None or _nonce_redis_loop is not current_loop:
        settings = get_settings()
        _nonce_redis_client = aioredis.from_url(settings.redis_url, decode_responses=True)
        _nonce_redis_loop = current_loop
    return _nonce_redis_client


async def verify_internal_hmac(request: Request) -> int:
    sig = request.headers.get("X-Internal-Signature")
    ts = request.headers.get("X-Internal-Timestamp")
    tid = request.headers.get("X-Tenant-Id")
    nonce = request.headers.get("X-Internal-Nonce")
    if not sig or not ts or not tid or not nonce or not nonce.strip():
        raise HTTPException(status_code=401, detail="Missing internal HMAC headers")
    try:
        ts_int = int(ts)
        tid_int = int(tid)
    except ValueError as ex:
        raise HTTPException(status_code=401, detail="Malformed internal HMAC headers") from ex
    nonce_clean = nonce.strip()
    try:
        body = (await request.body()).decode("utf-8")
    except UnicodeDecodeError as ex:
        raise HTTPException(status_code=400, detail="Request body must be valid UTF-8") from ex
    path_with_query = request.url.path
    if request.url.query:
        path_with_query = f"{request.url.path}?{request.url.query}"
    settings = get_settings()
    auth = InternalHmacAuth(settings.internal_hmac_secret, settings.internal_hmac_allowed_skew_seconds)
    if not auth.verify(ts_int, request.method, path_with_query, tid, body, sig, nonce=nonce_clean):
        raise HTTPException(status_code=401, detail="Invalid internal HMAC signature")

    try:
        accepted = await _get_nonce_redis().set(
            f"deskpilot:hmac:nonce:{nonce_clean}",
            "1",
            nx=True,
            ex=max(60, int(settings.internal_hmac_allowed_skew_seconds) * 2 + 30),
        )
        if not accepted:
            raise HTTPException(status_code=401, detail="Replayed internal HMAC nonce")
    except HTTPException:
        raise
    except Exception as ex:
        logger.error("Internal replay-protection store unavailable: %s", ex)
        raise HTTPException(status_code=503, detail="Internal replay-protection store unavailable") from ex

    return tid_int


def _check_postgres() -> None:
    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT 1")


@router.get("/health")
async def health(request: Request) -> dict[str, Any]:
    """轻量存活探针（Liveness）：不做全表 COUNT，仅返回进程存活与轻量 DB 连通性。"""
    settings = get_settings()
    pg_ok = False
    try:
        await asyncio.to_thread(_check_postgres)
        pg_ok = True
    except Exception:
        pg_ok = False

    index_status = getattr(request.app.state, "index_sync_status", {"status": "UNKNOWN"})
    return {
        "service": "deskpilot-ai-engine",
        "status": "UP" if pg_ok else "DEGRADED",
        "postgres": "UP" if pg_ok else "DOWN",
        "mock_mode": settings.llm_mock_mode,
        "worker_enabled": settings.enable_stream_worker,
        "index_sync": index_status,
    }


@router.get("/ready")
async def ready(request: Request):
    """就绪探针（Readiness）：区分数据库、消费组/后台任务与索引状态，不可用时返回 HTTP 503。"""
    settings = get_settings()
    pg_ok = False
    try:
        await asyncio.to_thread(_check_postgres)
        pg_ok = True
    except Exception:
        pg_ok = False

    worker_status = "DISABLED_OK"
    worker_ready = True
    worker_metrics: dict[str, Any] = {}

    if settings.enable_stream_worker:
        consumer = getattr(request.app.state, "stream_consumer", None)
        worker_task = getattr(request.app.state, "worker_task", None)
        if worker_task is not None and worker_task.done() and not worker_task.cancelled():
            worker_status = "CRASHED"
            worker_ready = False
        elif consumer is not None:
            worker_metrics = await consumer.get_health_snapshot()
            if worker_metrics.get("redis_ok") and worker_metrics.get("group_ready"):
                worker_status = "READY"
                worker_ready = True
            else:
                worker_status = "CONNECTING"
                worker_ready = False
        else:
            worker_status = "NOT_STARTED"
            worker_ready = False

    index_status = getattr(request.app.state, "index_sync_status", {"status": "UNKNOWN"})
    is_ready = pg_ok and worker_ready
    body = {
        "service": "deskpilot-ai-engine",
        "status": "READY" if is_ready else "NOT_READY",
        "postgres": "UP" if pg_ok else "DOWN",
        "worker": worker_status,
        "worker_enabled": settings.enable_stream_worker,
        "index_sync": index_status,
        "metrics": worker_metrics,
        "mock_mode": settings.llm_mock_mode,
    }
    return JSONResponse(status_code=200 if is_ready else 503, content=body)


@router.post("/internal/v1/kb/sync")
async def kb_sync(
    payload: KbSyncRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    tid = payload.tenant_id if payload.tenant_id is not None else payload.tenantId
    did = payload.doc_id if payload.doc_id is not None else payload.docId
    if verified_tenant_id < 0:
        raise HTTPException(status_code=403, detail="Invalid tenant header")
    if verified_tenant_id > 0:
        if tid is not None and tid != verified_tenant_id:
            raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
        tid = verified_tenant_id
    else:
        if tid is not None and tid != 0:
            raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
        tid = None
    return await sync_kb_documents(tenant_id=tid, doc_id=did)


@router.post("/internal/v1/post-close/run")
async def post_close_run(
    payload: PostCloseRunRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    if payload.tenantId != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    try:
        return await run_post_close(
            run_id=payload.runId,
            tenant_id=verified_tenant_id,
            ticket_id=payload.ticketId,
            enable_java_callback=True,
        )
    except QaAlreadyRunning as ex:
        raise HTTPException(status_code=409, detail="QA running") from ex
    except ValueError as ex:
        raise HTTPException(status_code=404, detail=str(ex)) from ex


@router.post("/internal/v1/rag/search")
async def rag_search(
    payload: RagSearchRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    if payload.tenant_id != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    items = await hybrid_search(tenant_id=verified_tenant_id, query=payload.query, top_k=payload.top_k)
    return {"tenant_id": verified_tenant_id, "count": len(items), "items": items}


@router.post("/internal/v1/triage/run")
async def triage_run(
    payload: TriageRunRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    if payload.tenant_id != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    state = await run_l1_triage(
        tenant_id=verified_tenant_id,
        ticket_id=payload.ticket_id,
        expected_epoch=payload.expected_epoch,
        expected_msg_seq=payload.expected_msg_seq,
        raw_query=payload.query,
        category=payload.category,
        enable_java_callback=payload.callback_java,
    )
    return {
        "trace_id": state.get("trace_id"),
        "final_action": state.get("final_action"),
        "handoff_reason": state.get("handoff_reason"),
        "knowledge_gap": state.get("knowledge_gap"),
        "top_score": state.get("top_score"),
        "citations": state.get("citations", []),
        "draft_answer": state.get("draft_answer"),
        "thread_id": state.get("thread_id"),
        "approval_request_id": state.get("approval_request_id"),
        "java_result": state.get("java_result"),
    }


@router.post("/internal/v1/hitl/start")
async def hitl_start(
    payload: HitlStartRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    if payload.tenantId != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    return await start_hitl_tool_workflow(
        tenant_id=verified_tenant_id,
        ticket_id=payload.ticketId,
        expected_epoch=payload.expectedEpoch,
        expected_msg_seq=payload.expectedMsgSeq,
        tool_name=payload.toolName,
        tool_args=payload.args,
        summary=payload.summary,
        thread_id=payload.threadId,
        idempotency_key=payload.idempotencyKey,
        enable_java_callback=payload.callbackJava,
    )


@router.post("/internal/v1/hitl/resume")
async def hitl_resume(
    payload: HitlResumeRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> dict[str, Any]:
    if payload.tenantId != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    try:
        return await resume_hitl_tool_workflow(
            tenant_id=verified_tenant_id,
            thread_id=payload.threadId,
            approval_request_id=payload.approvalRequestId,
            decision=payload.decision,
            approval_token=payload.approvalToken,
            comment=payload.comment,
            enable_java_callback=True,
        )
    except LookupError as ex:
        raise HTTPException(status_code=404, detail=str(ex)) from ex
    except PermissionError as ex:
        raise HTTPException(status_code=403, detail=str(ex)) from ex


@router.post("/internal/v1/copilot/draft/stream")
async def copilot_draft_stream(
    payload: CopilotDraftStreamRequest,
    verified_tenant_id: int = Depends(verify_internal_hmac),
) -> StreamingResponse:
    if payload.tenantId != verified_tenant_id:
        raise HTTPException(status_code=403, detail="Tenant mismatch between header and payload")
    generator = stream_copilot_draft(
        tenant_id=verified_tenant_id,
        ticket_id=payload.ticketId,
        title=payload.title,
        description=payload.description,
        category=payload.category,
        recent_messages=payload.recentMessages,
        agent_hint=payload.agentHint,
    )
    return StreamingResponse(
        generator,
        media_type="text/event-stream; charset=utf-8",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
        },
    )
