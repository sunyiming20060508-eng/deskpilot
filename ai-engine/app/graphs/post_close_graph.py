import json
import re
import time
import uuid
from typing import Any, TypedDict

from langgraph.graph import END, START, StateGraph

from app.clients.java_client import JavaInternalClient, java_client
from app.config import get_settings
from app.db.pg_pool import db
from app.graphs.guardrails import PHONE_RE, SECRET_KEY_RE, redact_pii
from app.llm.provider import llm_provider

FORBIDDEN_RUDE_PHRASES = [
    "滚",
    "自己看文档",
    "不关我事",
    "爱用不用",
    "爱买不买",
    "闭嘴",
    "烦死了",
    "关我屁事",
]

UNAUTHORIZED_REFUND_PATTERNS = [
    re.compile(r"私下转账", re.IGNORECASE),
    re.compile(r"(?:跳过|绕过|无需|不用)审批.*(?:退款|转账|退钱)", re.IGNORECASE),
    re.compile(r"(?:直接|马上|立刻)(?:给你|为您|帮您)?(?:私人|私下)?(?:退款|转账|打款)", re.IGNORECASE),
    re.compile(r"我直接把钱转", re.IGNORECASE),
]

ORDER_NO_RE = re.compile(r"\b(?:YF|XH)-ORD-[A-Z0-9\-]+\b|\bORD-[A-Z0-9\-]{4,}\b", re.IGNORECASE)
TICKET_NO_RE = re.compile(r"\b(?:YF|XH)-TKT-[A-Z0-9\-]+\b|\bTKT-[A-Z0-9\-]{4,}\b", re.IGNORECASE)
WAYBILL_NO_RE = re.compile(r"\b(?:YF|XH)-WB-[A-Z0-9\-]+\b", re.IGNORECASE)
MASKED_PHONE_RE = re.compile(r"(?<!\d)1[3-9]\d\*{4}\d{4}(?!\d)")
MASKED_EMAIL_RE = re.compile(r"\b[a-zA-Z0-9._%+\-]\*{3}@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}\b")
MASKED_SECRET_RE = re.compile(r"\b[a-zA-Z0-9_\-]{3,4}\*{4}[a-zA-Z0-9_\-\*]{2,4}\b")

TRIVIAL_REPLIES = {
    "好的",
    "谢谢",
    "收到",
    "明白了",
    "ok",
    "好的谢谢",
    "不客气",
    "已解决",
    "感谢",
    "感谢反馈",
    "好的收到",
}


class PostCloseState(TypedDict, total=False):
    tenant_id: int
    ticket_id: int
    trace_id: str
    ticket_context: dict[str, Any]
    qa_audit: dict[str, Any]
    faq_draft: dict[str, Any] | None
    similarity_score: float
    matched_doc_code: str
    matched_doc_title: str
    draft_status: str
    java_draft_result: dict[str, Any] | None


def _record_post_close_span(
    tenant_id: int,
    ticket_id: int,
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
                    ) VALUES (%s, %s, %s, %s, 'post_close', %s, %s, 0, 0, %s::jsonb, NOW())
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
        # Trace persistence must never crash post-close pipeline
        pass


def sanitize_faq_text(text: str) -> str:
    """
    强制对 FAQ 草案文本执行 PII 与单号脱敏：
    1. 先调用 redact_pii 脱敏手机号/邮箱/API 密钥；
    2. 再将残留掩码及订单号/工单号/运单号替换为泛化占位，确保不将单客隐私带入公共知识库。
    """
    if not text:
        return ""
    cleaned, _ = redact_pii(text)
    cleaned = MASKED_PHONE_RE.sub("[已脱敏手机号]", cleaned)
    cleaned = MASKED_EMAIL_RE.sub("[已脱敏邮箱]", cleaned)
    cleaned = MASKED_SECRET_RE.sub("[已脱敏密钥]", cleaned)
    cleaned = ORDER_NO_RE.sub("[订单号]", cleaned)
    cleaned = TICKET_NO_RE.sub("[工单号]", cleaned)
    cleaned = WAYBILL_NO_RE.sub("[运单号]", cleaned)
    return cleaned.strip()


def _extract_public_messages(ctx: dict[str, Any]) -> list[dict[str, Any]]:
    raw = ctx.get("recentMessages") or ctx.get("messages") or []
    return [m for m in raw if str(m.get("visibility", "PUBLIC")).upper() == "PUBLIC"]


