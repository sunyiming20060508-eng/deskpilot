import asyncio
import json
from typing import Any

from app.config import get_settings
from app.db.pg_pool import db
from app.llm.provider import llm_provider
from app.rag.chunker import build_tsv_text, chunk_document


async def sync_kb_documents(
    tenant_id: int | None = None,
    doc_id: int | None = None,
) -> dict[str, Any]:
    """
    只读 kb_document，只写 ai_kb_chunks（严格遵守 Python 仅写 ai_* 表契约）。
    支持全量同步、按 tenant_id 同步、按 doc_id 单篇增量同步；
    当文档状态变更为 ARCHIVED / DRAFT 或被删除时，同步更新/清理 ai_kb_chunks，
    确保归档文档不再被检索命中。
    """
    archived_or_removed_chunks = 0

    def load_docs():
        archived_or_removed_chunks = 0
        with db.connection() as conn:
            with conn.cursor() as cur:
                if doc_id is not None:
                    if tenant_id is not None:
                        cur.execute(
                            """
                            SELECT id, tenant_id, doc_code, title, category, summary, content,
                                   tags_json::text AS tags_json, status, version
                            FROM kb_document
                            WHERE id = %s AND tenant_id = %s
                            """,
                            (doc_id, tenant_id),
                        )
                    else:
                        cur.execute(
                            """
                            SELECT id, tenant_id, doc_code, title, category, summary, content,
                                   tags_json::text AS tags_json, status, version
                            FROM kb_document
                            WHERE id = %s
                            """,
                            (doc_id,),
                        )
                    doc = cur.fetchone()
                    if not doc:
                        if tenant_id is not None:
                            cur.execute(
                                "DELETE FROM ai_kb_chunks WHERE doc_id = %s AND tenant_id = %s",
                                (doc_id, tenant_id),
                            )
                        else:
                            cur.execute("DELETE FROM ai_kb_chunks WHERE doc_id = %s", (doc_id,))
                        archived_or_removed_chunks = cur.rowcount
                        conn.commit()
                        return [], archived_or_removed_chunks, {
                            "synced_docs": 0,
                            "synced_chunks": 0,
                            "archived_chunks": archived_or_removed_chunks,
                            "per_tenant_docs": {},
                            "per_tenant_chunks": {},
                        }
                    if doc["status"] != "PUBLISHED":
                        if tenant_id is not None:
                            cur.execute(
                                """
                                UPDATE ai_kb_chunks
                                SET status = %s, updated_at = NOW()
                                WHERE doc_id = %s AND tenant_id = %s
                                """,
                                (doc["status"], doc_id, tenant_id),
                            )
                        else:
                            cur.execute(
                                """
                                UPDATE ai_kb_chunks
                                SET status = %s, updated_at = NOW()
                                WHERE doc_id = %s
                                """,
                                (doc["status"], doc_id),
                            )
                        archived_or_removed_chunks = cur.rowcount
                        conn.commit()
                        return [], archived_or_removed_chunks, {
                            "synced_docs": 0,
                            "synced_chunks": 0,
                            "archived_chunks": archived_or_removed_chunks,
                            "per_tenant_docs": {},
                            "per_tenant_chunks": {},
                        }
                    docs = [doc]
                else:
                    # Sync non-published document statuses so archived/draft docs are excluded from retrieval
                    if tenant_id is not None:
                        cur.execute(
                            """
                            UPDATE ai_kb_chunks c
                            SET status = d.status, updated_at = NOW()
                            FROM kb_document d
                            WHERE c.doc_id = d.id
                              AND c.tenant_id = %s
                              AND d.status <> 'PUBLISHED'
                              AND c.status <> d.status
                            """,
                            (tenant_id,),
                        )
                        archived_or_removed_chunks = cur.rowcount
                        cur.execute(
                            """
                            SELECT id, tenant_id, doc_code, title, category, summary, content,
                                   tags_json::text AS tags_json, status, version
                            FROM kb_document
                            WHERE tenant_id = %s AND status = 'PUBLISHED'
                            ORDER BY id ASC
                            """,
                            (tenant_id,),
                        )
                    else:
                        cur.execute(
                            """
                            UPDATE ai_kb_chunks c
                            SET status = d.status, updated_at = NOW()
                            FROM kb_document d
                            WHERE c.doc_id = d.id
                              AND d.status <> 'PUBLISHED'
                              AND c.status <> d.status
                            """
                        )
                        archived_or_removed_chunks = cur.rowcount
                        cur.execute(
                            """
                            SELECT id, tenant_id, doc_code, title, category, summary, content,
                                   tags_json::text AS tags_json, status, version
                            FROM kb_document
                            WHERE status = 'PUBLISHED'
                            ORDER BY tenant_id ASC, id ASC
                            """
                        )
                    docs = cur.fetchall()
                conn.commit()

        return docs, archived_or_removed_chunks, None

    docs, archived_or_removed_chunks, early_result = await asyncio.to_thread(load_docs)
    if early_result is not None:
        return early_result

    total_chunks = 0
    per_tenant_docs: dict[int, int] = {}
    per_tenant_chunks: dict[int, int] = {}

    for doc in docs:
        tid = int(doc["tenant_id"])
        cur_doc_id = int(doc["id"])
        chunks = chunk_document(doc["title"], doc["summary"] or "", doc["content"] or "")
        tags_text = doc["tags_json"] or "[]"

        per_tenant_docs[tid] = per_tenant_docs.get(tid, 0) + 1
        per_tenant_chunks[tid] = per_tenant_chunks.get(tid, 0) + len(chunks)

        rows_to_upsert: list[tuple[Any, ...]] = []
        embed_inputs = [f"{doc['doc_code']} {doc['title']} {tags_text} {chunk_text}" for chunk_text in chunks]
        vectors = await llm_provider.embed_batch(embed_inputs)
        for idx, (chunk_text, embed_input, vector) in enumerate(zip(chunks, embed_inputs, vectors, strict=True)):
            tsv_text = build_tsv_text(embed_input)
            meta = json.dumps(
                {"version": doc["version"], "tags": json.loads(tags_text) if tags_text else [],
                 "embed_mode": "mock" if llm_provider.mock_mode else "real",
                 "embed_model": get_settings().embedding_model, "embed_dim": get_settings().embedding_dim},
                ensure_ascii=False,
            )
            rows_to_upsert.append(
                (
                    tid,
                    cur_doc_id,
                    doc["doc_code"],
                    doc["title"],
                    doc["category"],
                    doc["status"],
                    idx,
                    chunk_text,
                    vector,
                    tsv_text,
                    meta,
                )
            )

        def write_doc():
            with db.connection() as conn:
                with conn.cursor() as cur:
                    # Re-verify latest source version/status before writing to prevent out-of-order stale overwrite
                    cur.execute(
                        "SELECT status, version FROM kb_document WHERE id = %s AND tenant_id = %s",
                        (cur_doc_id, tid),
                    )
                    latest_doc = cur.fetchone()
                    if not latest_doc:
                        cur.execute("DELETE FROM ai_kb_chunks WHERE doc_id = %s AND tenant_id = %s", (cur_doc_id, tid))
                        conn.commit()
                        return False
                    if int(latest_doc["version"]) > int(doc["version"]):
                        # Newer version already exists; skip stale write
                        conn.commit()
                        return False
                    if latest_doc["status"] != "PUBLISHED":
                        cur.execute(
                            "UPDATE ai_kb_chunks SET status = %s, updated_at = NOW() WHERE doc_id = %s AND tenant_id = %s",
                            (latest_doc["status"], cur_doc_id, tid),
                        )
                        nonlocal archived_or_removed_chunks
                        archived_or_removed_chunks += cur.rowcount
                        conn.commit()
                        return False

                    cur.execute(
                        "DELETE FROM ai_kb_chunks WHERE doc_id = %s AND chunk_index >= %s",
                        (cur_doc_id, len(chunks)),
                    )
                    for row in rows_to_upsert:
                        cur.execute(
                            """
                            INSERT INTO ai_kb_chunks (
                                tenant_id, doc_id, doc_code, doc_title, category, status,
                                chunk_index, content, embedding, tsv, metadata_json, updated_at
                            ) VALUES (
                                %s, %s, %s, %s, %s, %s,
                                %s, %s, %s::vector, to_tsvector('simple', %s), %s::jsonb, NOW()
                            )
                            ON CONFLICT (doc_id, chunk_index) DO UPDATE SET
                                tenant_id = EXCLUDED.tenant_id,
                                doc_code = EXCLUDED.doc_code,
                                doc_title = EXCLUDED.doc_title,
                                category = EXCLUDED.category,
                                status = EXCLUDED.status,
                                content = EXCLUDED.content,
                                embedding = EXCLUDED.embedding,
                                tsv = EXCLUDED.tsv,
                                metadata_json = EXCLUDED.metadata_json,
                                updated_at = NOW()
                            """,
                            row,
                        )
                conn.commit()
            return True

        if await asyncio.to_thread(write_doc):
            total_chunks += len(chunks)

    return {
        "synced_docs": len(docs),
        "synced_chunks": total_chunks,
        "archived_chunks": archived_or_removed_chunks,
        "per_tenant_docs": per_tenant_docs,
        "per_tenant_chunks": per_tenant_chunks,
    }


