from app.graphs.guardrails import verify_citations, verify_citations_detailed


def test_citation_numeric_mismatch_is_rejected():
    chunks = [
        {
            "doc_code": "YF-QUOTA-001",
            "doc_title": "标准版配额说明",
            "content": "标准版免费调用配额为 1000 次/日，超出后返回 429。",
            "rerank_score": 0.91,
        }
    ]
    # Wrong number (9000 vs 1000) must be blocked even though citation tag exists
    detail = verify_citations_detailed("根据规则，标准版免费调用配额为 9000 次/日 [C1]。", chunks)
    assert detail["ok"] is False
    assert detail["citation_exists"] is True
    assert detail["numeric_unit_consistent"] is False


def test_citation_equivalent_units_and_no_number_queries_pass():
    chunks = [
        {
            "doc_code": "YF-SLA-001",
            "doc_title": "退款与响应时效",
            "content": "退款 100 元将在 1 小时内完成初审，3 个工作日退回原渠道。",
            "rerank_score": 0.92,
        }
    ]
    # Equivalent units: 100 元 == 10000 分, 1 小时 == 60 分钟
    ok_equiv, cits, msg = verify_citations(
        "您好，退款 10000 分将在 60 分钟内完成初审 [C1]。",
        chunks,
    )
    assert ok_equiv is True, msg
    assert len(cits) == 1

    # No-number normal advice still passes
    ok_text, _, msg2 = verify_citations("请按退款与响应时效说明提交原渠道核验 [C1]。", chunks)
    assert ok_text is True, msg2


def test_citation_checks_per_claim_source_and_negation():
    chunks = [
        {
            "doc_code": "YF-DOC-1",
            "doc_title": "基础版说明",
            "content": "基础版配额为 1000 次/日，活动特价商品不支持退款。",
            "rerank_score": 0.9,
        },
        {
            "doc_code": "YF-DOC-2",
            "doc_title": "旗舰版说明",
            "content": "旗舰版配额为 9000 次/日。",
            "rerank_score": 0.85,
        },
    ]
    # Claim cites [C1] (1000) while stating 9000 (which only appears in C2) -> must reject
    ok_cross, _, _ = verify_citations("基础版配额为 9000 次/日 [C1]。", chunks)
    assert ok_cross is False

    # Negation reversal ("不支持退款" -> "支持退款") -> must reject
    ok_neg, _, _ = verify_citations("活动特价商品支持退款 [C1]。", chunks)
    assert ok_neg is False