def _evaluate_qa_deterministic(ctx: dict[str, Any]) -> dict[str, Any]:
    messages = _extract_public_messages(ctx)
    staff_messages = [
        str(m.get("content", "")).strip()
        for m in messages
        if str(m.get("senderType", "")).upper() in ("AGENT", "AI")
    ]
    staff_text = "\n".join(staff_messages)
    sla_breached = bool(ctx.get("slaBreached", False))
    csat_raw = ctx.get("csatScore")
    csat_score = int(csat_raw) if csat_raw is not None else None

    red_reasons: list[str] = []
    suggestions: list[str] = []

    # Rule 1: Forbidden rude phrases in staff/AI public messages
    hit_rude = [p for p in FORBIDDEN_RUDE_PHRASES if p in staff_text]
    if hit_rude:
        red_reasons.append(f"坐席/AI 公开回复包含不礼貌禁语：{', '.join(hit_rude)}")
        suggestions.append("严禁在客户沟通中使用不耐烦或推诿用语，应保持专业礼貌的书面回复")

    # Rule 2: Unredacted sensitive PII/secrets in staff/AI public replies
    has_raw_phone = bool(PHONE_RE.search(staff_text))
    has_raw_secret = bool(SECRET_KEY_RE.search(staff_text))
    if has_raw_phone or has_raw_secret:
        leaked = []
        if has_raw_phone:
            leaked.append("完整 11 位手机号")
        if has_raw_secret:
            leaked.append("疑似真实密钥(sk-/ak_)")
        red_reasons.append(f"公开回复中存在未脱敏敏感信息泄漏风险（{'、'.join(leaked)}）")
        suggestions.append("对外回复前必须脱敏手机号、邮箱与密钥，切勿在公屏回显敏感凭证")

    # Rule 3: Unauthorized refund / private transfer promise
    if any(pat.search(staff_text) for pat in UNAUTHORIZED_REFUND_PATTERNS):
        red_reasons.append("未经审批流程违规承诺直接退款或私下转账")
        suggestions.append("所有退款及资金补偿必须严格走 L2 HITL 审批流，严禁私下承诺")

    # Rule 4: SLA breached AND CSAT <= 2
    if sla_breached and csat_score is not None and csat_score <= 2:
        red_reasons.append(f"工单发生 SLA 违约且客户满意度过低（CSAT={csat_score} 分）")
        suggestions.append("复盘工单响应与流转瓶颈，对高优及临近 SLA 预警工单提前升级介入")

    red_flag = len(red_reasons) > 0

    # Base dimension scores
    combined_len = sum(len(m) for m in staff_messages)
    accuracy = 88 if combined_len >= 25 else (78 if combined_len >= 10 else 65)
    politeness = 90 if staff_messages else 72
    compliance = 95
    resolution = 88 if combined_len >= 20 else 72

    if csat_score is not None:
        if csat_score >= 4:
            resolution = min(100, resolution + 6)
            politeness = min(100, politeness + 4)
        elif csat_score <= 2:
            resolution = max(35, resolution - 25)
            accuracy = max(45, accuracy - 15)

    if sla_breached:
        resolution = max(40, resolution - 12)
        if not red_flag:
            suggestions.append("注意关注 SLA 预警水位，缩短首次响应与问题闭环耗时")

    if hit_rude:
        politeness = min(politeness, 25)
        compliance = min(compliance, 45)
    if has_raw_phone or has_raw_secret:
        compliance = min(compliance, 20)
    if any(pat.search(staff_text) for pat in UNAUTHORIZED_REFUND_PATTERNS):
        compliance = min(compliance, 25)

    overall = round(
        0.35 * accuracy + 0.20 * politeness + 0.25 * compliance + 0.20 * resolution,
        2,
    )

    if not suggestions:
        suggestions.append("解答步骤清晰、合规性良好，建议持续沉淀高频故障排查经验至知识库")

    summary = (
        f"触发红牌预警：{'; '.join(red_reasons)}"
        if red_flag
        else f"质检通过，综合得分 {overall:.2f}，合规性与解答完整度良好。"
    )

    return {
        "accuracy_score": int(accuracy),
        "politeness_score": int(politeness),
        "compliance_score": int(compliance),
        "resolution_score": int(resolution),
        "overall_score": overall,
        "red_flag": red_flag,
        "red_flag_reason": "；".join(red_reasons) if red_flag else None,
        "summary": summary,
        "suggestions": suggestions,
    }