async def ensure_missing_kb_indexes(tenant_id: int | None = None) -> dict[str, Any]:
    """
    幂等增量缺失索引检查：
    - 仅同步缺失切片或切片版本落后于 kb_document.version 的已发布文档；
    - 0 篇或全部已最新时跳过向量重算，支持启动冷启动与断点重试。
    """
    settings = get_settings()
    mode = "mock" if llm_provider.mock_mode else "real"

    def find_missing():
        with db.connection() as conn:
            with conn.cursor() as cur:
                if tenant_id is not None:
                    cur.execute(
                        """
                        SELECT d.tenant_id, d.id AS doc_id
                        FROM kb_document d
                        LEFT JOIN (
                            SELECT doc_id, tenant_id, MAX(COALESCE((metadata_json->>'version')::int, 0)) AS indexed_version,
                                   COUNT(*) AS chunk_cnt, BOOL_AND(COALESCE(metadata_json->>'embed_mode' = %s AND metadata_json->>'embed_model' = %s AND metadata_json->>'embed_dim' = %s, FALSE)) AS embed_matches
                            FROM ai_kb_chunks
                            WHERE status = 'PUBLISHED'
                            GROUP BY doc_id, tenant_id
                        ) c ON c.doc_id = d.id AND c.tenant_id = d.tenant_id
                        WHERE d.tenant_id = %s
                          AND d.status = 'PUBLISHED'
                          AND (c.chunk_cnt IS NULL OR c.chunk_cnt = 0 OR c.indexed_version < d.version OR NOT COALESCE(c.embed_matches, FALSE))
                        ORDER BY d.id ASC
                        """,
                        (mode, settings.embedding_model, str(settings.embedding_dim), tenant_id),
                    )
                else:
                    cur.execute(
                        """
                        SELECT d.tenant_id, d.id AS doc_id
                        FROM kb_document d
                        LEFT JOIN (
                            SELECT doc_id, tenant_id, MAX(COALESCE((metadata_json->>'version')::int, 0)) AS indexed_version,
                                   COUNT(*) AS chunk_cnt, BOOL_AND(COALESCE(metadata_json->>'embed_mode' = %s AND metadata_json->>'embed_model' = %s AND metadata_json->>'embed_dim' = %s, FALSE)) AS embed_matches
                            FROM ai_kb_chunks
                            WHERE status = 'PUBLISHED'
                            GROUP BY doc_id, tenant_id
                        ) c ON c.doc_id = d.id AND c.tenant_id = d.tenant_id
                        WHERE d.status = 'PUBLISHED'
                          AND (c.chunk_cnt IS NULL OR c.chunk_cnt = 0 OR c.indexed_version < d.version OR NOT COALESCE(c.embed_matches, FALSE))
                        ORDER BY d.tenant_id ASC, d.id ASC
                        """,
                        (mode, settings.embedding_model, str(settings.embedding_dim)),
                    )
                missing_rows = list(cur.fetchall())
            conn.commit()

        return missing_rows

    missing_rows = await asyncio.to_thread(find_missing)

    synced_docs = 0
    synced_chunks = 0
    for row in missing_rows:
        res = await sync_kb_documents(tenant_id=int(row["tenant_id"]), doc_id=int(row["doc_id"]))
        synced_docs += int(res.get("synced_docs", 0))
        synced_chunks += int(res.get("synced_chunks", 0))

    return {
        "missing_found": len(missing_rows),
        "synced_docs": synced_docs,
        "synced_chunks": synced_chunks,
    }
