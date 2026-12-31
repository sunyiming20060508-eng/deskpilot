import asyncio
import re
from typing import Any

from app.db.pg_pool import db
from app.llm.provider import llm_provider
from app.rag.chunker import QUERY_STOPWORDS, build_tsquery_str

EN_TOKEN_RE = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_\-]{1,40}")
CJK_RUN_RE = re.compile(r"[\u4e00-\u9fff]+")


def _extract_query_terms(query: str) -> list[str]:
    lowered = (query or "").lower()
    terms: list[str] = []
    seen: set[str] = set()

    for tok in EN_TOKEN_RE.findall(lowered):
        if tok not in seen:
            seen.add(tok)
            terms.append(tok)

    for run in CJK_RUN_RE.findall(lowered):
        for i in range(len(run) - 1):
            bg = run[i : i + 2]
            if bg not in QUERY_STOPWORDS and bg not in seen:
                seen.add(bg)
                terms.append(bg)
    # HTTP documentation often states a class (e.g. 5xx) instead of individual codes.
    if re.search(r"http|状态码|回调|响应码|返回码|webhook", lowered):
        for token in tuple(terms):
            if re.fullmatch(r"[1-5][0-9]{2}", token):
                family = token[0] + "xx"
                if family not in seen:
                    seen.add(family)
                    terms.append(family)
    return terms


def _compute_rerank_score(
    query_terms: list[str],
    title: str,
    doc_code: str,
    content: str,
    vec_sim: float,
    fts_hit: bool,
    rrf_norm: float = 0.0,
) -> float:
    haystack = f"{doc_code} {title} {content}".lower()
    title_lower = f"{doc_code} {title}".lower()

    if query_terms:
        hit_terms = [t for t in query_terms if t in haystack]
        title_hits = [t for t in query_terms if t in title_lower]
        coverage = len(hit_terms) / len(query_terms)
        title_cov = len(title_hits) / len(query_terms)
    else:
        coverage = 0.0
        title_cov = 0.0

    # Clamp cosine similarity to [0, 1]
    sim_clamped = max(0.0, min(1.0, float(vec_sim)))
    fts_bonus = 0.10 if fts_hit else 0.0
    rrf_bonus = 0.08 * max(0.0, min(1.0, float(rrf_norm)))

    # Weighted combination: requires both semantic similarity and lexical grounding to score high
    raw = 0.42 * sim_clamped + 0.34 * coverage + 0.18 * title_cov + fts_bonus + rrf_bonus
    # Penalize zero lexical overlap (prevents hallucinated retrieval on totally out-of-domain queries)
    if query_terms and coverage == 0.0 and not fts_hit:
        raw *= 0.45

    return round(max(0.0, min(1.0, raw)), 4)


