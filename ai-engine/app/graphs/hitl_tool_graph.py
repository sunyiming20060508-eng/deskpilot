import asyncio
import hashlib
import inspect
import json
import logging
import threading
import time
import uuid
from typing import Any, TypedDict

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt

from app.clients.java_client import JavaInternalClient, java_client
from app.db.checkpointer import checkpointer_manager
from app.db.pg_pool import db

logger = logging.getLogger(__name__)
_thread_ctx = threading.local()
_compiled_default_cache: dict[tuple[int, int, bool], Any] = {}


class HitlToolState(TypedDict, total=False):
    trace_id: str
    tenant_id: int
    ticket_id: int
    expected_epoch: int
    expected_msg_seq: int | None
    thread_id: str
    tool_name: str
    tool_args: dict[str, Any]
    missing_fields: list[str]
    idempotency_key: str
    summary: str
    approval_request_id: int | None
    approval_status: str
    approval_error: str | None
    decision: str | None
    approval_token: str | None
    review_comment: str
    tool_result: dict[str, Any]
    reply_content: str
    java_reply_result: dict[str, Any]
    final_status: str  # WAITING_APPROVAL | EXECUTED | REJECTED | INVALID_ARGS | FAILED


def _run_maybe_async(fn, *args, **kwargs):
    res = fn(*args, **kwargs)
    if inspect.isawaitable(res):
        loop: asyncio.AbstractEventLoop | None = getattr(_thread_ctx, "main_loop", None)
        if loop is not None and loop.is_running() and not loop.is_closed():
            return asyncio.run_coroutine_threadsafe(res, loop).result(timeout=30.0)
        return asyncio.run(res)
    return res


def _invoke_in_worker_thread(loop: asyncio.AbstractEventLoop | None, fn, *args):
    _thread_ctx.main_loop = loop
    try:
        return fn(*args)
    finally:
        _thread_ctx.main_loop = None


