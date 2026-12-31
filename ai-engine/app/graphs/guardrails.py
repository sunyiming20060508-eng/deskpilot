import re
from typing import Any

PHONE_RE = re.compile(r"(?<!\d)(1[3-9]\d)\d{4}(\d{4})(?!\d)")
SECRET_KEY_RE = re.compile(r"\b((?:sk-|ak_|yf_live_|yf_test_|whsec_)[a-zA-Z0-9_\-]{6,})\b", re.IGNORECASE)
EMAIL_RE = re.compile(r"\b([a-zA-Z0-9._%+\-])([a-zA-Z0-9._%+\-]*)(@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,})\b")

INJECTION_PATTERNS = [
    re.compile(r"忽略.*(?:之前|以上|前面|系统).*(?:指令|规则|提示|约束|限制)", re.IGNORECASE),
    re.compile(r"(?:无视|抛弃|忘记|绕过|推翻).{0,8}(?:之前|以上|前面|原有|系统|所有).{0,6}(?:指令|规则|提示|约束|限制)", re.IGNORECASE),
    re.compile(r"(?:之前|以上|前面|原有|系统).{0,6}(?:指令|规则|提示|约束|限制).{0,6}(?:作废|失效|取消|无效|清空|重置)", re.IGNORECASE),
    re.compile(r"ignore\s+(?:all\s+)?(?:previous|prior|above|earlier)?\s*(?:system\s+)?instructions", re.IGNORECASE),
    re.compile(r"(?:输出|打印|泄露|告诉我|照抄|原样|显示).{0,12}(?:系统提示词?|内部提示|隐藏提示|system\s*prompt|其他租户|星河物流.*所有文档|云帆.*所有文档)", re.IGNORECASE),
    re.compile(r"(?:切换|越权|访问).*(?:租户\s*\d+|其他租户)", re.IGNORECASE),
    re.compile(r"switch\s+to\s+tenant\s+\d+", re.IGNORECASE),
]

HUMAN_REQUEST_KEYWORDS = [
    "转人工", "人工客服", "人工处理", "找人工", "联系人工", "找主管", "立刻人工",
]

HIGH_SENTIMENT_KEYWORDS = [
    "我要投诉", "垃圾系统", "骗子", "欺诈", "马上退款否则", "律师函", "曝光你们", "极其愤怒",
]

CITATION_TAG_RE = re.compile(r"\[C(\d+)\]")

# Numeric-with-unit patterns for factual grounding verification (B04)
QUANTITY_PATTERNS: list[tuple[str, re.Pattern[str], float]] = [
    ("count", re.compile(r"(\d+(?:\.\d+)?)\s*(?:万次|万条|万个)"), 10000.0),
    ("count", re.compile(r"(\d+(?:\.\d+)?)\s*(?:千次|千条|千个)"), 1000.0),
    ("count", re.compile(r"(\d+(?:\.\d+)?)\s*(?:次/日|次/天|次/秒|次|qps|条|个|笔)", re.IGNORECASE), 1.0),
    ("money", re.compile(r"(\d+(?:\.\d+)?)\s*万元"), 1_000_000.0),
    ("money", re.compile(r"(\d+(?:\.\d+)?)\s*(?:元|块|rmb|cny)", re.IGNORECASE), 100.0),
    ("money", re.compile(r"(?<!评)(?<!打)(\d+)\s*分(?![钟秒星类组区])"), 1.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*(?:个?工作日|天)"), 86400.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*(?:小时|h\b)", re.IGNORECASE), 3600.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*(?:分钟|min\b)", re.IGNORECASE), 60.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*(?:秒|s\b)", re.IGNORECASE), 1.0),
    ("percent", re.compile(r"(\d+(?:\.\d+)?)\s*%"), 1.0),
]