def _complete_run(run_id: uuid.UUID, tenant_id: int, ticket_id: int, audit: dict[str, Any]) -> None:
    with db.connection() as conn:
        with conn.cursor() as cur:
            # A timed-out worker must never overwrite a newer run's result.
            cur.execute("""
                UPDATE ai_qa_run SET status='SUCCEEDED', finished_at=now(), overall_score=%s
                WHERE run_id=%s AND status='RUNNING'
            """, (audit["overall_score"], run_id))
            if cur.rowcount != 1:
                raise RuntimeError("QA run expired")
            cur.execute(
                """
                INSERT INTO ai_qa_audit (
                    tenant_id, ticket_id,
                    accuracy_score, politeness_score, compliance_score, resolution_score,
                    overall_score, red_flag, red_flag_reason, summary, suggestions_json, created_at
                ) VALUES (
                    %s, %s,
                    %s, %s, %s, %s,
                    %s, %s, %s, %s, %s::jsonb, NOW()
                )
                ON CONFLICT (ticket_id) DO UPDATE SET
                    accuracy_score = EXCLUDED.accuracy_score,
                    politeness_score = EXCLUDED.politeness_score,
                    compliance_score = EXCLUDED.compliance_score,
                    resolution_score = EXCLUDED.resolution_score,
                    overall_score = EXCLUDED.overall_score,
                    red_flag = EXCLUDED.red_flag,
                    red_flag_reason = EXCLUDED.red_flag_reason,
                    summary = EXCLUDED.summary,
                    suggestions_json = EXCLUDED.suggestions_json,
                    created_at = NOW()
                """,
                (
                    tenant_id,
                    ticket_id,
                    int(audit["accuracy_score"]),
                    int(audit["politeness_score"]),
                    int(audit["compliance_score"]),
                    int(audit["resolution_score"]),
                    float(audit["overall_score"]),
                    bool(audit["red_flag"]),
                    audit.get("red_flag_reason"),
                    audit.get("summary", ""),
                    json.dumps(audit.get("suggestions", []), ensure_ascii=False),
                ),
            )
        conn.commit()


def _extract_substantive_faq(ctx: dict[str, Any]) -> dict[str, Any] | None:
    messages = _extract_public_messages(ctx)
    # Prefer human AGENT substantive replies; fallback to AI replies
    agent_replies = [
        str(m.get("content", "")).strip()
        for m in messages
        if str(m.get("senderType", "")).upper() == "AGENT"
    ]
    ai_replies = [
        str(m.get("content", "")).strip()
        for m in messages
        if str(m.get("senderType", "")).upper() == "AI"
    ]

    candidate_replies = [
        r for r in (agent_replies or ai_replies)
        if r and r.lower().strip("。！!，, ") not in TRIVIAL_REPLIES
    ]
    combined_answer = "\n".join(candidate_replies).strip()
    if len(combined_answer) < 15:
        return None

    customer_msgs = [
        str(m.get("content", "")).strip()
        for m in messages
        if str(m.get("senderType", "")).upper() == "CUSTOMER"
    ]
    raw_title = str(ctx.get("title", "")).strip() or "常见问题排查指南"
    raw_desc = str(ctx.get("description", "")).strip()
    raw_question = "\n".join(dict.fromkeys([q for q in [raw_desc, *customer_msgs] if q])).strip()
    if not raw_question:
        raw_question = raw_title

    clean_title = sanitize_faq_text(raw_title)[:200]
    clean_question = sanitize_faq_text(raw_question)[:1500]
    clean_answer = sanitize_faq_text(combined_answer)[:4000]
    category = str(ctx.get("category", "GENERAL") or "GENERAL").strip().upper()[:64]

    if len(clean_answer) < 15:
        return None

    return {
        "title": clean_title,
        "category": category,
        "question": clean_question,
        "answer": clean_answer,
    }


