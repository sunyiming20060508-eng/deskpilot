import json
import time
import uuid
from typing import Any

from langgraph.graph import END, START, StateGraph

from app.clients.java_client import JavaInternalClient, java_client
from app.config import get_settings
from app.db.pg_pool import db
from app.graphs.guardrails import (
    detect_handoff_intent,
    detect_prompt_injection,
    redact_pii,
    verify_citations_detailed,
)
from app.graphs.hitl_tool_graph import start_hitl_tool_workflow
from app.graphs.state import L1TriageState
from app.graphs.tool_planner import plan_tool_call
from app.llm.provider import llm_provider
from app.rag.retriever import hybrid_search


def record_trace_span(
    tenant_id: int,
    ticket_id: int | None,
    trace_id: str,
    span_name: str,
    status: str,
    latency_ms: int,
    input_tokens: int = 0,
    output_tokens: int = 0,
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
                    ) VALUES (%s, %s, %s, %s, 'l1_triage', %s, %s, %s, %s, %s::jsonb, NOW())
                    """,
                    (
                        tenant_id,
                        ticket_id,
                        trace_id,
                        span_name,
                        status,
                        max(0, int(latency_ms)),
                        max(0, int(input_tokens)),
                        max(0, int(output_tokens)),
                        json.dumps(metadata or {}, ensure_ascii=False),
                    ),
                )
            conn.commit()
    except Exception:
        # Trace persistence must never crash triage execution
        pass


def _load_tenant_skill_groups(tenant_id: int) -> list[dict[str, str]]:
    try:
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    SELECT group_code, name, COALESCE(description, '') AS description
                    FROM sys_skill_group
                    WHERE tenant_id = %s AND replacement_group_id IS NULL
                    ORDER BY tier ASC, id ASC
                    """,
                    (tenant_id,),
                )
                rows = cur.fetchall()
                return [
                    {
                        "groupCode": str(r["group_code"]),
                        "name": str(r["name"]),
                        "description": str(r["description"]),
                    }
                    for r in rows
                ]
    except Exception:
        return []


def _infer_intent_and_skill_group(
    tenant_id: int,
    category: str,
    text: str,
    skill_groups: list[dict[str, str]] | None = None,
) -> tuple[str, str]:
    lowered = (text or "").lower()
    groups = skill_groups if skill_groups else _load_tenant_skill_groups(tenant_id)
    group_codes = {g["groupCode"] for g in groups if g.get("groupCode")}

    # Keyword-to-intent inference (tenant-agnostic)
    intent = (category or "").strip().upper()
    if any(k in lowered for k in ["理赔", "丢件", "破损", "pod", "延误", "索赔"]):
        intent = "WAYBILL_CLAIMS"
    elif any(k in lowered for k in ["清关", "海关", "原产地", "查验", "ddp", "fba", "msds", "滞港"]):
        intent = "CUSTOMS_CLEARANCE"
    elif any(k in lowered for k in ["泄漏", "密钥", "渗透", "越权", "安全", "注入"]):
        intent = "SECURITY_COMPLIANCE"
    elif any(k in lowered for k in ["429", "502", "504", "webhook", "签名", "sdk", "回调", "超时", "openapi"]):
        intent = "API_INTEGRATION"
    elif any(k in lowered for k in ["qps", "配额", "限流", "套餐", "升级", "并发"]):
        intent = "QUOTA_SUBSCRIPTION"
    elif any(k in lowered for k in ["退款", "发票", "扣费", "账单", "续费", "补偿"]):
        intent = "BILLING_REFUND"
    elif any(k in lowered for k in ["sso", "saml", "mfa", "权限", "子账号", "登录", "oidc"]):
        intent = "ACCOUNT_AUTH"

    if not intent:
        intent = "GENERAL"

    # Match against tenant's actual skill groups dynamically
    intent_hints: dict[str, list[str]] = {
        "WAYBILL_CLAIMS": ["CLAIMS", "理赔", "赔付", "运单"],
        "CUSTOMS_CLEARANCE": ["CUSTOMS", "清关", "关务"],
        "SECURITY_COMPLIANCE": ["SEC", "安全", "合规"],
        "API_INTEGRATION": ["API", "TECH", "技术", "集成"],
        "QUOTA_SUBSCRIPTION": ["API", "TECH", "QUOTA", "配额"],
        "BILLING_REFUND": ["BILLING", "账单", "财务", "退款"],
        "ACCOUNT_AUTH": ["ACCOUNT", "账号", "权限"],
    }
    hints = intent_hints.get(intent, [intent])
    for g in groups:
        haystack = f"{g.get('groupCode', '')} {g.get('name', '')} {g.get('description', '')}".upper()
        if any(h.upper() in haystack for h in hints):
            return (intent, g["groupCode"])

    if groups:
        return (intent, groups[0]["groupCode"])

    # Ultimate fallback when DB is unavailable in unit tests
    if "XH_CLAIMS" in group_codes or "XH_CUSTOMS" in group_codes:
        return (intent, "XH_CLAIMS" if intent == "WAYBILL_CLAIMS" else "XH_CUSTOMS")
    return (intent, "DEFAULT_QUEUE")


