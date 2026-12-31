#!/usr/bin/env python3
"""
Bench 3: SLA Breach Auto-Escalation + AI-Engine Unavailable Graceful Degradation Verification.

Usage:
    cd ai-engine && uv run python ../bench/bench_sla_and_degrade.py
    cd ai-engine && uv run python ../bench/bench_sla_and_degrade.py --degrade-check
"""

import argparse
import asyncio
import json
import os
import sys
import time
from pathlib import Path
from typing import Any

import httpx
import psycopg
import redis.asyncio as aioredis

ROOT_DIR = Path(__file__).resolve().parents[1]
AI_ENGINE_DIR = ROOT_DIR / "ai-engine"
if str(AI_ENGINE_DIR) not in sys.path:
    sys.path.insert(0, str(AI_ENGINE_DIR))

from app.config import get_settings  # noqa: E402

JAVA_BASE = os.environ.get("JAVA_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
AI_BASE = os.environ.get("AI_ENGINE_BASE_URL", "http://127.0.0.1:8000").rstrip("/")
PASSWORD = os.environ.get("DESKPILOT_DEMO_PASSWORD", "DeskPilot@2026")
WARN_ZSET_KEY = "deskpilot:sla:warn"
BREACH_ZSET_KEY = "deskpilot:sla:breach"


async def login(client: httpx.AsyncClient, tenant_code: str, identifier: str) -> str:
    resp = await client.post(
        f"{JAVA_BASE}/api/v1/auth/login",
        json={"tenantCode": tenant_code, "identifier": identifier, "password": PASSWORD},
    )
    resp.raise_for_status()
    return resp.json()["data"]["accessToken"]


async def check_ai_reachable(client: httpx.AsyncClient) -> bool:
    try:
        resp = await client.get(f"{AI_BASE}/health", timeout=2.0)
        return resp.status_code == 200
    except Exception:
        return False


async def run_benchmark(degrade_check: bool) -> dict[str, Any]:
    settings = get_settings()
    redis_client = aioredis.from_url(settings.redis_url, decode_responses=True)
    created_ticket_ids: list[int] = []
    redis_members_to_clean: list[str] = []

    async with httpx.AsyncClient(timeout=20.0) as client:
        cust_token = await login(client, "yunfan", "customer_lin")
        agent_token = await login(client, "yunfan", "agent_chen")
        admin_token = await login(client, "yunfan", "admin_yunfan")

        try:
            # =========================================================================
            # Experiment A: SLA Warning + Breach Auto-Escalation to L2 Skill Group
            # =========================================================================
            r = await client.post(
                f"{JAVA_BASE}/api/v1/portal/tickets",
                headers={"Authorization": f"Bearer {cust_token}"},
                json={
                    "title": "[BENCH-SLA] 紧急 SLA 超时升级取证工单",
                    "description": "验证 Redis ZSet 扫描自动标记 SLA 预警/违约并升级至二线技能组",
                    "category": "API_INTEGRATION",
                    "priority": "P1",
                    "requestHuman": True,
                },
            )
            r.raise_for_status()
            sla_ticket = r.json()["data"]
            sla_tid = int(sla_ticket["id"])
            created_ticket_ids.append(sla_tid)

            # Query expected escalation_group_id for Yunfan P1 policy
            with psycopg.connect(settings.postgres_dsn) as conn:
                with conn.cursor() as cur:
                    cur.execute(
                        "SELECT escalation_group_id FROM sla_policy WHERE tenant_id = 1 AND priority = 'P1' LIMIT 1"
                    )
                    esc_row = cur.fetchone()
                    expected_esc_group_id = int(esc_row[0]) if esc_row and esc_row[0] is not None else None
                    # Set due timestamps in the past so scheduled scan triggers warn & breach immediately
                    cur.execute(
                        """
                        UPDATE tkt_ticket
                        SET first_response_due_at = NOW() - INTERVAL '5 minutes',
                            resolve_due_at = NOW() - INTERVAL '1 minute',
                            first_responded_at = NULL,
                            sla_warned = FALSE,
                            sla_breached = FALSE,
                            sla_escalated = FALSE
                        WHERE id = %s
                        """,
                        (sla_tid,),
                    )
                conn.commit()

            past_score = int(time.time()) - 10
            frt_member = f"1:{sla_tid}:FRT"
            ttr_member = f"1:{sla_tid}:TTR"
            redis_members_to_clean.extend([frt_member, ttr_member])
            await redis_client.zadd(WARN_ZSET_KEY, {frt_member: past_score, ttr_member: past_score})
            await redis_client.zadd(BREACH_ZSET_KEY, {frt_member: past_score, ttr_member: past_score})

            t0 = time.perf_counter()
            sla_state: dict[str, Any] = {}
            deadline = time.time() + 15.0
            while time.time() < deadline:
                with psycopg.connect(settings.postgres_dsn) as conn:
                    with conn.cursor() as cur:
                        cur.execute(
                            """
                            SELECT sla_warned, sla_breached, sla_escalated, skill_group_id
                            FROM tkt_ticket WHERE id = %s
                            """,
                            (sla_tid,),
                        )
                        row = cur.fetchone()
                        cur.execute(
                            """
                            SELECT COUNT(*) FROM tkt_event_log
                            WHERE ticket_id = %s AND event_type IN ('SLA_WARNED', 'SLA_BREACHED', 'SLA_ESCALATED')
                            """,
                            (sla_tid,),
                        )
                        ev_cnt = int(cur.fetchone()[0])
                if row and row[0] and row[1]:
                    sla_state = {
                        "sla_warned": bool(row[0]),
                        "sla_breached": bool(row[1]),
                        "sla_escalated": bool(row[2]),
                        "final_skill_group_id": int(row[3]) if row[3] is not None else None,
                        "expected_escalation_group_id": expected_esc_group_id,
                        "sla_audit_event_count": ev_cnt,
                        "escalation_latency_ms": round((time.perf_counter() - t0) * 1000.0, 2),
                    }
                    break
                await asyncio.sleep(0.5)

            assert sla_state.get("sla_warned") is True, f"SLA warn did not trigger: {sla_state}"
            assert sla_state.get("sla_breached") is True, f"SLA breach did not trigger: {sla_state}"
            if expected_esc_group_id is not None:
                assert sla_state.get("final_skill_group_id") == expected_esc_group_id, (
                    f"Expected escalation to group {expected_esc_group_id}, got {sla_state}"
                )

            # =========================================================================
            # Experiment B: Full Human Core Lifecycle (works 100% even when AI Engine is DOWN)
            # =========================================================================
            ai_reachable = await check_ai_reachable(client)
            steps_total = 0
            steps_passed = 0
            server_5xx = 0

            def record(resp: httpx.Response) -> None:
                nonlocal steps_total, steps_passed, server_5xx
                steps_total += 1
                if 200 <= resp.status_code < 300:
                    steps_passed += 1
                if resp.status_code >= 500:
                    server_5xx += 1
                resp.raise_for_status()

            # 1. Create ticket
            r_create = await client.post(
                f"{JAVA_BASE}/api/v1/portal/tickets",
                headers={"Authorization": f"Bearer {cust_token}"},
                json={
                    "title": "[BENCH-DEGRADE] AI 降级核心人工闭环验证",
                    "description": "验证 AI 引擎不可用时工单全流程 100% 可用且无 500 报错",
                    "category": "API_INTEGRATION",
                    "priority": "P2",
                    "requestHuman": False,
                },
            )
            record(r_create)
            d_ticket = r_create.json()["data"]
            d_tid = int(d_ticket["id"])
            created_ticket_ids.append(d_tid)

            # 2. Takeover / Claim
            if d_ticket["ownerMode"] == "AI_AUTO":
                r_own = await client.post(
                    f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/takeover",
                    headers={"Authorization": f"Bearer {agent_token}"},
                )
            else:
                r_own = await client.post(
                    f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/claim",
                    headers={"Authorization": f"Bearer {agent_token}"},
                    json={"version": d_ticket["version"]},
                )
            record(r_own)

            # 3. Public reply
            r_pub = await client.post(
                f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/messages",
                headers={"Authorization": f"Bearer {agent_token}"},
                json={"visibility": "PUBLIC", "content": "坐席已接管，正在为您处理，请稍候。"},
            )
            record(r_pub)

            # 4. Internal note
            r_note = await client.post(
                f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/messages",
                headers={"Authorization": f"Bearer {agent_token}"},
                json={"visibility": "INTERNAL_NOTE", "content": "内部排查记录：AI 降级演练期间人工无缝兜底。"},
            )
            record(r_note)

            # 5. Resolve
            r_res = await client.post(
                f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/resolve",
                headers={"Authorization": f"Bearer {agent_token}"},
                json={"resolutionNote": "人工已解决"},
            )
            record(r_res)

            # 6. Customer CSAT
            r_csat = await client.post(
                f"{JAVA_BASE}/api/v1/portal/tickets/{d_tid}/csat",
                headers={"Authorization": f"Bearer {cust_token}"},
                json={"score": 5, "comment": "降级期间人工响应非常及时"},
            )
            record(r_csat)

            # 7. Close
            r_close = await client.post(
                f"{JAVA_BASE}/api/v1/agent/tickets/{d_tid}/close",
                headers={"Authorization": f"Bearer {agent_token}"},
                json={"closeReason": "压测闭环完成"},
            )
            record(r_close)

            # 8. Admin analytics dashboard
            r_dash = await client.get(
                f"{JAVA_BASE}/api/v1/admin/analytics/dashboard",
                headers={"Authorization": f"Bearer {admin_token}"},
            )
            record(r_dash)

            assert steps_passed == steps_total and server_5xx == 0

            return {
                "experiment_a_sla_escalation": sla_state,
                "experiment_b_ai_degrade_resilience": {
                    "degrade_check_mode": degrade_check,
                    "ai_engine_reachable_during_test": ai_reachable,
                    "core_workflow_steps_total": steps_total,
                    "core_workflow_steps_passed": steps_passed,
                    "success_rate_pct": round((steps_passed * 100.0) / steps_total, 2),
                    "http_5xx_errors": server_5xx,
                },
            }
        finally:
            if redis_members_to_clean:
                await redis_client.zrem(WARN_ZSET_KEY, *redis_members_to_clean)
                await redis_client.zrem(BREACH_ZSET_KEY, *redis_members_to_clean)
            await redis_client.aclose()
            if created_ticket_ids:
                with psycopg.connect(settings.postgres_dsn) as conn:
                    with conn.cursor() as cur:
                        cur.execute("DELETE FROM ai_qa_audit WHERE ticket_id = ANY(%s)", (created_ticket_ids,))
                        cur.execute("DELETE FROM ai_trace_spans WHERE ticket_id = ANY(%s)", (created_ticket_ids,))
                        cur.execute(
                            "DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ANY(%s)",
                            (created_ticket_ids,),
                        )
                        cur.execute("DELETE FROM tkt_ticket WHERE id = ANY(%s)", (created_ticket_ids,))
                    conn.commit()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="DeskPilot SLA & AI Degradation Benchmark")
    parser.add_argument("--degrade-check", action="store_true", help="Record AI unavailable degradation check")
    args = parser.parse_args()
    out = asyncio.run(run_benchmark(degrade_check=args.degrade_check))
    print(json.dumps(out, ensure_ascii=False, indent=2))