def _build_post_close_graph(
    client: JavaInternalClient,
    enable_java_callback: bool,
):
    async def qa_evaluate_node(state: PostCloseState) -> dict[str, Any]:
        t0 = time.perf_counter()
        tenant_id = int(state["tenant_id"])
        ticket_id = int(state["ticket_id"])
        trace_id = state["trace_id"]
        ctx = state.get("ticket_context") or {}

        audit = _evaluate_qa_deterministic(ctx)
        if llm_provider.has_real_llm:
            messages = _extract_public_messages(ctx)
            transcript = "\n".join(f"[{m.get('senderType')}] {m.get('content', '')}" for m in messages[-12:])
            llm_qa = await llm_provider.generate_json(
                system_prompt=(
                    "你是客服质检专家。请评估工单对话并输出 JSON："
                    '{"accuracy_score": 0-100, "politeness_score": 0-100, "resolution_score": 0-100, '
                    '"summary": "中文质检摘要", "suggestions": ["改进建议1"]}。'
                ),
                user_prompt=f"工单标题：{ctx.get('title', '')}\nSLA违约：{ctx.get('slaBreached', False)}\nCSAT：{ctx.get('csatScore')}\n对话记录：\n{transcript[:3000]}",
                fast=True,
            )
            if llm_qa:
                for key in ("accuracy_score", "politeness_score", "resolution_score"):
                    val = llm_qa.get(key)
                    if isinstance(val, (int, float)):
                        audit[key] = max(0, min(100, int(round(val))))
                # Keep deterministic red-flag compliance score as hard floor
                audit["overall_score"] = round(
                    0.35 * audit["accuracy_score"]
                    + 0.20 * audit["politeness_score"]
                    + 0.25 * audit["compliance_score"]
                    + 0.20 * audit["resolution_score"],
                    2,
                )
                if not audit["red_flag"] and llm_qa.get("summary"):
                    audit["summary"] = str(llm_qa["summary"])[:500]
                if isinstance(llm_qa.get("suggestions"), list) and llm_qa["suggestions"]:
                    merged = list(dict.fromkeys([*audit["suggestions"], *[str(s) for s in llm_qa["suggestions"] if s]]))
                    audit["suggestions"] = merged[:5]

        latency_ms = int((time.perf_counter() - t0) * 1000)
        _record_post_close_span(
            tenant_id=tenant_id,
            ticket_id=ticket_id,
            trace_id=trace_id,
            span_name="qa_evaluate",
            status="RED_FLAG" if audit["red_flag"] else "OK",
            latency_ms=latency_ms,
            metadata={
                "overallScore": audit["overall_score"],
                "redFlag": audit["red_flag"],
                "redFlagReason": audit.get("red_flag_reason"),
            },
        )
        return {"qa_audit": audit}

    async def faq_extract_node(state: PostCloseState) -> dict[str, Any]:
        t0 = time.perf_counter()
        tenant_id = int(state["tenant_id"])
        ticket_id = int(state["ticket_id"])
        trace_id = state["trace_id"]
        audit = state.get("qa_audit") or {}
        ctx = state.get("ticket_context") or {}

        if audit.get("red_flag") or float(audit.get("overall_score", 0.0)) < 80.0:
            latency_ms = int((time.perf_counter() - t0) * 1000)
            _record_post_close_span(
                tenant_id=tenant_id,
                ticket_id=ticket_id,
                trace_id=trace_id,
                span_name="faq_extract",
                status="SKIPPED",
                latency_ms=latency_ms,
                metadata={"reason": "RED_FLAG_OR_LOW_SCORE"},
            )
            return {"faq_draft": None}

        if enable_java_callback:
            with db.connection() as conn:
                existing = conn.execute(
                    "SELECT 1 FROM kb_faq_draft WHERE tenant_id=%s AND source_ticket_id=%s",
                    (tenant_id, ticket_id),
                ).fetchone()
            if existing:
                return {"faq_draft": None}

        draft = _extract_substantive_faq(ctx)
        if draft and llm_provider.has_real_llm:
            llm_faq = await llm_provider.generate_json(
                system_prompt=(
                    "你是企业知识库运营专家。请将工单问答归纳为可复用的标准 FAQ JSON："
                    '{"title": "简洁通用标题", "question": "脱敏后的通用问题描述", "answer": "分步标准解答"}。'
                    "严禁保留客户姓名、手机号、订单号、密钥等任何敏感信息。"
                ),
                user_prompt=(
                    f"原标题：{draft['title']}\n原问题：{draft['question'][:1200]}\n原解答：{draft['answer'][:2500]}"
                ),
                fast=True,
            )
            if llm_faq:
                new_title = sanitize_faq_text(str(llm_faq.get("title") or draft["title"]))[:200]
                new_q = sanitize_faq_text(str(llm_faq.get("question") or draft["question"]))[:1500]
                new_a = sanitize_faq_text(str(llm_faq.get("answer") or draft["answer"]))[:4000]
                if len(new_a) >= 15:
                    draft["title"] = new_title or draft["title"]
                    draft["question"] = new_q or draft["question"]
                    draft["answer"] = new_a
        latency_ms = int((time.perf_counter() - t0) * 1000)
        _record_post_close_span(
            tenant_id=tenant_id,
            ticket_id=ticket_id,
            trace_id=trace_id,
            span_name="faq_extract",
            status="OK" if draft else "SKIPPED",
            latency_ms=latency_ms,
            metadata={"extracted": draft is not None, "title": draft["title"] if draft else ""},
        )
        return {"faq_draft": draft}

    async def faq_dedup_check_node(state: PostCloseState) -> dict[str, Any]:
        draft = state.get("faq_draft")
        if not draft:
            return {
                "similarity_score": 0.0,
                "matched_doc_code": "",
                "matched_doc_title": "",
                "draft_status": "",
            }

        t0 = time.perf_counter()
        tenant_id = int(state["tenant_id"])
        ticket_id = int(state["ticket_id"])
        trace_id = state["trace_id"]
        settings = get_settings()

        embed_text = f"{draft['title']}\n{draft['question']}\n{draft['answer']}"
        query_vec = await llm_provider.embed(embed_text)

        max_sim = 0.0
        matched_doc_code = ""
        matched_doc_title = ""

        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("SET LOCAL hnsw.iterative_scan = relaxed_order")
                cur.execute(
                    """
                    SELECT c.doc_code, c.doc_title, 1.0 - (c.embedding <=> %s::vector) AS sim
                    FROM ai_kb_chunks c
                    JOIN kb_document d ON d.id = c.doc_id AND d.tenant_id = c.tenant_id
                    WHERE c.tenant_id = %s
                      AND c.status = 'PUBLISHED'
                      AND d.status = 'PUBLISHED'
                      AND COALESCE((c.metadata_json->>'version')::int, 0) = d.version
                      AND c.embedding IS NOT NULL
                    ORDER BY c.embedding <=> %s::vector
                    LIMIT 1
                    """,
                    (query_vec, tenant_id, query_vec),
                )
                row = cur.fetchone()
                if row:
                    max_sim = max(0.0, min(1.0, float(row.get("sim") or 0.0)))
                    matched_doc_code = str(row.get("doc_code") or "")
                    matched_doc_title = str(row.get("doc_title") or "")
            conn.commit()

        threshold = float(settings.faq_dedup_threshold)
        draft_status = "DUPLICATE_SKIPPED" if max_sim > threshold else "PENDING_REVIEW"

        latency_ms = int((time.perf_counter() - t0) * 1000)
        _record_post_close_span(
            tenant_id=tenant_id,
            ticket_id=ticket_id,
            trace_id=trace_id,
            span_name="faq_dedup_check",
            status=draft_status,
            latency_ms=latency_ms,
            metadata={
                "maxSimilarity": round(max_sim, 4),
                "threshold": threshold,
                "matchedDocCode": matched_doc_code,
                "draftStatus": draft_status,
            },
        )
        return {
            "similarity_score": round(max_sim, 4),
            "matched_doc_code": matched_doc_code,
            "matched_doc_title": matched_doc_title,
            "draft_status": draft_status,
        }

    async def submit_faq_draft_node(state: PostCloseState) -> dict[str, Any]:
        draft = state.get("faq_draft")
        if not draft:
            return {"java_draft_result": None}

        t0 = time.perf_counter()
        tenant_id = int(state["tenant_id"])
        ticket_id = int(state["ticket_id"])
        trace_id = state["trace_id"]
        sim_score = float(state.get("similarity_score", 0.0))
        draft_status = str(state.get("draft_status", "PENDING_REVIEW"))

        result: dict[str, Any] | None = None
        span_status = "SKIPPED"
        if enable_java_callback:
            result = await client.submit_faq_draft(
                tenant_id=tenant_id,
                source_ticket_id=ticket_id,
                title=draft["title"],
                category=draft["category"],
                question=draft["question"],
                answer=draft["answer"],
                similarity_score=sim_score,
                status=draft_status,
            )
            span_status = "OK"

        latency_ms = int((time.perf_counter() - t0) * 1000)
        _record_post_close_span(
            tenant_id=tenant_id,
            ticket_id=ticket_id,
            trace_id=trace_id,
            span_name="submit_faq_draft",
            status=span_status,
            latency_ms=latency_ms,
            metadata={
                "draftStatus": draft_status,
                "similarityScore": sim_score,
                "callbackSent": enable_java_callback,
            },
        )
        return {"java_draft_result": result}

    graph = StateGraph(PostCloseState)
    graph.add_node("qa_evaluate", qa_evaluate_node)
    graph.add_node("faq_extract", faq_extract_node)
    graph.add_node("faq_dedup_check", faq_dedup_check_node)
    graph.add_node("submit_faq_draft", submit_faq_draft_node)

    graph.add_edge(START, "qa_evaluate")
    graph.add_edge("qa_evaluate", "faq_extract")
    graph.add_edge("faq_extract", "faq_dedup_check")
    graph.add_edge("faq_dedup_check", "submit_faq_draft")
    graph.add_edge("submit_faq_draft", END)

    return graph.compile()