def _record_hitl_trace(
    tenant_id: int,
    ticket_id: int | None,
    trace_id: str,
    span_name: str,
    status: str,
    latency_ms: int,
    metadata: dict[str, Any] | None = None,
) -> None:
    try:
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO ai_trace_spans (
                        tenant_id, ticket_id, trace_id, span_name, graph_name, status,
                        latency_ms, input_tokens, output_tokens, metadata_json, created_at
                    ) VALUES (%s, %s, %s, %s, 'hitl_tool', %s, %s, 0, 0, %s::jsonb, NOW())
                    """,
                    (
                        tenant_id,
                        ticket_id,
                        trace_id,
                        span_name,
                        status,
                        max(0, int(latency_ms)),
                        json.dumps(metadata or {}, ensure_ascii=False),
                    ),
                )
            conn.commit()
    except Exception:
        pass


def _format_l2_execution_reply(tool_name: str, result_wrapper: dict[str, Any]) -> str:
    res = result_wrapper.get("result") or {}
    idempotent_hit = bool(result_wrapper.get("idempotentHit"))
    suffix = "（幂等防重命中，未重复扣款/操作）" if idempotent_hit else ""

    if tool_name == "refund_order":
        order_no = res.get("orderNo", "")
        this_cents = int(res.get("refundedThisTimeCents", 0))
        total_refunded = int(res.get("refundAmountCents", 0))
        order_status = res.get("orderStatus", "")
        return (
            f"您的退款申请已获主管批准并自动执行完成{suffix}：\n"
            f"- 订单号：{order_no}\n"
            f"- 本次退款金额：{this_cents / 100:.2f} 元（{this_cents} 分）\n"
            f"- 累计已退金额：{total_refunded / 100:.2f} 元\n"
            f"- 订单当前状态：{order_status}\n"
            f"款项将在 1-3 个工作日内按原支付渠道退回，请注意查收。"
        )
    if tool_name == "reset_api_key":
        app_id = res.get("appId", "")
        key_ver = res.get("keyVersion", "")
        masked = res.get("apiKeyMasked", "")
        return (
            f"您的 API Key 重置申请已获主管批准并执行完成{suffix}：\n"
            f"- 应用 ID：{app_id}\n"
            f"- 新密钥版本：v{key_ver}\n"
            f"- 新密钥脱敏指纹：{masked}\n"
            f"请尽快在控制台获取完整密钥并更新业务端配置，旧密钥已失效。"
        )
    if tool_name == "upgrade_api_quota":
        app_id = res.get("appId", "")
        daily_limit = res.get("dailyLimit", "")
        qps_limit = res.get("qpsLimit", "")
        return (
            f"您的 API 配额扩容申请已获主管批准并生效{suffix}：\n"
            f"- 应用 ID：{app_id}\n"
            f"- 最新 QPS 限额：{qps_limit}\n"
            f"- 最新日调用限额：{daily_limit}\n"
            f"扩容配额已即时生效，请观察网关 429 恢复情况。"
        )
    return f"您的高危业务操作（{tool_name}）已获主管批准并执行完成{suffix}。"


def build_hitl_tool_graph(
    checkpointer: BaseCheckpointSaver | None = None,
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
):
    callback_client = client or java_client
    saver = checkpointer or checkpointer_manager.get_saver()

    def can_reply(state: HitlToolState) -> bool:
        if not enable_java_callback or not state.get("ticket_id"):
            return False
        if state.get("expected_msg_seq") is None:
            logger.warning("Skipping HITL public reply for ticket %s without expected_msg_seq", state["ticket_id"])
            return False
        return True

    def create_approval_node(state: HitlToolState) -> HitlToolState:
        t0 = time.perf_counter()
        missing = state.get("missing_fields") or []
        tool_name = state.get("tool_name", "")
        tool_args = state.get("tool_args") or {}

        if missing:
            msg = (
                f"您正在申请高危业务操作（{tool_name}），但缺少必要参数：{', '.join(missing)}。"
                f"请补充完整单号/应用 ID 与具体数额后重新提交，或回复「转人工」由坐席协助处理。"
            )
            reply_res: dict[str, Any] = {"skipped": True}
            if can_reply(state):
                reply_res = _run_maybe_async(
                    callback_client.post_ai_reply,
                    tenant_id=state["tenant_id"],
                    ticket_id=int(state["ticket_id"]),
                    expected_epoch=int(state.get("expected_epoch", 1)),
                    expected_msg_seq=state.get("expected_msg_seq"),
                    content=msg,
                    citations=[],
                    trace_id=state["trace_id"],
                )
            _record_hitl_trace(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "create_approval",
                "INVALID_ARGS",
                int((time.perf_counter() - t0) * 1000),
                metadata={"toolName": tool_name, "missingFields": missing},
            )
            return {
                "approval_error": f"缺少参数: {', '.join(missing)}",
                "reply_content": msg,
                "java_reply_result": reply_res,
                "final_status": "INVALID_ARGS",
            }

        try:
            created = _run_maybe_async(
                callback_client.create_approval,
                tenant_id=state["tenant_id"],
                ticket_id=int(state["ticket_id"]),
                thread_id=state["thread_id"],
                tool_name=tool_name,
                args=tool_args,
                idempotency_key=state["idempotency_key"],
                summary=state.get("summary", ""),
            )
            approval_id = int(created["id"])
            _record_hitl_trace(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "create_approval",
                "OK",
                int((time.perf_counter() - t0) * 1000),
                metadata={
                    "approvalRequestId": approval_id,
                    "toolName": tool_name,
                    "threadId": state["thread_id"],
                    "idempotencyKey": state["idempotency_key"],
                },
            )
            return {
                "approval_request_id": approval_id,
                "approval_status": str(created.get("status", "PENDING")),
                "approval_error": None,
                "final_status": "WAITING_APPROVAL",
            }
        except Exception as ex:
            err_text = str(ex)
            msg = f"当前操作申请未通过前置安全校验：{err_text}。请核对订单/应用归属与申请额度后重试，或回复「转人工」寻求协助。"
            reply_res = {"skipped": True}
            if can_reply(state):
                try:
                    reply_res = _run_maybe_async(
                        callback_client.post_ai_reply,
                        tenant_id=state["tenant_id"],
                        ticket_id=int(state["ticket_id"]),
                        expected_epoch=int(state.get("expected_epoch", 1)),
                        expected_msg_seq=state.get("expected_msg_seq"),
                        content=msg,
                        citations=[],
                        trace_id=state["trace_id"],
                    )
                except Exception:
                    pass
            _record_hitl_trace(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "create_approval",
                "REJECTED",
                int((time.perf_counter() - t0) * 1000),
                metadata={"toolName": tool_name, "error": err_text},
            )
            return {
                "approval_error": err_text,
                "reply_content": msg,
                "java_reply_result": reply_res,
                "final_status": "INVALID_ARGS",
            }

    def route_after_create_approval(state: HitlToolState) -> str:
        if state.get("approval_error") or not state.get("approval_request_id"):
            return END
        return "approval_interrupt"

    def approval_interrupt_node(state: HitlToolState) -> HitlToolState:
        # Native LangGraph interrupt: persists full checkpoint to PostgreSQL and suspends execution
        resume_payload = interrupt(
            {
                "type": "HITL_TOOL_APPROVAL",
                "tenant_id": state["tenant_id"],
                "ticket_id": state["ticket_id"],
                "thread_id": state["thread_id"],
                "approval_request_id": state["approval_request_id"],
                "tool_name": state["tool_name"],
                "tool_args": state.get("tool_args", {}),
                "idempotency_key": state["idempotency_key"],
            }
        )
        decision = "REJECTED"
        approval_token = None
        comment = ""
        if isinstance(resume_payload, dict):
            decision = str(resume_payload.get("decision", "REJECTED")).upper()
            approval_token = resume_payload.get("approvalToken") or resume_payload.get("approval_token")
            comment = str(resume_payload.get("comment") or "")
        return {
            "decision": decision,
            "approval_token": approval_token,
            "review_comment": comment,
        }

    def resume_action_node(state: HitlToolState) -> HitlToolState:
        t0 = time.perf_counter()
        decision = (state.get("decision") or "REJECTED").upper()
        tool_name = state.get("tool_name", "")
        comment = state.get("review_comment") or ""

        if decision == "APPROVED":
            exec_res = _run_maybe_async(
                callback_client.execute_tool,
                tenant_id=state["tenant_id"],
                ticket_id=int(state["ticket_id"]),
                tool_name=tool_name,
                args=state.get("tool_args", {}),
                approval_request_id=int(state["approval_request_id"]),
                approval_token=state.get("approval_token"),
                idempotency_key=state["idempotency_key"],
            )
            reply_text = _format_l2_execution_reply(tool_name, exec_res)
            reply_res: dict[str, Any] = {"skipped": True}
            if not exec_res.get("notificationHandledByJava") and can_reply(state):
                reply_res = _run_maybe_async(
                    callback_client.post_ai_reply,
                    tenant_id=state["tenant_id"],
                    ticket_id=int(state["ticket_id"]),
                    expected_epoch=int(state.get("expected_epoch", 1)),
                    expected_msg_seq=state.get("expected_msg_seq"),
                    content=reply_text,
                    citations=[],
                    trace_id=state["trace_id"],
                )
            _record_hitl_trace(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "resume_execute",
                "OK",
                int((time.perf_counter() - t0) * 1000),
                metadata={
                    "approvalRequestId": state.get("approval_request_id"),
                    "toolName": tool_name,
                    "idempotentHit": bool(exec_res.get("idempotentHit")),
                },
            )
            return {
                "approval_status": "EXECUTED",
                "tool_result": exec_res,
                "reply_content": reply_text,
                "java_reply_result": reply_res,
                "final_status": "EXECUTED",
            }

        # REJECTED branch: strictly NEVER call execute_tool.
        # Customer-facing rejection message is written transactionally by Java ApprovalWorkflowService (A07),
        # so Python resume only closes out the checkpoint and records trace without duplicating messages.
        _record_hitl_trace(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "resume_rejected",
            "REJECTED",
            int((time.perf_counter() - t0) * 1000),
            metadata={
                "approvalRequestId": state.get("approval_request_id"),
                "toolName": tool_name,
                "comment": comment,
                "customerNotifiedBy": "JAVA_REJECT_TX",
            },
        )
        return {
            "approval_status": "REJECTED",
            "tool_result": {},
            "reply_content": "",
            "java_reply_result": {"skipped": True, "reason": "HANDLED_BY_JAVA_REJECT_TX"},
            "final_status": "REJECTED",
        }

    graph = StateGraph(HitlToolState)
    graph.add_node("create_approval", create_approval_node)
    graph.add_node("approval_interrupt", approval_interrupt_node)
    graph.add_node("resume_action", resume_action_node)

    graph.add_edge(START, "create_approval")
    graph.add_conditional_edges(
        "create_approval",
        route_after_create_approval,
        {"approval_interrupt": "approval_interrupt", END: END},
    )
    graph.add_edge("approval_interrupt", "resume_action")
    graph.add_edge("resume_action", END)

    use_default_cache = checkpointer is None and client is None
    cache_key = (id(saver), id(callback_client), bool(enable_java_callback))
    if use_default_cache and cache_key in _compiled_default_cache:
        return _compiled_default_cache[cache_key]

    compiled_graph = graph.compile(checkpointer=saver)
    if use_default_cache:
        _compiled_default_cache[cache_key] = compiled_graph
    return compiled_graph


def make_deterministic_idempotency_key(
    tenant_id: int,
    ticket_id: int,
    tool_name: str,
    tool_args: dict[str, Any],
) -> str:
    canonical = json.dumps(tool_args or {}, sort_keys=True, ensure_ascii=False)
    digest = hashlib.sha256(f"{tenant_id}:{ticket_id}:{tool_name}:{canonical}".encode("utf-8")).hexdigest()[:16]
    return f"idem-t{tenant_id}-tk{ticket_id}-{tool_name}-{digest}"


async def start_hitl_tool_workflow(
    tenant_id: int,
    ticket_id: int,
    expected_epoch: int,
    tool_name: str,
    tool_args: dict[str, Any],
    summary: str = "",
    missing_fields: list[str] | None = None,
    thread_id: str | None = None,
    idempotency_key: str | None = None,
    trace_id: str | None = None,
    checkpointer: BaseCheckpointSaver | None = None,
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
    expected_msg_seq: int | None = None,
) -> dict[str, Any]:
    idem = idempotency_key or make_deterministic_idempotency_key(tenant_id, ticket_id, tool_name, tool_args)
    tid = thread_id or f"hitl:{idem}"
    tr_id = trace_id or f"ht-{uuid.uuid4().hex[:16]}"
    main_loop = asyncio.get_running_loop()

    compiled = build_hitl_tool_graph(
        checkpointer=checkpointer,
        client=client,
        enable_java_callback=enable_java_callback,
    )
    initial: HitlToolState = {
        "trace_id": tr_id,
        "tenant_id": tenant_id,
        "ticket_id": ticket_id,
        "expected_epoch": expected_epoch,
        "expected_msg_seq": expected_msg_seq,
        "thread_id": tid,
        "tool_name": tool_name,
        "tool_args": tool_args or {},
        "missing_fields": missing_fields or [],
        "idempotency_key": idem,
        "summary": summary,
    }
    config = {"configurable": {"thread_id": tid}}
    result = await asyncio.to_thread(_invoke_in_worker_thread, main_loop, compiled.invoke, initial, config)
    interrupted = bool(result.get("__interrupt__"))

    return {
        "status": "WAITING_APPROVAL" if interrupted else result.get("final_status", "FAILED"),
        "interrupted": interrupted,
        "threadId": tid,
        "traceId": tr_id,
        "idempotencyKey": idem,
        "approvalRequestId": result.get("approval_request_id"),
        "approvalError": result.get("approval_error"),
        "replyContent": result.get("reply_content"),
    }


async def resume_hitl_tool_workflow(
    tenant_id: int,
    thread_id: str,
    approval_request_id: int,
    decision: str,
    approval_token: str | None = None,
    comment: str = "",
    checkpointer: BaseCheckpointSaver | None = None,
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
) -> dict[str, Any]:
    main_loop = asyncio.get_running_loop()
    compiled = build_hitl_tool_graph(
        checkpointer=checkpointer,
        client=client,
        enable_java_callback=enable_java_callback,
    )
    config = {"configurable": {"thread_id": thread_id}}
    cmd = Command(
        resume={
            "tenantId": tenant_id,
            "approvalRequestId": approval_request_id,
            "decision": decision.upper(),
            "approvalToken": approval_token,
            "comment": comment or "",
        }
    )

    def _check_and_resume():
        snapshot = compiled.get_state(config)
        if snapshot is None or not getattr(snapshot, "values", None):
            raise LookupError(f"HITL checkpoint not found for threadId={thread_id}")
        saved_tenant_id = snapshot.values.get("tenant_id")
        if saved_tenant_id is not None and int(saved_tenant_id) != int(tenant_id):
            raise PermissionError("Cross-tenant HITL checkpoint resume denied")
        return compiled.invoke(cmd, config)

    result = await asyncio.to_thread(_invoke_in_worker_thread, main_loop, _check_and_resume)
    return {
        "status": result.get("final_status", "RESUMED"),
        "threadId": thread_id,
        "approvalRequestId": result.get("approval_request_id") or approval_request_id,
        "decision": decision.upper(),
        "toolResult": result.get("tool_result", {}),
        "replyContent": result.get("reply_content", ""),
        "javaReplyResult": result.get("java_reply_result", {}),
    }
