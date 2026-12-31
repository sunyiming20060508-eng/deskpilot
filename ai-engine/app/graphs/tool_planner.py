from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import re
from typing import Any

# Business limits aligned with Java ToolGatewayService
MAX_ADD_QPS_LIMIT = 200
MAX_ADD_DAILY_LIMIT = 500_000

# ASCII-boundary regexes so adjacent Chinese characters never break token boundaries
ORDER_NO_RE = re.compile(r"(?<![A-Za-z0-9])([A-Z]{2,6}-ORD-[A-Za-z0-9-]+)(?![A-Za-z0-9-])", re.IGNORECASE)
AK_SK_RE = re.compile(r"(?<![A-Za-z])(?:ak|sk)(?![A-Za-z])", re.IGNORECASE)
APP_ID_RE = re.compile(r"(?<![A-Za-z0-9_])(app_[a-zA-Z0-9_-]+)(?![A-Za-z0-9_-])")

# Monetary patterns: exclude time units (分钟/分秒) and rating scores (评分/打分/星)
AMOUNT_CENTS_RE = re.compile(
    r"(?<!评分)(?<!打分)(?<!打了)(?<!给)(?<![\d.])(\d+)\s*分(?![钟秒星类组区级段期])"
)
AMOUNT_YUAN_RE = re.compile(
    r"(?:(?:¥|￥)\s*(\d+(?:\.\d{1,2})?)|(?<![\d.])(\d+(?:\.\d{1,2})?)\s*(?:元|块|rmb|cny))",
    re.IGNORECASE,
)

# Full integer parsing (no 1-4 digit truncation)
QPS_TARGET_RE = re.compile(
    r"(?:提升到|提高到|升级到|扩容到|调到|调整到|加到|达到|设为|设置为|改成|变更为|目标(?:为|值)?)\s*(\d+)\s*qps",
    re.IGNORECASE,
)
QPS_DELTA_RE = re.compile(
    r"(?:扩容|增加|提升|提高|升配|新增|再加|多加|加|\+)\s*(\d+)\s*qps",
    re.IGNORECASE,
)
QPS_BARE_RE = re.compile(r"(?<![\d.])(\d+)\s*qps", re.IGNORECASE)

DAILY_TARGET_RE = re.compile(
    r"(?:日配额|日限额|日调用量?)\s*(?:提升到|提高到|升级到|扩容到|调到|调整到|加到|达到|设为|设置为)\s*(\d+)",
    re.IGNORECASE,
)
DAILY_DELTA_RE = re.compile(
    r"(?:日配额|日限额|日调用量?)\s*(?:扩容|增加|提升|提高|加|新增|\+)\s*(\d+)",
    re.IGNORECASE,
)
DAILY_ALT_RE = re.compile(r"(?<![\d.])(\d+)\s*(?:次/日|次/天|日配额|日限额)")

# Negation patterns to prevent creating L2 approvals when user explicitly refuses an action
REFUND_NEGATION_RE = re.compile(
    r"(?:不要|不用|不需要|无需|暂不|先不|别|并非|不是|取消|拒绝)\s*(?:帮我|给我|立即|马上)?\s*(?:申请|办理|执行|走)?\s*(?:退款|退还|退回|退费)"
)
RESET_KEY_NEGATION_RE = re.compile(
    r"(?:不要|不用|不需要|无需|暂不|先不|别|并非|不是)\s*(?:帮我|给我)?\s*(?:重置|吊销|轮换|重新生成)"
)
UPGRADE_NEGATION_RE = re.compile(
    r"(?:不要|不用|不需要|无需|暂不|先不|别|并非|不是)\s*(?:帮我|给我)?\s*(?:扩容|升配|提升|增加|提高)"
)


def _extract_order_no(text: str) -> str | None:
    m = ORDER_NO_RE.search(text or "")
    return m.group(1).upper() if m else None


def _extract_app_id(text: str) -> str | None:
    m = APP_ID_RE.search(text or "")
    return m.group(1) if m else None