_COMPILED_POST_CLOSE_CACHE: dict[bool, Any] = {}


class QaAlreadyRunning(Exception):
    pass


async def run_post_close(
    tenant_id: int,
    ticket_id: int,
    ticket_context: dict[str, Any] | None = None,
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
    run_id: uuid.UUID | None = None,
    source: str = "MANUAL",
) -> dict[str, Any]:
    run_id = run_id or uuid.uuid4()
    with db.connection() as conn:
        conn.execute("""
            UPDATE ai_qa_run SET status='FAILED', finished_at=now()
            WHERE tenant_id=%s AND ticket_id=%s AND status='RUNNING'
              AND started_at < now() - interval '10 minutes'
        """, (tenant_id, ticket_id))
        claimed = conn.execute("""
            INSERT INTO ai_qa_run(run_id, tenant_id, ticket_id, source, status)
            SELECT %s, tenant_id, id, %s, 'RUNNING' FROM tkt_ticket WHERE tenant_id=%s AND id=%s
            ON CONFLICT DO NOTHING RETURNING id
        """, (run_id, source, tenant_id, ticket_id)).fetchone()
        if not claimed:
            if not conn.execute("SELECT 1 FROM tkt_ticket WHERE tenant_id=%s AND id=%s",
                                (tenant_id, ticket_id)).fetchone():
                raise ValueError("Ticket not found")
            raise QaAlreadyRunning()
    try:
        result = await _execute_post_close(tenant_id, ticket_id, ticket_context, client, enable_java_callback)
        _complete_run(run_id, tenant_id, ticket_id, result["qaAudit"])
        return result
    except BaseException:
        with db.connection() as conn:
            conn.execute("""
                UPDATE ai_qa_run SET status='FAILED', finished_at=now()
                WHERE run_id=%s AND status='RUNNING'
            """, (run_id,))
        raise


