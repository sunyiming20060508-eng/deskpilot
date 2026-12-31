import uuid

import pytest

from app.db.pg_pool import db
from app.rag.indexer import ensure_missing_kb_indexes, sync_kb_documents
from app.rag.retriever import hybrid_search


@pytest.mark.asyncio
async def test_kb_incremental_init_instant_archive_and_out_of_order_version_guard():
    # Use a unique temporary doc in tenant 1 so we don't disturb other tests
    doc_code = f"B03-DOC-{uuid.uuid4().hex[:8].upper()}"
    unique_token = f"b03token{uuid.uuid4().hex[:8]}"
    doc_id = None

    try:
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO kb_document (
                        tenant_id, doc_code, title, category, summary, content,
                        tags_json, status, version, source_type, created_by, created_at, updated_at
                    ) VALUES (
                        1, %s, %s, 'API_INTEGRATION', 'B03 同步测试摘要', %s,
                        '[]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 106, NOW(), NOW()
                    ) RETURNING id
                    """,
                    (doc_code, f"B03 增量索引验证 {unique_token}", f"版本1专属内容 {unique_token}"),
                )
                doc_id = int(cur.fetchone()["id"])
            conn.commit()

        # 1. Cold missing check finds and syncs this missing doc
        first_check = await ensure_missing_kb_indexes(tenant_id=1)
        assert first_check["synced_docs"] >= 1

        # 2. Second missing check must NOT re-embed already up-to-date docs
        second_check = await ensure_missing_kb_indexes(tenant_id=1)
        assert second_check["missing_found"] == 0
        assert second_check["synced_docs"] == 0

        # 3. Retrieval finds the published v1 doc
        hits = await hybrid_search(1, unique_token, top_k=5)
        assert any(h["doc_id"] == doc_id for h in hits)

        # 4. Archive in kb_document WITHOUT running sync -> retrieval MUST immediately exclude it
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute("UPDATE kb_document SET status = 'ARCHIVED' WHERE id = %s", (doc_id,))
            conn.commit()

        hits_after_archive = await hybrid_search(1, unique_token, top_k=5)
        assert all(h["doc_id"] != doc_id for h in hits_after_archive)

        # 5. Re-publish and bump to v2, then simulate v2 synced while old v1 chunks exist
        with db.connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    UPDATE kb_document
                    SET status = 'PUBLISHED', version = 2, content = %s
                    WHERE id = %s
                    """,
                    (f"版本2最新内容 {unique_token}", doc_id),
                )
            conn.commit()

        # Before v2 sync, stale v1 chunks MUST NOT be returned because version != d.version
        hits_stale_v1 = await hybrid_search(1, unique_token, top_k=5)
        assert all(h["doc_id"] != doc_id for h in hits_stale_v1)

        # Incremental check picks up v2 and syncs it
        v2_check = await ensure_missing_kb_indexes(tenant_id=1)
        assert v2_check["synced_docs"] == 1
        hits_v2 = await hybrid_search(1, unique_token, top_k=5)
        matched = [h for h in hits_v2 if h["doc_id"] == doc_id]
        assert len(matched) == 1
        assert "版本2最新内容" in matched[0]["content"]
    finally:
        if doc_id is not None:
            with db.connection() as conn:
                with conn.cursor() as cur:
                    cur.execute("DELETE FROM ai_kb_chunks WHERE doc_id = %s", (doc_id,))
                    cur.execute("DELETE FROM kb_document WHERE id = %s", (doc_id,))
                conn.commit()
