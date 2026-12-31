import asyncio
import json
import time
import uuid
from collections.abc import AsyncIterator
from typing import Any

from app.config import get_settings
from app.db.pg_pool import db
from app.llm.provider import llm_provider
from app.rag.retriever import hybrid_search


def _format_sse(event: str, data: Any) -> str:
    payload = json.dumps(data, ensure_ascii=False)
    return f"event: {event}\ndata: {payload}\n\n"


def _record_copilot_trace(
    tenant_id: int,
    ticket_id: int | None,
    trace_id: str,
    status: str,
    latency_ms: int,
    input_tokens: int,
    output_tokens: int,
    metadata: dict[str, Any],
) -> None:
    try:
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO ai_trace_spans (
                        tenant_id, ticket_id, trace_id, span_name, graph_name, status,
                        latency_ms, input_tokens, output_tokens, metadata_json, created_at
                    ) VALUES (%s, %s, %s, 'copilot_draft_stream', 'agent_copilot', %s, %s, %s, %s, %s::jsonb, NOW())
                    """,
                    (
                        tenant_id,
                        ticket_id,
                        trace_id,
                        status,
                        max(0, int(latency_ms)),
                        max(0, int(input_tokens)),
                        max(0, int(output_tokens)),
                        json.dumps(metadata, ensure_ascii=False),
                    ),
                )
            conn.commit()
    except Exception:
        pass


def _suggest_tags(category: str, title: str, chunks: list[dict[str, Any]]) -> list[str]:
    tags: list[str] = []
    if category:
        tags.append(category)
    lowered = (title or "").lower()
    keyword_tags = [
        ("退款", "账单退款"),
        ("发票", "发票开具"),
        ("429", "限流排障"),
        ("qps", "配额扩容"),
        ("webhook", "Webhook验签"),
        ("签名", "HMAC签名"),
        ("sso", "企业SSO"),
        ("密钥", "密钥安全"),
        ("清关", "跨境清关"),
        ("理赔", "运单理赔"),
    ]
    for kw, label in keyword_tags:
        if kw in lowered and label not in tags:
            tags.append(label)
    if chunks and chunks[0].get("doc_code"):
        tags.append(str(chunks[0]["doc_code"]))
    return tags[:4]


async def stream_copilot_draft(
    tenant_id: int,
    ticket_id: int,
    title: str,
    description: str,
    category: str = "",
    recent_messages: list[dict[str, Any]] | None = None,
    agent_hint: str = "",
) -> AsyncIterator[str]:
    t0 = time.perf_counter()
    trace_id = f"cp-{uuid.uuid4().hex[:16]}"
    settings = get_settings()

    title = title[:500]
    description = description[:8000]
    agent_hint = agent_hint[:2000]
    recent = [{**m, "content": str(m.get("content", ""))[:2000]} for m in (recent_messages or [])[-50:]]
    latest_customer = ""
    for msg in reversed(recent):
        if str(msg.get("senderType", "")).upper() == "CUSTOMER":
            latest_customer = str(msg.get("content", ""))
            break

    search_query = f"{title}\n{latest_customer or description}\n{agent_hint}".strip()
    chunks = await hybrid_search(tenant_id=tenant_id, query=search_query, top_k=5)

    citations: list[dict[str, Any]] = []
    for idx, c in enumerate(chunks[:3], start=1):
        snippet = str(c.get("content", "")).strip().replace("\n", " ")
        if len(snippet) > 160:
            snippet = snippet[:160] + "..."
        citations.append(
            {
                "label": f"C{idx}",
                "docCode": c["doc_code"],
                "docTitle": c["doc_title"],
                "snippet": snippet,
                "score": round(float(c.get("rerank_score", 0.0)), 4),
            }
        )

    # 1. Emit tenant-isolated citations
    yield _format_sse("citations", citations)

    full_text_parts: list[str] = []
    in_tokens = max(32, len(search_query))
    out_tokens = 0

    if settings.llm_mock_mode or not settings.llm_api_key:
        segments: list[str] = ["您好，感谢您的反馈，我已核对您当前的工单详情。"]
        if agent_hint:
            segments.append(f"\n结合坐席处理建议：{agent_hint}。")
        if citations:
            c1 = citations[0]
            segments.append(f"\n参考知识库《{c1['docTitle']}》（{c1['docCode']}）[C1]：")
            segments.append(f"\n{c1['snippet']} [C1]")
            if len(citations) >= 2:
                c2 = citations[1]
                segments.append(f"\n补充说明（参考《{c2['docTitle']}》[C2]）：如涉及进一步核查，请协助提供完整请求 ID 或单号。")
        else:
            segments.append("\n当前知识库未直接命中完全匹配的条目，建议向客户进一步核实具体单号、时间点与报错截图后跟进处理。")
        segments.append("\n如有任何疑问请随时回复，我们将持续为您跟进。")

        for seg in segments:
            full_text_parts.append(seg)
            yield _format_sse("token", {"delta": seg})
            await asyncio.sleep(0.01)
        full_text = "".join(full_text_parts)
        out_tokens = max(24, len(full_text))
    else:
        evidence_block = "\n\n".join(
            f"[C{i + 1}] ({c['docCode']} {c['docTitle']}):\n{c['snippet']}"
            for i, c in enumerate(citations)
        )[:12000]
        history_block = "\n".join(
            f"- {m.get('senderType', 'USER')}: {m.get('content', '')}" for m in recent[-6:]
        )[:8000]
        system_prompt = (
            "你是企业客服坐席 Copilot 助手。请基于工单上下文、坐席提示与给定的本租户知识库证据 [C1]..[Ck]，"
            "直接草拟一段专业、礼貌、可直接发送给客户的中文回复，并在引用处标注 [C1] 等标签。严禁编造政策或金额。"
        )
        user_prompt = (
            f"工单标题：{title}\n工单描述：{description}\n"
            f"最近对话：\n{history_block or '(无)'}\n"
            f"坐席补充提示：{agent_hint or '(无)'}\n\n"
            f"本租户参考证据：\n{evidence_block or '(无命中证据)'}"
        )
        stream = None
        try:
            client = llm_provider._get_chat_client()
            stream = await client.chat.completions.create(
                model=settings.llm_model,
                temperature=0.2,
                stream=True,
                max_tokens=1500,
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
            )
            async for chunk in stream:
                delta = chunk.choices[0].delta.content if chunk.choices else None
                if delta:
                    full_text_parts.append(delta)
                    yield _format_sse("token", {"delta": delta})
            full_text = "".join(full_text_parts)
            out_tokens = max(24, len(full_text))
        except Exception as ex:
            latency_ms = int((time.perf_counter() - t0) * 1000)
            await asyncio.to_thread(_record_copilot_trace,
                tenant_id=tenant_id,
                ticket_id=ticket_id,
                trace_id=trace_id,
                status="ERROR",
                latency_ms=latency_ms,
                input_tokens=in_tokens,
                output_tokens=0,
                metadata={"error": str(ex)[:200]},
            )
            yield _format_sse("error", {"message": f"AI Copilot 流式生成中断：{ex}"})
            return
        finally:
            if stream is not None and hasattr(stream, "close"):
                await stream.close()

    summary = f"工单《{title[:36]}》：共检索本租户 {len(citations)} 条证据，已生成坐席回复草稿。"
    suggested_tags = _suggest_tags(category, title, chunks)

    # 3. Emit meta
    yield _format_sse(
        "meta",
        {
            "summary": summary,
            "suggestedTags": suggested_tags,
            "traceId": trace_id,
        },
    )

    latency_ms = int((time.perf_counter() - t0) * 1000)
    await asyncio.to_thread(_record_copilot_trace,
        tenant_id=tenant_id,
        ticket_id=ticket_id,
        trace_id=trace_id,
        status="OK",
        latency_ms=latency_ms,
        input_tokens=in_tokens,
        output_tokens=out_tokens,
        metadata={
            "citationCount": len(citations),
            "docCodes": [c["docCode"] for c in citations],
            "hasAgentHint": bool(agent_hint),
            "suggestedTags": suggested_tags,
        },
    )

    # 4. Emit done
    yield _format_sse("done", {"status": "OK"})