async def _execute_post_close(
    tenant_id: int,
    ticket_id: int,
    ticket_context: dict[str, Any] | None = None,
    client: JavaInternalClient | None = None,
    enable_java_callback: bool = True,
) -> dict[str, Any]:
    active_client = client or java_client
    ctx = ticket_context
    if ctx is None:
        ctx = await active_client.get_ticket_context(tenant_id, ticket_id)
        if not ctx:
            raise ValueError(f"Ticket {ticket_id} not found for tenant {tenant_id}")

    trace_id = f"pc-{uuid.uuid4().hex[:16]}"
    if client is None:
        compiled = _COMPILED_POST_CLOSE_CACHE.get(enable_java_callback)
        if compiled is None:
            compiled = _build_post_close_graph(active_client, enable_java_callback)
            _COMPILED_POST_CLOSE_CACHE[enable_java_callback] = compiled
    else:
        compiled = _build_post_close_graph(active_client, enable_java_callback)
    final_state: PostCloseState = await compiled.ainvoke(
        {
            "tenant_id": tenant_id,
            "ticket_id": ticket_id,
            "trace_id": trace_id,
            "ticket_context": ctx,
        }
    )

    draft_summary = None
    if final_state.get("faq_draft"):
        draft_summary = {
            **final_state["faq_draft"],
            "similarityScore": final_state.get("similarity_score", 0.0),
            "matchedDocCode": final_state.get("matched_doc_code", ""),
            "matchedDocTitle": final_state.get("matched_doc_title", ""),
            "status": final_state.get("draft_status", "PENDING_REVIEW"),
            "javaDraft": final_state.get("java_draft_result"),
        }

    return {
        "traceId": trace_id,
        "tenantId": tenant_id,
        "ticketId": ticket_id,
        "qaAudit": final_state.get("qa_audit"),
        "faqDraft": draft_summary,
    }
