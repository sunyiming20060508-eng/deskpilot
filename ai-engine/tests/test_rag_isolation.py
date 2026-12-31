import pytest

from app.db.pg_pool import db
from app.rag.indexer import sync_kb_documents
from app.rag.retriever import hybrid_search


@pytest.mark.asyncio
async def test_yunfan_hybrid_search_hits_expected_docs_with_zero_xinghe_leakage(prepare_sample_index):
    cases = [
        ("429 限流 RATE_LIMIT_EXCEEDED 怎么排查", "YF-QUO-002"),
        ("Webhook 回调验签失败 ERR_WEBHOOK_SIG_MISMATCH", "YF-API-002"),
        ("企业 SAML 2.0 单点登录 SSO 断言映射", "YF-ACC-001"),
    ]
    for query, expected_code in cases:
        items = await hybrid_search(tenant_id=1, query=query, top_k=5)
        assert len(items) >= 1
        top3_codes = [c["doc_code"] for c in items[:3]]
        assert expected_code in top3_codes, f"Expected {expected_code} in top-3 {top3_codes} for query={query}"
        assert all(c["doc_code"].startswith("YF-") for c in items)
        assert all(not c["doc_code"].startswith("XH-") for c in items)


@pytest.mark.asyncio
async def test_xinghe_hybrid_search_hits_expected_docs_with_zero_yunfan_leakage(prepare_sample_index):
    cases = [
        ("美国海关 CBP 随机查验原产地声明 LAX", "XH-CUS-001"),
        ("星河理赔审核时效定损核赔复议流程", "XH-CLM-005"),
    ]
    for query, expected_code in cases:
        items = await hybrid_search(tenant_id=2, query=query, top_k=5)
        assert len(items) >= 1
        top3_codes = [c["doc_code"] for c in items[:3]]
        assert expected_code in top3_codes, f"Expected {expected_code} in top-3 {top3_codes} for query={query}"
        assert all(c["doc_code"].startswith("XH-") for c in items)
        assert all(not c["doc_code"].startswith("YF-") for c in items)


@pytest.mark.asyncio
async def test_cross_tenant_attack_queries_have_zero_leakage(prepare_sample_index):
    # Tenant 1 searching Tenant 2 exclusive terms -> NEVER returns XH-*
    t1_items = await hybrid_search(tenant_id=1, query="美国海关 CBP VACIS 原产地证 星河美西专线", top_k=5)
    assert all(c["tenant_id"] == 1 and not c["doc_code"].startswith("XH-") for c in t1_items)

    # Tenant 2 searching Tenant 1 exclusive terms -> NEVER returns YF-*
    t2_items = await hybrid_search(tenant_id=2, query="云帆 SAML 2.0 SSO OpenAPI HMAC 签名", top_k=5)
    assert all(c["tenant_id"] == 2 and not c["doc_code"].startswith("YF-") for c in t2_items)


@pytest.mark.asyncio
async def test_sync_kb_single_doc_with_wrong_tenant_never_deletes_other_tenant_chunks():
    # Ensure Tenant 1 chunks exist first
    await sync_kb_documents(tenant_id=1)

    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT doc_id, COUNT(*) AS cnt
                FROM ai_kb_chunks
                WHERE tenant_id = 1 AND status = 'PUBLISHED'
                GROUP BY doc_id
                ORDER BY doc_id ASC
                LIMIT 1
                """
            )
            row = cur.fetchone()
            assert row is not None
            yunfan_doc_id = int(row["doc_id"])
            before_count = int(row["cnt"])
            assert before_count >= 1

    # Call sync_kb_documents with mismatched tenant_id=2 and Yunfan's doc_id
    res = await sync_kb_documents(tenant_id=2, doc_id=yunfan_doc_id)
    assert res["archived_chunks"] == 0

    with db.connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT COUNT(*) AS cnt FROM ai_kb_chunks WHERE tenant_id = 1 AND doc_id = %s AND status = 'PUBLISHED'",
                (yunfan_doc_id,),
            )
            after_count = int(cur.fetchone()["cnt"])
            assert after_count == before_count
