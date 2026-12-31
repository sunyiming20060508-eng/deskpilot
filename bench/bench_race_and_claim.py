#!/usr/bin/env python3
"""
Bench 1: High-Concurrency Ticket Claim Optimistic Lock + AI/Human assignment_epoch Race Guard.

Usage:
    cd ai-engine && uv run python ../bench/bench_race_and_claim.py
"""

import asyncio
import json
import math
import os
import re
import sys
import time
from pathlib import Path
from typing import Any

import httpx
import psycopg

ROOT_DIR = Path(__file__).resolve().parents[1]
AI_ENGINE_DIR = ROOT_DIR / "ai-engine"
if str(AI_ENGINE_DIR) not in sys.path:
    sys.path.insert(0, str(AI_ENGINE_DIR))

from app.config import get_settings  # noqa: E402
from app.security.hmac_auth import InternalHmacAuth  # noqa: E402

JAVA_BASE = os.environ.get("JAVA_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
PASSWORD = os.environ.get("DESKPILOT_DEMO_PASSWORD", "DeskPilot@2026")


async def login(client: httpx.AsyncClient, tenant_code: str, identifier: str) -> str:
    resp = await client.post(
        f"{JAVA_BASE}/api/v1/auth/login",
        json={"tenantCode": tenant_code, "identifier": identifier, "password": PASSWORD},
    )
    resp.raise_for_status()
    return resp.json()["data"]["accessToken"]


async def read_prometheus_counter(client: httpx.AsyncClient, metric_name: str, admin_token: str) -> float:
    resp = await client.get(
        f"{JAVA_BASE}/actuator/prometheus",
        headers={"Authorization": f"Bearer {admin_token}"},
    )
    resp.raise_for_status()
    pattern = re.compile(rf"^{re.escape(metric_name)}(?:\{{[^}}]*\}})?\s+([0-9.eE+-]+)$", re.MULTILINE)
    matches = pattern.findall(resp.text)
    if not matches:
        return 0.0
    return sum(float(m) for m in matches)


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    s = sorted(values)
    idx = min(len(s) - 1, max(0, math.ceil(p * len(s)) - 1))
    return round(s[idx], 2)


async def run_benchmark() -> dict[str, Any]:
    settings = get_settings()
    hmac_auth = InternalHmacAuth(settings.internal_hmac_secret, settings.internal_hmac_allowed_skew_seconds)
    created_ticket_ids: list[int] = []

    async with httpx.AsyncClient(timeout=20.0) as client:
        cust_token = await login(client, "yunfan", "customer_lin")
        # Use multiple Yunfan staff accounts for concurrent claiming
        agent_tokens = [
            await login(client, "yunfan", "agent_chen"),
            await login(client, "yunfan", "supervisor_xu"),
            await login(client, "yunfan", "admin_yunfan"),
        ]

        try:
            # =========================================================================
            # Experiment A: 10 tickets x 20 concurrent claim requests (200 total)
            # =========================================================================
            claim_ticket_count = 10
            concurrency_per_ticket = 20
            claim_latencies_ms: list[float] = []
            total_200 = 0
            total_409 = 0
            other_statuses: list[int] = []
            double_assigned = 0

            for i in range(claim_ticket_count):
                r = await client.post(
                    f"{JAVA_BASE}/api/v1/portal/tickets",
                    headers={"Authorization": f"Bearer {cust_token}"},
                    json={
                        "title": f"[BENCH-CLAIM-{i+1}] 并发抢单压测工单",
                        "description": "测试乐观锁并发抢单零双分配",
                        "category": "API_INTEGRATION",
                        "priority": "P2",
                        "requestHuman": True,
                    },
                )
                r.raise_for_status()
                t = r.json()["data"]
                tid = int(t["id"])
                version = int(t["version"])
                created_ticket_ids.append(tid)

                # Reset assignee_id to NULL if auto-assigned so all 20 workers race on an unassigned queued ticket
                with psycopg.connect(settings.postgres_dsn) as conn:
                    with conn.cursor() as cur:
                        cur.execute(
                            "UPDATE tkt_ticket SET assignee_id = NULL, status = 'QUEUED', owner_mode = 'HUMAN' WHERE id = %s",
                            (tid,),
                        )
                    conn.commit()

                async def do_claim(worker_idx: int, ticket_id: int = tid, ver: int = version) -> tuple[int, float]:
                    tok = agent_tokens[worker_idx % len(agent_tokens)]
                    t0 = time.perf_counter()
                    resp = await client.post(
                        f"{JAVA_BASE}/api/v1/agent/tickets/{ticket_id}/claim",
                        headers={"Authorization": f"Bearer {tok}"},
                        json={"version": ver},
                    )
                    ms = (time.perf_counter() - t0) * 1000.0
                    return (resp.status_code, ms)

                results = await asyncio.gather(*(do_claim(w) for w in range(concurrency_per_ticket)))
                ok_this = sum(1 for code, _ in results if code == 200)
                conflict_this = sum(1 for code, _ in results if code == 409)
                for code, ms in results:
                    claim_latencies_ms.append(ms)
                    if code not in (200, 409):
                        other_statuses.append(code)
                if ok_this != 1:
                    double_assigned += 1
                total_200 += ok_this
                total_409 += conflict_this

            assert total_200 == claim_ticket_count, f"Expected {claim_ticket_count} successes, got {total_200}"
            assert total_409 == claim_ticket_count * (concurrency_per_ticket - 1), (
                f"Expected {claim_ticket_count * (concurrency_per_ticket - 1)} 409 conflicts, got {total_409}"
            )
            assert double_assigned == 0, f"Detected {double_assigned} double-assigned tickets!"

            # =========================================================================
            # Experiment B: 10 AI_AUTO tickets -> Human Takeover -> Stale Epoch AI Callback
            # =========================================================================
            epoch_ticket_count = 10
            prom_before = await read_prometheus_counter(client, "deskpilot_ai_race_dropped_total", agent_tokens[2])
            stale_dropped_count = 0
            copilot_draft_count = 0
            customer_conflict_replies = 0

            for i in range(epoch_ticket_count):
                r = await client.post(
                    f"{JAVA_BASE}/api/v1/portal/tickets",
                    headers={"Authorization": f"Bearer {cust_token}"},
                    json={
                        "title": f"[BENCH-EPOCH-{i+1}] AI与人工接管防撞车压测",
                        "description": "测试 assignment_epoch 过期 AI 回调自动降级为 COPILOT_DRAFT",
                        "category": "API_INTEGRATION",
                        "priority": "P2",
                        "requestHuman": False,
                    },
                )
                r.raise_for_status()
                t = r.json()["data"]
                tid = int(t["id"])
                created_ticket_ids.append(tid)

                # Snapshot the real pending turn. Run with an isolated DB and no AI consumer.
                with psycopg.connect(settings.postgres_dsn) as conn:
                    turn = conn.execute(
                        "SELECT tenant_id, assignment_epoch, pending_customer_msg_seq "
                        "FROM tkt_ticket WHERE id = %s AND owner_mode = 'AI_AUTO' "
                        "AND status = 'AI_HANDLING' AND pending_customer_msg_seq IS NOT NULL",
                        (tid,),
                    ).fetchone()
                if not turn:
                    raise RuntimeError(f"Ticket {tid} has no pending AI turn; check routing and worker isolation")
                tenant_id, epoch, msg_seq = turn

                tk_resp = await client.post(
                    f"{JAVA_BASE}/api/v1/agent/tickets/{tid}/takeover",
                    headers={"Authorization": f"Bearer {agent_tokens[0]}"},
                )
                tk_resp.raise_for_status()
                assert int(tk_resp.json()["data"]["assignmentEpoch"]) == epoch + 1

                # Delayed AI callback arrives for the captured turn
                cb_path = f"/api/v1/internal/tickets/{tid}/ai-reply"
                cb_body = json.dumps(
                    {
                        "expectedEpoch": epoch,
                        "expectedMsgSeq": msg_seq,
                        "content": f"延迟到达的 AI 自动回复 #{i+1}（应被 epoch 门控拦截降级）",
                        "citations": [],
                        "traceId": f"bench-epoch-{i+1}",
                    },
                    ensure_ascii=False,
                )
                cb_headers = hmac_auth.build_headers("POST", cb_path, tenant_id, cb_body)
                cb_headers["Content-Type"] = "application/json"
                cb_resp = await client.post(f"{JAVA_BASE}{cb_path}", content=cb_body.encode("utf-8"), headers=cb_headers)
                cb_resp.raise_for_status()
                cb_data = cb_resp.json()["data"]

                if cb_data.get("deliveredToCustomer") is False:
                    stale_dropped_count += 1
                else:
                    customer_conflict_replies += 1
                if cb_data.get("visibility") == "COPILOT_DRAFT":
                    copilot_draft_count += 1

            prom_after = await read_prometheus_counter(client, "deskpilot_ai_race_dropped_total", agent_tokens[2])
            prom_delta = int(round(prom_after - prom_before))

            assert stale_dropped_count == epoch_ticket_count
            assert copilot_draft_count == epoch_ticket_count
            assert customer_conflict_replies == 0
            assert prom_delta == epoch_ticket_count, f"Expected Prometheus delta={epoch_ticket_count}, got {prom_delta}"

            return {
                "experiment_a_concurrent_claim": {
                    "tickets": claim_ticket_count,
                    "concurrency_per_ticket": concurrency_per_ticket,
                    "total_requests": claim_ticket_count * concurrency_per_ticket,
                    "http_200_success": total_200,
                    "http_409_conflict": total_409,
                    "other_statuses": len(other_statuses),
                    "double_assigned_tickets": double_assigned,
                    "p50_latency_ms": percentile(claim_latencies_ms, 0.50),
                    "p95_latency_ms": percentile(claim_latencies_ms, 0.95),
                },
                "experiment_b_epoch_race_guard": {
                    "tickets": epoch_ticket_count,
                    "stale_callbacks_intercepted": stale_dropped_count,
                    "degraded_to_copilot_draft": copilot_draft_count,
                    "customer_visible_conflict_replies": customer_conflict_replies,
                    "prometheus_metric": "deskpilot_ai_race_dropped_total",
                    "prometheus_delta": prom_delta,
                },
            }
        finally:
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
    out = asyncio.run(run_benchmark())
    print(json.dumps(out, ensure_ascii=False, indent=2))