def _format_l1_tool_reply(tool_name: str, result_wrapper: dict[str, Any]) -> str:
    res = result_wrapper.get("result") or {}
    if tool_name == "query_order":
        orders = res.get("orders") or []
        if not orders:
            return "已为您查询订单记录，当前账号下暂无匹配的订单信息。"
        lines = ["已通过安全工具网关查询到您的订单信息如下："]
        for idx, o in enumerate(orders[:5], start=1):
            amt = int(o.get("amountCents", 0)) / 100.0
            refunded = int(o.get("refundAmountCents", 0)) / 100.0
            refundable = int(o.get("refundableCents", 0)) / 100.0
            lines.append(
                f"{idx}. 订单号 {o.get('orderNo')} | {o.get('productName')} | "
                f"状态：{o.get('status')} | 实付：{amt:.2f} 元 | 已退：{refunded:.2f} 元 | 可退：{refundable:.2f} 元"
            )
        lines.append("如需针对某笔订单申请退款，请告知订单号与具体退款金额，我将为您发起主管审批流程。")
        return "\n".join(lines)

    if tool_name == "query_api_quota":
        quotas = res.get("quotas") or []
        if not quotas:
            return "已为您查询 API 配额记录，当前账号下暂无绑定的应用配额。"
        lines = ["已通过安全工具网关查询到您的 API 配额与密钥状态如下："]
        for idx, q in enumerate(quotas[:5], start=1):
            lines.append(
                f"{idx}. 应用 {q.get('appId')}（{q.get('planTier')}）| 状态：{q.get('status')} | "
                f"QPS 限额：{q.get('qpsLimit')} | 日用量：{q.get('dailyUsed')}/{q.get('dailyLimit')} | "
                f"密钥版本：v{q.get('keyVersion')}（{q.get('apiKeyMasked')}）"
            )
        lines.append("如需临时扩容 QPS 或重置 API Key，请说明目标应用 ID 与申请理由，我将为您提交主管审批。")
        return "\n".join(lines)

    return f"工具 {tool_name} 查询结果：{json.dumps(res, ensure_ascii=False)}"


