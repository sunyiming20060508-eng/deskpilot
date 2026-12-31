"""Synthetic checks independent of the local Qwen question set."""
import pytest

from app.graphs.guardrails import verify_citations
from app.rag.retriever import _extract_query_terms, select_documents


@pytest.mark.parametrize("ranked,vector,k,expected", [
    ([1, 2, 3, 4, 5, 6, 7], [7, 7, 6, 5], 5, [1, 2, 3, 6, 7]),
    ([1, 2, 3, 4, 5, 6], [1, 2, 3, 5, 6], 5, [1, 2, 3, 5, 6]),
    ([1, 2, 3], [99, 99], 5, [1, 2, 3]),
    ([1, 2, 3], [3], 1, [1]),
    ([1, 2], [], 0, []),
    ([], [1], 5, []),
])
def test_preserve_head_and_scope(ranked, vector, k, expected):
    assert select_documents(ranked, vector, k) == expected


@pytest.mark.parametrize("source,answer,allowed", [
    ("商品发货以订单记录为准。", "证据不足，未提供订单记录。", False),
    ("商品发货以订单记录为准。", "证据不足：未明确说明发货日期。", False),
    ("以实际支付凭证为准。", "需要核对支付凭证才能确定实际金额。", False),
    ("配送异常时需上传照片。", "证据不足，无法确认配送进度。", False),
    ("配送异常时需上传照片。", "现有资料中未提及配送异常时限。", False),
    ("证据不足时需补充签收照片。", "证据不足时需补充签收照片。", True),
    ("无法登录时请重置密码。", "无法登录时请重置密码。", True),
    ("补寄申请不超过 6 小时。", "请在 6 小时内提出补寄申请。", True),
    ("等待超过 6 小时可以申请补寄。", "等待 6 小时以内可以申请补寄。", False),
    ("等待超过 6 小时可以申请补寄。", "等待超过 6 小时可以申请补寄。", True),
    ("超时后可申请撤销。", "根据现有信息，无法确定撤销条件。", False),
])
def test_distinguish_refusals_and_policy(source, answer, allowed):
    chunks = [{"doc_code": "SAMPLE", "doc_title": "说明", "content": source}]
    assert verify_citations(answer + "[C1]", chunks)[0] is allowed

def test_http_classes_do_not_expand_unrelated_numbers():
    assert "5xx" in _extract_query_terms("Webhook 返回 503 怎么办")
    assert "4xx" in _extract_query_terms("HTTP 418")
    assert "3xx" not in _extract_query_terms("月费 350 元")
    assert "2xx" not in _extract_query_terms("回调超时 2000 毫秒")