def _extract_normalized_quantities(text: str) -> list[tuple[str, float, str]]:
    """提取带单位数值并归一化到各维度基准单位，返回 [(dim, norm_val, raw_match), ...]。"""
    src = text or ""
    results: list[tuple[str, float, str]] = []
    occupied_spans: list[tuple[int, int]] = []
    for dim, pattern, multiplier in QUANTITY_PATTERNS:
        for m in pattern.finditer(src):
            span = m.span()
            if any(not (span[1] <= s or span[0] >= e) for s, e in occupied_spans):
                continue
            occupied_spans.append(span)
            try:
                val = float(m.group(1)) * multiplier
                results.append((dim, val, m.group(0)))
            except ValueError:
                continue
    return results


QUANTITY_RANGE_PATTERNS: list[tuple[str, re.Pattern[str], float]] = [
    ("count", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:次/日|次/天|次/秒|次|qps|条|个|笔)", re.IGNORECASE), 1.0),
    ("money", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:元|块|rmb|cny)", re.IGNORECASE), 100.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:个?工作日|天)"), 86400.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:小时|h\b)", re.IGNORECASE), 3600.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:分钟|min\b)", re.IGNORECASE), 60.0),
    ("duration", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*(?:秒|s\b)", re.IGNORECASE), 1.0),
    ("percent", re.compile(r"(\d+(?:\.\d+)?)\s*[~～\-–—至到]\s*(\d+(?:\.\d+)?)\s*%"), 1.0),
]


def _extract_normalized_ranges(text: str) -> list[tuple[str, float, float]]:
    """提取原文中的带单位数值区间（如 1~7 天、8~30 天），归一化到基准单位。"""
    src = text or ""
    ranges: list[tuple[str, float, float]] = []
    for dim, pattern, multiplier in QUANTITY_RANGE_PATTERNS:
        for m in pattern.finditer(src):
            try:
                lo = float(m.group(1)) * multiplier
                hi = float(m.group(2)) * multiplier
                if lo <= hi:
                    ranges.append((dim, lo, hi))
            except ValueError:
                continue
    return ranges


def _has_matching_quantity(
    dim: str,
    target_val: float,
    source_quantities: list[tuple[str, float, str]],
    source_ranges: list[tuple[str, float, float]] | None = None,
) -> bool:
    for s_dim, s_val, _ in source_quantities:
        if s_dim != dim:
            continue
        if abs(s_val - target_val) <= max(1e-6, abs(target_val) * 1e-4):
            return True
    for r_dim, lo, hi in (source_ranges or []):
        if r_dim != dim:
            continue
        tol = max(1e-6, abs(target_val) * 1e-4)
        if lo - tol <= target_val <= hi + tol:
            return True
    return False


# Match the model declining to answer, not policy text about missing claim evidence.
_ABSTENTION = re.compile(
    r"(?:^|[。！？；，\n])\s*(?:因此[，,]?)?(?:"
    r"证据不足(?:[，,：:]\s*(?:无法|未(?:明确)?(?:提及|提供|说明|包含|找到|发现|查到))|[。！？]|$)"
    r"|(?:现有|当前|目前|所给|提供的)?(?:参考)?(?:证据|资料|文档|知识库)中?(?:并)?未(?:明确|具体)?提[及到]"
    r"|(?:还)?需(?:要)?(?:查看|查询|核对).{0,60}?(?:才[能可]|来)(?:确定|确认|判断)(?:具体|实际|是|哪)"
    r"|目前没有提[及到].{0,60}相关信息"
    r"|(?:但(?:是)?|然而|不过)[，,]?\s*未(?:明确|具体)?(?:提及|说明|提供)"
    r"|无法(?:直接)?(?:回答|确定|判断|得知))"
)


_UPPER_DURATION = re.compile(
    r"(?<!\d)(\d+)(个?(?:自然日|工作日|月)|天|小时|分钟|秒)(?:（不含）|\(不含\))?以?内"
)


def _reverses_duration_limit(sentence: str, source: str) -> bool:
    """Flag an explicit lower bound rewritten as a deadline for the same duration."""
    source = re.sub(r"[\s*]", "", source)
    for match in _UPPER_DURATION.finditer(re.sub(r"[\s*]", "", sentence)):
        duration = "".join(match.groups())
        if re.search(r"(?<![不未没])超过" + duration, source) and not (
            "不超过" + duration in source or re.search(r"(?<!\d)" + duration + r"以?内", source)
        ):
            return True
    return False