def select_documents(ranked: list[int], vector: list[int], top_k: int) -> list[int]:
    """Keep a hybrid majority, then cover distinct semantic hits from the same filtered pool."""
    if top_k <= 0:
        return []
    head = ranked[:top_k // 2 + 1]
    eligible = set(ranked)
    selected = set(head)
    for doc_id in vector:
        if len(selected) >= top_k:
            break
        if doc_id in eligible:
            selected.add(doc_id)
    # Preserve rerank order (including the confidence-gate winner) and fill short lists.
    if len(selected) < top_k:
        return ranked[:top_k]
    return [doc_id for doc_id in ranked if doc_id in selected][:top_k]


async def hybrid_search(tenant_id: int, query: str, top_k: int = 5) -> list[dict[str, Any]]:
    """
    租户硬隔离混合检索：
    1. SET LOCAL hnsw.iterative_scan = relaxed_order
    2. 向量 Top-20 + 全文 Top-20（强制 WHERE tenant_id = %s AND status = 'PUBLISHED'）
    3. RRF (k=60) 融合 + 轻量 Rerank 精排取 Top-K
    """
    if not query or not query.strip():
        return []

    query_vec = await llm_provider.embed(query)
    tsq = build_tsquery_str(query)
    query_terms = _extract_query_terms(query)

    def fetch_rows():
        vec_rows: list[dict[str, Any]] = []
        fts_rows: list[dict[str, Any]] = []

        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("SET LOCAL hnsw.iterative_scan = relaxed_order")
                cur.execute(
                    """
                    SELECT c.id, c.tenant_id, c.doc_id, c.doc_code, c.doc_title, c.category, c.chunk_index, c.content,
                           1.0 - (c.embedding <=> %s::vector) AS vec_sim
                    FROM ai_kb_chunks c
                    JOIN kb_document d ON d.id = c.doc_id AND d.tenant_id = c.tenant_id
                    WHERE c.tenant_id = %s
                      AND c.status = 'PUBLISHED'
                      AND d.status = 'PUBLISHED'
                      AND COALESCE((c.metadata_json->>'version')::int, 0) = d.version
                      AND c.embedding IS NOT NULL
                    ORDER BY c.embedding <=> %s::vector
                    LIMIT 20
                    """,
                    (query_vec, tenant_id, query_vec),
                )
                vec_rows = list(cur.fetchall())

                if tsq:
                    cur.execute(
                        """
                        SELECT c.id, c.tenant_id, c.doc_id, c.doc_code, c.doc_title, c.category, c.chunk_index, c.content,
                               1.0 - (c.embedding <=> %s::vector) AS vec_sim,
                               ts_rank_cd(c.tsv, to_tsquery('simple', %s)) AS fts_rank
                        FROM ai_kb_chunks c
                        JOIN kb_document d ON d.id = c.doc_id AND d.tenant_id = c.tenant_id
                        WHERE c.tenant_id = %s
                          AND c.status = 'PUBLISHED'
                          AND d.status = 'PUBLISHED'
                          AND COALESCE((c.metadata_json->>'version')::int, 0) = d.version
                          AND c.tsv @@ to_tsquery('simple', %s)
                        ORDER BY fts_rank DESC
                        LIMIT 20
                        """,
                        (query_vec, tsq, tenant_id, tsq),
                    )
                    fts_rows = list(cur.fetchall())
            conn.commit()

        return vec_rows, fts_rows


    vec_rows, fts_rows = await asyncio.to_thread(fetch_rows)

    rrf_k = 60.0
    merged: dict[int, dict[str, Any]] = {}

    for rank, row in enumerate(vec_rows, start=1):
        cid = int(row["id"])
        merged[cid] = {
            "chunk_id": cid,
            "tenant_id": int(row["tenant_id"]),
            "doc_id": int(row["doc_id"]),
            "doc_code": row["doc_code"],
            "doc_title": row["doc_title"],
            "category": row["category"],
            "chunk_index": int(row["chunk_index"]),
            "content": row["content"],
            "vec_sim": float(row.get("vec_sim") or 0.0),
            "fts_rank": 0.0,
            "fts_hit": False,
            "rrf_score": 1.0 / (rrf_k + rank),
        }

    for rank, row in enumerate(fts_rows, start=1):
        cid = int(row["id"])
        if cid in merged:
            merged[cid]["fts_rank"] = float(row.get("fts_rank") or 0.0)
            merged[cid]["fts_hit"] = True
            merged[cid]["rrf_score"] += 1.0 / (rrf_k + rank)
        else:
            merged[cid] = {
                "chunk_id": cid,
                "tenant_id": int(row["tenant_id"]),
                "doc_id": int(row["doc_id"]),
                "doc_code": row["doc_code"],
                "doc_title": row["doc_title"],
                "category": row["category"],
                "chunk_index": int(row["chunk_index"]),
                "content": row["content"],
                "vec_sim": float(row.get("vec_sim") or 0.0),
                "fts_rank": float(row.get("fts_rank") or 0.0),
                "fts_hit": True,
                "rrf_score": 1.0 / (rrf_k + rank),
            }

    candidates = list(merged.values())
    max_rrf = max((c["rrf_score"] for c in candidates), default=1.0) or 1.0
    for item in candidates:
        item["rerank_score"] = _compute_rerank_score(
            query_terms,
            item["doc_title"],
            item["doc_code"],
            item["content"],
            item["vec_sim"],
            item["fts_hit"],
            rrf_norm=item["rrf_score"] / max_rrf,
        )

    # Deduplicate by doc_id keeping the highest-scoring chunk per document
    best_by_doc: dict[int, dict[str, Any]] = {}
    for item in candidates:
        did = item["doc_id"]
        prev = best_by_doc.get(did)
        if prev is None or (item["rerank_score"], item["rrf_score"]) > (prev["rerank_score"], prev["rrf_score"]):
            best_by_doc[did] = item

    ranked = sorted(
        best_by_doc.values(),
        key=lambda x: (x["rerank_score"], x["rrf_score"]),
        reverse=True,
    )
    selected = select_documents(
        [item["doc_id"] for item in ranked], [int(row["doc_id"]) for row in vec_rows], top_k
    )
    return [best_by_doc[did] for did in selected]
