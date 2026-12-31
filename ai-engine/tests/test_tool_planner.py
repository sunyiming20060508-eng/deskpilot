import pytest

from app.graphs.l1_triage_graph import run_l1_triage
from app.graphs.tool_planner import plan_tool_call


@pytest.mark.parametrize(
    ("query", "expected_tool", "expected_action", "expected_args", "expected_missing", "creates_approval"),
    [
        (
            "订单 YF-ORD-20260401-001，等待 15 分钟，申请退款 100 元",
            "refund_order",
            "EXECUTE",
            {"orderNo": "YF-ORD-20260401-001", "amountCents": 10000},
            [],
            True,
        ),
        (
            "订单 YF-ORD-20260401-001，不要退款 100 元，只核对账单",
            "query_order",
            "EXECUTE",
            {"orderNo": "YF-ORD-20260401-001"},
            [],
            False,
        ),
        (
            "请给订单YF-ORD-20260401-001退款100元",
            "refund_order",
            "EXECUTE",
            {"orderNo": "YF-ORD-20260401-001", "amountCents": 10000},
            [],
            True,
        ),
        (
            "应用 app_demo_01 申请退款 19.99 元，订单 YF-ORD-20260401-009",
            "refund_order",
            "EXECUTE",
            {"orderNo": "YF-ORD-20260401-009", "amountCents": 1999},
            [],
            True,
        ),
        (
            "服务评 5 分，订单 YF-ORD-20260401-002 申请退款 200 元",
            "refund_order",
            "EXECUTE",
            {"orderNo": "YF-ORD-20260401-002", "amountCents": 20000},
            [],
            True,
        ),
        (
            "请给应用 app_demo_01 增加 12000 QPS",
            "upgrade_api_quota",
            "CLARIFY",
            {"appId": "app_demo_01", "addQpsLimit": 12000, "addDailyLimit": 0},
            [],
            False,
        ),
        (
            "请把应用 app_demo_01 提升到 500 QPS",
            "upgrade_api_quota",
            "CLARIFY",
            {"appId": "app_demo_01", "targetQpsLimit": 500},
            ["addQpsLimit/addDailyLimit"],
            False,
        ),
        (
            "订单 YF-ORD-20260401-001 原价 200 元，请帮我退款 100 元",
            "refund_order",
            "CLARIFY",
            {"orderNo": "YF-ORD-20260401-001", "candidateAmountsCents": [20000, 10000]},
            ["amountCents"],
            False,
        ),
        (
            "请给应用 app_demo_01 扩容 50 QPS",
            "upgrade_api_quota",
            "EXECUTE",
            {"appId": "app_demo_01", "addQpsLimit": 50, "addDailyLimit": 0},
            [],
            True,
        ),
    ],
)
def test_plan_tool_call_table_driven(
    query: str,
    expected_tool: str,
    expected_action: str,
    expected_args: dict,
    expected_missing: list[str],
    creates_approval: bool,
):
    plan = plan_tool_call(query)
    assert plan is not None
    assert plan["tool_name"] == expected_tool
    assert plan["action"] == expected_action
    assert plan["missing_fields"] == expected_missing
    for key, val in expected_args.items():
        assert plan["args"].get(key) == val

    will_create_approval = (
        plan["risk_level"] == "L2_HIGH_WRITE"
        and plan["action"] == "EXECUTE"
        and len(plan["missing_fields"]) == 0
    )
    assert will_create_approval is creates_approval


@pytest.mark.asyncio
async def test_l1_triage_respects_tool_planner_clarify_and_negation():
    # 1. Negation must NOT trigger L2 approval; routes to L1 query_order
    res_neg = await run_l1_triage(
        tenant_id=1,
        ticket_id=99001,
        expected_epoch=1,
        raw_query="订单 YF-ORD-20260401-001，不要退款 100 元，只核对账单",
        category="BILLING_REFUND",
        enable_java_callback=False,
    )
    assert res_neg["tool_plan"]["tool_name"] == "query_order"
    assert res_neg["final_action"] == "REPLIED"

    # 2. Out-of-range QPS (12000) must NOT trigger approval and must report full 12000
    res_qps = await run_l1_triage(
        tenant_id=1,
        ticket_id=99002,
        expected_epoch=1,
        raw_query="请给应用 app_demo_01 增加 12000 QPS",
        category="QUOTA_SUBSCRIPTION",
        enable_java_callback=False,
    )
    assert res_qps["tool_plan"]["action"] == "CLARIFY"
    assert res_qps["tool_plan"]["args"]["addQpsLimit"] == 12000
    assert res_qps["final_action"] == "REPLIED"
    assert "12000" in res_qps["draft_answer"]

    # 3. Target QPS ("提升到 500 QPS") must clarify instead of creating approval
    res_target = await run_l1_triage(
        tenant_id=1,
        ticket_id=99003,
        expected_epoch=1,
        raw_query="请把应用 app_demo_01 提升到 500 QPS",
        category="QUOTA_SUBSCRIPTION",
        enable_java_callback=False,
    )
    assert res_target["tool_plan"]["action"] == "CLARIFY"
    assert res_target["final_action"] == "REPLIED"
    assert "目标" in res_target["draft_answer"]

    # 4. Two candidate refund amounts must clarify instead of creating approval
    res_ambig = await run_l1_triage(
        tenant_id=1,
        ticket_id=99004,
        expected_epoch=1,
        raw_query="订单 YF-ORD-20260401-001 原价 200 元，请帮我退款 100 元",
        category="BILLING_REFUND",
        enable_java_callback=False,
    )
    assert res_ambig["tool_plan"]["action"] == "CLARIFY"
    assert res_ambig["final_action"] == "REPLIED"
    assert "候选" in res_ambig["draft_answer"]