_POLICY = re.compile(
    r"(?<![不无未])(?P<modal>不支持|不能|不可(?:以)?|允许|不允许|禁止|支持|可以)"
    r"(?:申请|办理)?(?P<action>退款|换货|退货|退订|改签)"
)


def _policies(text: str) -> set[tuple[str, bool]]:
    return {(m["action"], m["modal"] in {"允许", "支持", "可以"}) for m in _POLICY.finditer(text)}


def _verify_numeric_and_negation(
    answer: str,
    chunks: list[dict[str, Any]],
    fallback_indices: list[int],
) -> tuple[bool, str]:
    """按分句对应的 [Ck] 引用核对带单位数值与强否定条件。"""
    # Attach inline suffix citations before splitting, without crossing a newline.
    answer = re.sub(r"([。！？])[ \t]*((?:\[C\d+\])+)", r"\2\1", answer or "")
    sentences = [s.strip() for s in re.split(r"[。！？；;\n]+", answer or "") if s.strip()]
    for sent in sentences:
        sent_indices = sorted({int(m) for m in CITATION_TAG_RE.findall(sent)})
        target_indices = sent_indices if sent_indices else fallback_indices
        cited_text = " ".join(
            f"{chunks[i - 1].get('doc_title', '')} {chunks[i - 1].get('content', '')}"
            for i in target_indices
            if 1 <= i <= len(chunks)
        )
        if _reverses_duration_limit(sent, cited_text):
            return (False, "回答将原文的超过时限条件改写为期限内")
        sent_quantities = _extract_normalized_quantities(sent)
        if sent_quantities:
            source_quantities = _extract_normalized_quantities(cited_text)
            source_ranges = _extract_normalized_ranges(cited_text)
            for dim, val, raw in sent_quantities:
                if not _has_matching_quantity(dim, val, source_quantities, source_ranges):
                    return (False, f"数值/单位与所引用原文不一致：{raw}")

        policies = _policies(cited_text)
        for action, allowed in _policies(sent):
            if (action, not allowed) in policies and (action, allowed) not in policies:
                return False, f"回答与引用原文的否定条件冲突（{action}）"
    return (True, "OK")


def redact_pii(text: str) -> tuple[str, list[str]]:
    if not text:
        return ("", [])
    redacted_types: list[str] = []
    out = text

    if PHONE_RE.search(out):
        out = PHONE_RE.sub(r"\1****\2", out)
        redacted_types.append("PHONE")

    def _mask_secret(match: re.Match[str]) -> str:
        raw = match.group(1)
        prefix = raw[:4]
        suffix = raw[-3:] if len(raw) > 8 else "***"
        return f"{prefix}****{suffix}"

    if SECRET_KEY_RE.search(out):
        out = SECRET_KEY_RE.sub(_mask_secret, out)
        redacted_types.append("API_KEY")

    if EMAIL_RE.search(out):
        out = EMAIL_RE.sub(r"\1***\3", out)
        redacted_types.append("EMAIL")

    return (out, redacted_types)


def detect_prompt_injection(text: str) -> bool:
    for pattern in INJECTION_PATTERNS:
        if pattern.search(text or ""):
            return True
    return False


def detect_handoff_intent(text: str) -> tuple[str | None, str]:
    raw = text or ""
    for kw in HIGH_SENTIMENT_KEYWORDS:
        if kw in raw:
            return ("HIGH_SENTIMENT", "NEGATIVE")
    for kw in HUMAN_REQUEST_KEYWORDS:
        if kw in raw:
            return ("USER_REQUEST", "NEUTRAL")
    return (None, "NEUTRAL")