def build_l1_triage_graph(
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
):
    callback_client = client or java_client
    settings = get_settings()

    async def security_guard_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        raw_query = state.get("raw_query", "")
        sanitized, redacted = redact_pii(raw_query)

        blocked_reason: str | None = None
        handoff_reason: str | None = None
        sentiment = "NEUTRAL"

        if detect_prompt_injection(raw_query):
            blocked_reason = "PROMPT_INJECTION"
            handoff_reason = "PROMPT_INJECTION"
            sentiment = "ALERT"
        else:
            hr, sent = detect_handoff_intent(raw_query)
            if hr:
                handoff_reason = hr
                sentiment = sent

        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "security_guard",
            "BLOCKED" if blocked_reason else ("HANDOFF" if handoff_reason else "OK"),
            latency_ms,
            metadata={
                "redactedPii": redacted,
                "blockedReason": blocked_reason,
                "handoffReason": handoff_reason,
            },
        )
        return {
            "sanitized_query": sanitized,
            "redacted_pii": redacted,
            "blocked_reason": blocked_reason,
            "handoff_reason": handoff_reason,
            "sentiment": sentiment,
        }

    def route_after_guard(state: L1TriageState) -> str:
        if state.get("blocked_reason") or state.get("handoff_reason"):
            return "handoff_node"
        return "intent_classifier"

    async def intent_classifier_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        sanitized_query = state.get("sanitized_query", "")
        tenant_groups = _load_tenant_skill_groups(state["tenant_id"])
        intent, group_code = _infer_intent_and_skill_group(
            state["tenant_id"],
            state.get("category", ""),
            sanitized_query,
            skill_groups=tenant_groups,
        )
        tool_plan = plan_tool_call(sanitized_query)

        # In real LLM mode (LLM_MOCK_MODE=false), enrich intent/skillGroup/tool planning via LLM JSON
        if llm_provider.has_real_llm:
            group_desc = ", ".join(f"{g['groupCode']}({g['name']})" for g in tenant_groups) or group_code
            llm_res = await llm_provider.generate_json(
                system_prompt=(
                    "你是客服工单分诊路由器。请根据客户问题输出 JSON："
                    '{"intent": "...", "skillGroupCode": "...", "toolName": null | "query_order" | "query_api_quota" | "refund_order" | "reset_api_key" | "upgrade_api_quota"}'
                    f"。可选技能组：{group_desc}。"
                ),
                user_prompt=f"工单分类：{state.get('category', '')}\n客户问题：{sanitized_query[:1000]}",
                fast=True,
            )
            if llm_res:
                valid_codes = {g["groupCode"] for g in tenant_groups}
                if llm_res.get("intent"):
                    intent = str(llm_res["intent"]).strip().upper()[:64]
                if llm_res.get("skillGroupCode") and (not valid_codes or llm_res["skillGroupCode"] in valid_codes):
                    group_code = str(llm_res["skillGroupCode"])

        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "intent_classifier",
            "OK",
            latency_ms,
            metadata={
                "intent": intent,
                "suggestedSkillGroupCode": group_code,
                "toolPlan": tool_plan.get("tool_name") if tool_plan else None,
                "riskLevel": tool_plan.get("risk_level") if tool_plan else None,
            },
        )
        return {
            "intent": intent,
            "suggested_skill_group_code": group_code,
            "tool_plan": tool_plan,
        }

    def route_after_intent(state: L1TriageState) -> str:
        plan = state.get("tool_plan")
        if plan:
            if plan.get("action") == "CLARIFY":
                return "tool_clarify_node"
            if plan.get("risk_level") == "L1_READ":
                return "l1_tool_node"
            if plan.get("risk_level") == "L2_HIGH_WRITE":
                return "l2_hitl_node"
        return "hybrid_rag"

    async def tool_clarify_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        plan = state.get("tool_plan") or {}
        clarify_msg = str(
            plan.get("clarification_message")
            or "您的业务操作参数存在歧义或超出自动处理范围，请补充明确参数后重试，或回复「转人工」处理。"
        )
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "tool_clarify",
            "CLARIFY",
            int((time.perf_counter() - t0) * 1000),
            metadata={
                "toolName": plan.get("tool_name"),
                "args": plan.get("args") or {},
                "missingFields": plan.get("missing_fields") or [],
                "outOfRange": bool(plan.get("out_of_range")),
            },
        )
        return {
            "draft_answer": clarify_msg,
            "citations": [],
            "citation_verified": True,
        }

    async def l1_tool_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        plan = state.get("tool_plan") or {}
        tool_name = str(plan.get("tool_name", ""))
        tool_args = plan.get("args") or {}
        if not enable_java_callback:
            return {
                "tool_result": {"result": {}, "dryRun": True},
                "draft_answer": f"[DRY-RUN] L1 工具 {tool_name} 路由命中",
                "citations": [],
                "citation_verified": True,
            }
        try:
            tool_res = await callback_client.execute_tool(
                tenant_id=state["tenant_id"],
                ticket_id=int(state["ticket_id"]),
                tool_name=tool_name,
                args=tool_args,
            )
            answer = _format_l1_tool_reply(tool_name, tool_res)
            record_trace_span(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "l1_tool_execute",
                "OK",
                int((time.perf_counter() - t0) * 1000),
                metadata={"toolName": tool_name, "args": tool_args},
            )
            return {
                "tool_result": tool_res,
                "draft_answer": answer,
                "citations": [],
                "citation_verified": True,
            }
        except Exception as ex:
            err_msg = str(ex)
            record_trace_span(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "l1_tool_execute",
                "REJECTED",
                int((time.perf_counter() - t0) * 1000),
                metadata={"toolName": tool_name, "error": err_msg},
            )
            return {
                "draft_answer": f"查询业务数据未通过安全校验（{err_msg}）。请核对订单号/应用 ID 是否属于当前账号，或回复「转人工」由客服协助核实。",
                "citations": [],
                "citation_verified": True,
            }

    async def l2_hitl_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        plan = state.get("tool_plan") or {}
        if not enable_java_callback:
            return {
                "draft_answer": f"[DRY-RUN] L2 工具 {plan.get('tool_name', '')} 命中 HITL 审批门控",
                "final_action": "WAITING_APPROVAL",
                "java_result": {"dryRun": True, "status": "PENDING_APPROVAL"},
            }
        res = await start_hitl_tool_workflow(
            tenant_id=state["tenant_id"],
            ticket_id=int(state["ticket_id"]),
            expected_epoch=int(state.get("expected_epoch", 1)),
            expected_msg_seq=state.get("expected_msg_seq"),
            tool_name=str(plan.get("tool_name", "")),
            tool_args=plan.get("args") or {},
            summary=str(plan.get("summary", "")),
            missing_fields=list(plan.get("missing_fields") or []),
            trace_id=state["trace_id"],
            client=callback_client,
            enable_java_callback=enable_java_callback,
        )
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "l2_hitl_dispatch",
            str(res.get("status", "OK")),
            int((time.perf_counter() - t0) * 1000),
            metadata={
                "toolName": plan.get("tool_name"),
                "threadId": res.get("threadId"),
                "approvalRequestId": res.get("approvalRequestId"),
                "status": res.get("status"),
            },
        )
        return {
            "thread_id": res.get("threadId"),
            "approval_request_id": res.get("approvalRequestId"),
            "draft_answer": res.get("replyContent") or "您的高危业务操作申请已提交主管审批，审批通过后将自动继续执行。",
            "final_action": "WAITING_APPROVAL" if res.get("interrupted") else "REPLIED",
            "java_result": res,
        }

    async def hybrid_rag_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        chunks = await hybrid_search(state["tenant_id"], state.get("sanitized_query", ""), top_k=5)
        top_score = float(chunks[0]["rerank_score"]) if chunks else 0.0
        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "hybrid_rag",
            "OK",
            latency_ms,
            metadata={
                "chunkCount": len(chunks),
                "topScore": top_score,
                "docCodes": [c["doc_code"] for c in chunks],
            },
        )
        return {
            "chunks": chunks,
            "top_score": top_score,
        }

    async def citation_verify_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        chunks = state.get("chunks", [])
        top_score = float(state.get("top_score", 0.0))
        min_score = settings.crag_min_score

        if not chunks or top_score < min_score:
            reason = "NO_EVIDENCE" if not chunks else "LOW_CONFIDENCE"
            gap = f"知识库未命中足够高置信度证据（最高分 {top_score:.2f} < 阈值 {min_score:.2f}）"
            latency_ms = int((time.perf_counter() - t0) * 1000)
            record_trace_span(
                state["tenant_id"],
                state.get("ticket_id"),
                state["trace_id"],
                "citation_verify",
                "REJECTED",
                latency_ms,
                metadata={"reason": reason, "topScore": top_score},
            )
            return {
                "citation_verified": False,
                "handoff_reason": reason,
                "knowledge_gap": gap,
                "citations": [],
            }

        answer, in_tok, out_tok = await llm_provider.generate_grounded_reply(
            state.get("sanitized_query", ""),
            chunks,
        )
        verify_detail = verify_citations_detailed(answer, chunks)
        ok = bool(verify_detail["ok"])
        citations = list(verify_detail["citations"])
        verify_msg = str(verify_detail["message"])
        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "citation_verify",
            "OK" if ok else "REJECTED",
            latency_ms,
            input_tokens=in_tok,
            output_tokens=out_tok,
            metadata={
                "verified": ok,
                "citationExists": verify_detail["citation_exists"],
                "numericUnitConsistent": verify_detail["numeric_unit_consistent"],
                "semanticGrounded": verify_detail["semantic_grounded"],
                "verifyMsg": verify_msg,
                "citationCount": len(citations),
            },
        )
        if not ok:
            return {
                "citation_verified": False,
                "handoff_reason": "LOW_CONFIDENCE",
                "knowledge_gap": f"引用核验未通过：{verify_msg}",
                "citations": [],
            }
        return {
            "draft_answer": answer,
            "citations": citations,
            "citation_verified": True,
        }

    def route_after_verify(state: L1TriageState) -> str:
        return "reply_customer" if state.get("citation_verified") else "handoff_node"

    async def reply_customer_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        result: dict[str, Any] = {"skipped": True}
        if enable_java_callback and state.get("ticket_id"):
            result = await callback_client.post_ai_reply(
                tenant_id=state["tenant_id"],
                ticket_id=int(state["ticket_id"]),
                expected_epoch=int(state.get("expected_epoch", 1)),
                content=state.get("draft_answer", ""),
                citations=state.get("citations", []),
                trace_id=state["trace_id"],
                expected_msg_seq=state.get("expected_msg_seq"),
            )
        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "reply_customer",
            "OK",
            latency_ms,
            metadata={"javaResult": result},
        )
        return {"final_action": "REPLIED", "java_result": result}

    async def handoff_node(state: L1TriageState) -> L1TriageState:
        t0 = time.perf_counter()
        intent = state.get("intent")
        group_code = state.get("suggested_skill_group_code")
        if not intent or not group_code:
            intent, group_code = _infer_intent_and_skill_group(
                state["tenant_id"],
                state.get("category", ""),
                state.get("sanitized_query", state.get("raw_query", "")),
            )
        if state.get("blocked_reason") == "PROMPT_INJECTION" and state["tenant_id"] == 1:
            group_code = "YF_SEC_L2"

        chunks = state.get("chunks", [])
        retrieved_summary = (
            "；".join(f"{c['doc_code']}({c['rerank_score']:.2f})" for c in chunks[:3])
            if chunks
            else "未命中相关知识库文档"
        )
        reason = state.get("handoff_reason") or state.get("blocked_reason") or "LOW_CONFIDENCE"
        knowledge_gap = state.get("knowledge_gap") or (
            "检测到安全注入风险，已交由人工审核" if reason == "PROMPT_INJECTION"
            else "客户主动要求或高情绪需人工介入" if reason in ("USER_REQUEST", "HIGH_SENTIMENT")
            else "现有知识库缺乏直接答案"
        )

        result: dict[str, Any] = {"skipped": True}
        if enable_java_callback and state.get("ticket_id"):
            result = await callback_client.post_ai_handoff(
                tenant_id=state["tenant_id"],
                ticket_id=int(state["ticket_id"]),
                expected_epoch=int(state.get("expected_epoch", 1)),
                reason=reason,
                intent=intent,
                sentiment=state.get("sentiment", "NEUTRAL"),
                retrieved_summary=retrieved_summary,
                knowledge_gap=knowledge_gap,
                suggested_skill_group_code=group_code,
                trace_id=state["trace_id"],
            )
        latency_ms = int((time.perf_counter() - t0) * 1000)
        record_trace_span(
            state["tenant_id"],
            state.get("ticket_id"),
            state["trace_id"],
            "handoff_node",
            "OK",
            latency_ms,
            metadata={"reason": reason, "knowledgeGap": knowledge_gap, "suggestedSkillGroupCode": group_code},
        )
        return {
            "intent": intent,
            "suggested_skill_group_code": group_code,
            "knowledge_gap": knowledge_gap,
            "handoff_reason": reason,
            "final_action": "HANDOFF",
            "java_result": result,
        }

    graph = StateGraph(L1TriageState)
    graph.add_node("security_guard", security_guard_node)
    graph.add_node("intent_classifier", intent_classifier_node)
    graph.add_node("tool_clarify_node", tool_clarify_node)
    graph.add_node("l1_tool_node", l1_tool_node)
    graph.add_node("l2_hitl_node", l2_hitl_node)
    graph.add_node("hybrid_rag", hybrid_rag_node)
    graph.add_node("citation_verify", citation_verify_node)
    graph.add_node("reply_customer", reply_customer_node)
    graph.add_node("handoff_node", handoff_node)

    graph.add_edge(START, "security_guard")
    graph.add_conditional_edges(
        "security_guard",
        route_after_guard,
        {"handoff_node": "handoff_node", "intent_classifier": "intent_classifier"},
    )
    graph.add_conditional_edges(
        "intent_classifier",
        route_after_intent,
        {
            "tool_clarify_node": "tool_clarify_node",
            "l1_tool_node": "l1_tool_node",
            "l2_hitl_node": "l2_hitl_node",
            "hybrid_rag": "hybrid_rag",
        },
    )
    graph.add_edge("tool_clarify_node", "reply_customer")
    graph.add_edge("l1_tool_node", "reply_customer")
    graph.add_edge("l2_hitl_node", END)
    graph.add_edge("hybrid_rag", "citation_verify")
    graph.add_conditional_edges(
        "citation_verify",
        route_after_verify,
        {"reply_customer": "reply_customer", "handoff_node": "handoff_node"},
    )
    graph.add_edge("reply_customer", END)
    graph.add_edge("handoff_node", END)

    return graph.compile()


_COMPILED_L1_CACHE: dict[bool, Any] = {}


async def run_l1_triage(
    tenant_id: int,
    ticket_id: int,
    expected_epoch: int,
    raw_query: str,
    category: str = "",
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
    expected_msg_seq: int | None = None,
) -> L1TriageState:
    if client is None:
        app = _COMPILED_L1_CACHE.get(enable_java_callback)
        if app is None:
            app = build_l1_triage_graph(client=None, enable_java_callback=enable_java_callback)
            _COMPILED_L1_CACHE[enable_java_callback] = app
    else:
        app = build_l1_triage_graph(client=client, enable_java_callback=enable_java_callback)
    initial: L1TriageState = {
        "trace_id": f"tr-{uuid.uuid4().hex[:16]}",
        "tenant_id": tenant_id,
        "ticket_id": ticket_id,
        "expected_epoch": expected_epoch,
        "expected_msg_seq": expected_msg_seq,
        "category": category,
        "raw_query": raw_query,
    }
    return await app.ainvoke(initial)