def _yuan_to_cents(raw: str) -> int | None:
    try:
        dec = Decimal(raw)
        if dec <= 0:
            return None
        return int((dec * Decimal("100")).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    except (InvalidOperation, ValueError):
        return None


def _extract_amount_candidates_cents(text: str) -> list[int]:
    """
    解析文本中所有合法货币金额并转为整数分（Decimal 精确换算）。
    排除时间（分钟）和评分（打分/评分）等非货币单位。
    """
    src = text or ""
    candidates: list[tuple[int, int]] = []

    for m in AMOUNT_YUAN_RE.finditer(src):
        raw = m.group(1) or m.group(2)
        cents = _yuan_to_cents(raw)
        if cents is not None:
            candidates.append((m.start(), cents))

    for m in AMOUNT_CENTS_RE.finditer(src):
        # Guard against preceding rating context like "评 5 分" / "满意度 5 分"
        prefix = src[max(0, m.start() - 6) : m.start()]
        if any(k in prefix for k in ("评分", "打分", "满意", "评", "打", "等待", "等了", "耗时", "超过")):
            continue
        cents = int(m.group(1))
        if cents > 0:
            candidates.append((m.start(), cents))

    candidates.sort(key=lambda item: item[0])
    unique_values: list[int] = []
    for _, val in candidates:
        if val not in unique_values:
            unique_values.append(val)
    return unique_values


def _extract_amount_cents(text: str) -> int | None:
    candidates = _extract_amount_candidates_cents(text)
    return candidates[0] if len(candidates) == 1 else None


def plan_tool_call(query: str) -> dict[str, Any] | None:
    """
    从客户自然语言工单中识别 L1 只读工具或 L2 高危写工具意图及结构化参数。
    - 区分查询、否定、实际操作请求、增量与目标值。
    - 完整解析数字与单位，再判断是否超出业务范围或存在歧义。
    - 无法安全确定时返回 action="CLARIFY"（不创建审批单），否则返回对应工具计划或 None。
    """
    text = (query or "").strip()
    if not text:
        return None
    lowered = text.lower()

    order_no = _extract_order_no(text)
    app_id = _extract_app_id(text)

    # 1. L2: refund_order (skip if explicitly negated)
    has_refund_kw = any(k in lowered for k in ["退款", "退还", "退回", "退费"])
    refund_negated = bool(REFUND_NEGATION_RE.search(text))
    if has_refund_kw and not refund_negated:
        amount_candidates = _extract_amount_candidates_cents(text)
        if len(amount_candidates) > 1:
            formatted = "、".join(f"{c / 100:.2f} 元（{c} 分）" for c in amount_candidates)
            return {
                "tool_name": "refund_order",
                "risk_level": "L2_HIGH_WRITE",
                "action": "CLARIFY",
                "args": {
                    **({"orderNo": order_no} if order_no else {}),
                    "candidateAmountsCents": amount_candidates,
                    "reason": text[:160],
                },
                "missing_fields": ["amountCents"],
                "clarification_message": (
                    f"检测到多笔候选退款金额（{formatted}），为避免资金误操作，暂未创建退款审批。"
                    f"请明确本次需要退款的唯一金额与订单号后重新提交。"
                ),
                "summary": f"退款金额存在歧义（候选：{formatted}），待客户澄清",
            }

        amount_cents = amount_candidates[0] if len(amount_candidates) == 1 else None
        args: dict[str, Any] = {"reason": text[:160]}
        missing: list[str] = []
        if order_no:
            args["orderNo"] = order_no
        else:
            missing.append("orderNo")
        if amount_cents and amount_cents > 0:
            args["amountCents"] = amount_cents
        else:
            missing.append("amountCents")

        # Only trigger L2 refund workflow when the customer provides an order number or explicit refund amount
        if order_no or amount_cents:
            return {
                "tool_name": "refund_order",
                "risk_level": "L2_HIGH_WRITE",
                "action": "EXECUTE",
                "args": args,
                "missing_fields": missing,
                "summary": f"申请订单 {order_no or '(未提供)'} 退款 {amount_cents or 0} 分",
            }

    # 2. L2: reset_api_key (skip if negated)
    has_reset_verb = any(k in lowered for k in ["重置", "吊销", "轮换", "重新生成"])
    has_key_noun = any(k in lowered for k in ["api key", "apikey", "密钥"]) or bool(AK_SK_RE.search(text))
    if has_reset_verb and has_key_noun and not RESET_KEY_NEGATION_RE.search(text) and (
        app_id or "帮我" in text or "申请" in text or "立即" in text
    ):
        args = {"reason": text[:160]}
        missing = []
        if app_id:
            args["appId"] = app_id
        else:
            missing.append("appId")
        return {
            "tool_name": "reset_api_key",
            "risk_level": "L2_HIGH_WRITE",
            "action": "EXECUTE",
            "args": args,
            "missing_fields": missing,
            "summary": f"申请重置应用 {app_id or '(未提供)'} 的 API Key",
        }

    # 3. L2: upgrade_api_quota (distinguish target vs delta, parse full numbers, check business limits)
    has_upgrade_verb = any(
        k in lowered for k in ["扩容", "升配", "临时提升", "提升配额", "增加配额", "提高qps", "增加", "提升到", "提高到", "升级到", "调到"]
    )
    has_quota_noun = any(k in lowered for k in ["qps", "配额", "日限额", "日调用"])
    if has_upgrade_verb and has_quota_noun and not UPGRADE_NEGATION_RE.search(text):
        qps_target_match = QPS_TARGET_RE.search(text)
        daily_target_match = DAILY_TARGET_RE.search(text)
        if qps_target_match or daily_target_match:
            target_qps = int(qps_target_match.group(1)) if qps_target_match else None
            target_daily = int(daily_target_match.group(1)) if daily_target_match else None
            parts = []
            if target_qps is not None:
                parts.append(f"目标 QPS {target_qps}")
            if target_daily is not None:
                parts.append(f"目标日配额 {target_daily}")
            return {
                "tool_name": "upgrade_api_quota",
                "risk_level": "L2_HIGH_WRITE",
                "action": "CLARIFY",
                "args": {
                    **({"appId": app_id} if app_id else {}),
                    **({"targetQpsLimit": target_qps} if target_qps is not None else {}),
                    **({"targetDailyLimit": target_daily} if target_daily is not None else {}),
                    "reason": text[:160],
                },
                "missing_fields": ["addQpsLimit/addDailyLimit"],
                "clarification_message": (
                    f"您表达的是目标配额（{'、'.join(parts)}），而非新增额度。为避免按目标值误扩容，"
                    f"暂未提交审批。请告知应用 ID 及需要「增加」的具体 QPS/日配额数值，或回复「转人工」处理。"
                ),
                "summary": f"识别到目标配额表述（{'、'.join(parts)}），需确认增量",
            }

        m_qps = QPS_DELTA_RE.search(text) or QPS_BARE_RE.search(text)
        m_daily = DAILY_DELTA_RE.search(text) or DAILY_ALT_RE.search(text)
        if app_id or m_qps or m_daily:
            add_qps = int(m_qps.group(1)) if m_qps else 0
            add_daily = int(m_daily.group(1)) if m_daily else 0

            args = {
                "addQpsLimit": add_qps,
                "addDailyLimit": add_daily,
                "reason": text[:160],
            }
            missing = []
            if app_id:
                args["appId"] = app_id
            else:
                missing.append("appId")
            if add_qps <= 0 and add_daily <= 0:
                missing.append("addQpsLimit/addDailyLimit")

            # Check business range after parsing full integer
            if add_qps > MAX_ADD_QPS_LIMIT or add_daily > MAX_ADD_DAILY_LIMIT:
                over_details = []
                if add_qps > MAX_ADD_QPS_LIMIT:
                    over_details.append(f"QPS 增量 {add_qps} 超出单次上限 {MAX_ADD_QPS_LIMIT}")
                if add_daily > MAX_ADD_DAILY_LIMIT:
                    over_details.append(f"日配额增量 {add_daily} 超出单次上限 {MAX_ADD_DAILY_LIMIT}")
                return {
                    "tool_name": "upgrade_api_quota",
                    "risk_level": "L2_HIGH_WRITE",
                    "action": "CLARIFY",
                    "args": args,
                    "missing_fields": missing,
                    "out_of_range": True,
                    "clarification_message": (
                        f"您的扩容申请超出自助审批业务范围（{'；'.join(over_details)}），系统未创建审批单。"
                        f"请调低单次申请增量，或回复「转人工」由专属架构师评估处理。"
                    ),
                    "summary": f"扩容增量超限：{'；'.join(over_details)}",
                }

            return {
                "tool_name": "upgrade_api_quota",
                "risk_level": "L2_HIGH_WRITE",
                "action": "EXECUTE",
                "args": args,
                "missing_fields": missing,
                "summary": f"申请应用 {app_id or '(未提供)'} 扩容 QPS +{add_qps} / 日配额 +{add_daily}",
            }

    # 4. L1: query_order
    if order_no or any(k in lowered for k in ["查订单", "查询订单", "订单状态", "我的订单", "订单详情", "最近订单", "核对账单", "查账单"]):
        args = {}
        if order_no:
            args["orderNo"] = order_no
        return {
            "tool_name": "query_order",
            "risk_level": "L1_READ",
            "action": "EXECUTE",
            "args": args,
            "missing_fields": [],
            "summary": f"查询订单 {order_no or '最近 5 笔'}",
        }

    # 5. L1: query_api_quota
    if any(k in lowered for k in ["查配额", "查询配额", "qps用量", "qps 用量", "api配额", "api 配额", "剩余配额", "配额情况", "配额用量"]):
        args = {}
        if app_id:
            args["appId"] = app_id
        return {
            "tool_name": "query_api_quota",
            "risk_level": "L1_READ",
            "action": "EXECUTE",
            "args": args,
            "missing_fields": [],
            "summary": f"查询应用 {app_id or '全部'} API 配额",
        }

    return None