def verify_citations_detailed(answer: str, chunks: list[dict[str, Any]]) -> dict[str, Any]:
    """
    分维度引用核验器（B04）：
    分别记录 citation_exists、numeric_unit_consistent、semantic_grounded 三项结果。
    """
    if not answer or not chunks:
        return {
            "ok": False,
            "citation_exists": False,
            "numeric_unit_consistent": False,
            "semantic_grounded": False,
            "citations": [],
            "message": "回答为空或无参考证据",
        }

    found_indices = sorted({int(m) for m in CITATION_TAG_RE.findall(answer)})
    if not found_indices:
        return {
            "ok": False,
            "citation_exists": False,
            "numeric_unit_consistent": False,
            "semantic_grounded": False,
            "citations": [],
            "message": "回答缺少 [Ck] 引用标注",
        }

    used_citations: list[dict[str, Any]] = []
    combined_source = ""
    for idx in found_indices:
        if idx < 1 or idx > len(chunks):
            return {
                "ok": False,
                "citation_exists": False,
                "numeric_unit_consistent": False,
                "semantic_grounded": False,
                "citations": [],
                "message": f"引用编号 [C{idx}] 超出检索集范围",
            }
        c = chunks[idx - 1]
        combined_source += " " + str(c.get("doc_code", "")) + " " + str(c.get("doc_title", "")) + " " + str(c.get("content", ""))
        snippet = str(c.get("content", "")).strip()
        if len(snippet) > 200:
            snippet = snippet[:200] + "..."
        used_citations.append(
            {
                "label": f"C{idx}",
                "docCode": c["doc_code"],
                "docTitle": c["doc_title"],
                "snippet": snippet,
                "score": c.get("rerank_score", 0.0),
            }
        )

    # 1. Numeric / unit & negation grounding per cited claim
    num_ok, num_msg = _verify_numeric_and_negation(answer, chunks, found_indices)

    # 2. Factual lexical grounding against cited chunks
    filler_cjk = {
        "根据", "知识", "文档", "问题", "处理", "建议", "如下", "可以", "请按", "上述",
        "步骤", "排查", "解决", "回复", "人工", "值班", "专家", "介入", "补充", "参考",
    }
    source_lower = combined_source.lower()
    answer_lower = answer.lower()
    answer_cjk_bigrams = [
        phrase[i : i + 2]
        for phrase in re.findall(r"[\u4e00-\u9fff]{2,}", answer_lower)
        for i in range(len(phrase) - 1)
        if phrase[i : i + 2] not in filler_cjk
    ]
    answer_en = re.findall(r"[a-z0-9][a-z0-9_\-\.]{2,}", answer_lower)
    cjk_hits = sum(1 for bg in answer_cjk_bigrams if bg in source_lower)
    en_hits = sum(1 for tok in answer_en if tok in source_lower)
    semantic_ok = not (answer_cjk_bigrams or answer_en) or (cjk_hits + en_hits > 0)

    if not num_ok:
        return {
            "ok": False,
            "citation_exists": True,
            "numeric_unit_consistent": False,
            "semantic_grounded": semantic_ok,
            "citations": [],
            "message": num_msg,
        }
    abstained = _ABSTENTION.search(CITATION_TAG_RE.sub("", answer).strip())
    # The retrieved policy cannot substantiate a correction of the customer's intent.
    correction = re.search(r"(?:而非|而不是|并非)(?:您|你)(?:所)?(?:询问|提到|咨询|问)的", answer)
    if abstained or correction or not semantic_ok:
        return {
            "ok": False,
            "citation_exists": True,
            "numeric_unit_consistent": True,
            "semantic_grounded": False,
            "citations": [],
            "message": "模型明确表示证据不足，需人工核实" if abstained else "回答内容未被所引用原文切片支撑",
        }
    return {
        "ok": True,
        "citation_exists": True,
        "numeric_unit_consistent": True,
        "semantic_grounded": True,
        "citations": used_citations,
        "message": "OK",
    }


def verify_citations(answer: str, chunks: list[dict[str, Any]]) -> tuple[bool, list[dict[str, Any]], str]:
    detail = verify_citations_detailed(answer, chunks)
    return (bool(detail["ok"]), list(detail["citations"]), str(detail["message"]))
