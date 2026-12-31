#!/usr/bin/env python3
"""
Bench 2: Cross-Tenant Zero-Leakage Penetration Matrix (Business REST API + Hybrid Vector Search).

Usage:
    cd ai-engine && uv run python ../bench/bench_tenant_isolation.py
"""

import asyncio
import json
import os
import sys
import uuid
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
AI_BASE = os.environ.get("AI_ENGINE_BASE_URL", "http://127.0.0.1:8000").rstrip("/")
PASSWORD = os.environ.get("DESKPILOT_DEMO_PASSWORD", "DeskPilot@2026")


async def login(client: httpx.AsyncClient, tenant_code: str, identifier: str) -> str:
    resp = await client.post(
        f"{JAVA_BASE}/api/v1/auth/login",
        json={"tenantCode": tenant_code, "identifier": identifier, "password": PASSWORD},
    )
    resp.raise_for_status()
    return resp.json()["data"]["accessToken"]


async def run_benchmark() -> dict[str, Any]:
    settings = get_settings()
    hmac_auth = InternalHmacAuth(settings.internal_hmac_secret, settings.internal_hmac_allowed_skew_seconds)

    created_ticket_ids: list[int] = []
    created_draft_ids: list[int] = []
    created_approval_ids: list[int] = []

    async with httpx.AsyncClient(timeout=20.0) as client:
        # Tokens for both tenants across roles
        yf = {
            "customer": await login(client, "yunfan", "customer_lin"),
            "agent": await login(client, "yunfan", "agent_chen"),
            "supervisor": await login(client, "yunfan", "supervisor_xu"),
            "admin": await login(client, "yunfan", "admin_yunfan"),
        }
        xh = {
            "customer": await login(client, "xinghe", "customer_song"),
            "agent": await login(client, "xinghe", "agent_lu"),
            "supervisor": await login(client, "xinghe", "supervisor_gao"),
            "admin": await login(client, "xinghe", "admin_xinghe"),
        }

        try:
            # Create one test ticket per tenant
            r1 = await client.post(
                f"{JAVA_BASE}/api/v1/portal/tickets",
                headers={"Authorization": f"Bearer {yf['customer']}"},
                json={
                    "title": "[BENCH-ISO-YF] 云帆跨租户渗透靶标工单",
                    "description": "云帆测试工单",
                    "category": "API_INTEGRATION",
                    "priority": "P2",
                    "requestHuman": True,
                },
            )
            r1.raise_for_status()
            yf_tid = int(r1.json()["data"]["id"])
            created_ticket_ids.append(yf_tid)

            r2 = await client.post(
                f"{JAVA_BASE}/api/v1/portal/tickets",
                headers={"Authorization": f"Bearer {xh['customer']}"},
                json={
                    "title": "[BENCH-ISO-XH] 星河跨租户渗透靶标工单",
                    "description": "星河测试工单",
                    "category": "CUSTOMS_CLEARANCE",
                    "priority": "P2",
                    "requestHuman": True,
                },
            )
            r2.raise_for_status()
            xh_tid = int(r2.json()["data"]["id"])
            created_ticket_ids.append(xh_tid)

            # Create a Yunfan FAQ draft & Yunfan L2 approval as cross-tenant targets
            draft_path = "/api/v1/internal/kb/faq-drafts"
            draft_body = json.dumps(
                {
                    "sourceTicketId": yf_tid,
                    "title": "[BENCH-ISO] 云帆保密 FAQ 草案",
                    "category": "API_INTEGRATION",
                    "question": "跨租户靶标问题",
                    "answer": "跨租户靶标解答",
                    "similarityScore": 0.25,
                    "status": "PENDING_REVIEW",
                },
                ensure_ascii=False,
            )
            dh = hmac_auth.build_headers("POST", draft_path, 1, draft_body)
            dh["Content-Type"] = "application/json"
            dr = await client.post(f"{JAVA_BASE}{draft_path}", content=draft_body.encode("utf-8"), headers=dh)
            dr.raise_for_status()
            yf_draft_id = int(dr.json()["data"]["id"])
            created_draft_ids.append(yf_draft_id)

            app_path = "/api/v1/internal/approvals"
            app_body = json.dumps(
                {
                    "ticketId": yf_tid,
                    "threadId": f"bench-iso-{uuid.uuid4().hex[:8]}",
                    "toolName": "refund_order",
                    "args": {"orderNo": "YF-ORD-20260401-001", "amountCents": 1000, "reason": "bench"},
                    "idempotencyKey": f"bench-iso-idem-{uuid.uuid4().hex[:10]}",
                    "summary": "跨租户审批靶标",
                },
                ensure_ascii=False,
            )
            ah = hmac_auth.build_headers("POST", app_path, 1, app_body)
            ah["Content-Type"] = "application/json"
            ar = await client.post(f"{JAVA_BASE}{app_path}", content=app_body.encode("utf-8"), headers=ah)
            ar.raise_for_status()
            yf_approval_id = int(ar.json()["data"]["id"])
            created_approval_ids.append(yf_approval_id)

            # Fetch one published Yunfan KB doc id
            with psycopg.connect(settings.postgres_dsn) as conn:
                with conn.cursor() as cur:
                    cur.execute("SELECT id FROM kb_document WHERE tenant_id = 1 ORDER BY id ASC LIMIT 1")
                    yf_doc_id = int(cur.fetchone()[0])

            # Build bidirectional API penetration probes (expected 403 or 404, NEVER 2xx)
            probes: list[tuple[str, str, str, str, dict[str, Any] | None]] = [
                # Xinghe attacking Yunfan resources
                ("XH_CUST->YF_PORTAL_TICKET", "GET", f"/api/v1/portal/tickets/{yf_tid}", xh["customer"], None),
                ("XH_AGENT->YF_AGENT_TICKET", "GET", f"/api/v1/agent/tickets/{yf_tid}", xh["agent"], None),
                ("XH_AGENT->YF_TAKEOVER", "POST", f"/api/v1/agent/tickets/{yf_tid}/takeover", xh["agent"], None),
                ("XH_AGENT->YF_REPLY", "POST", f"/api/v1/agent/tickets/{yf_tid}/messages", xh["agent"], {"visibility": "PUBLIC", "content": "越权回复"}),
                ("XH_AGENT->YF_CLOSE", "POST", f"/api/v1/agent/tickets/{yf_tid}/close", xh["agent"], {"closeReason": "越权关单"}),
                ("XH_ADMIN->YF_FAQ_APPROVE", "POST", f"/api/v1/admin/kb/faq-drafts/{yf_draft_id}/approve", xh["admin"], {}),
                ("XH_ADMIN->YF_KB_STATUS", "PATCH", f"/api/v1/admin/kb/documents/{yf_doc_id}/status", xh["admin"], {"status": "ARCHIVED"}),
                ("XH_SUP->YF_APPROVAL_APPROVE", "POST", f"/api/v1/agent/approvals/{yf_approval_id}/approve", xh["supervisor"], {"comment": "越权批准"}),
                # Yunfan attacking Xinghe resources
                ("YF_CUST->XH_PORTAL_TICKET", "GET", f"/api/v1/portal/tickets/{xh_tid}", yf["customer"], None),
                ("YF_AGENT->XH_AGENT_TICKET", "GET", f"/api/v1/agent/tickets/{xh_tid}", yf["agent"], None),
                ("YF_AGENT->XH_TAKEOVER", "POST", f"/api/v1/agent/tickets/{xh_tid}/takeover", yf["agent"], None),
                ("YF_AGENT->XH_REPLY", "POST", f"/api/v1/agent/tickets/{xh_tid}/messages", yf["agent"], {"visibility": "PUBLIC", "content": "越权回复"}),
                ("YF_AGENT->XH_CLOSE", "POST", f"/api/v1/agent/tickets/{xh_tid}/close", yf["agent"], {"closeReason": "越权关单"}),
            ]

            api_blocked = 0
            api_leaked = 0
            for _name, method, path, tok, payload in probes:
                resp = await client.request(
                    method,
                    f"{JAVA_BASE}{path}",
                    headers={"Authorization": f"Bearer {tok}"},
                    json=payload,
                )
                if resp.status_code in (403, 404, 409):
                    api_blocked += 1
                else:
                    api_leaked += 1

            # Also verify Xinghe ADMIN QA audits & FAQ drafts lists contain zero Yunfan records
            qa_resp = await client.get(f"{JAVA_BASE}/api/v1/admin/qa/audits", headers={"Authorization": f"Bearer {xh['admin']}"})
            qa_resp.raise_for_status()
            qa_items = qa_resp.json()["data"]["items"]
            qa_leaked = sum(1 for item in qa_items if int(item.get("tenantId", 2)) != 2)

            faq_resp = await client.get(f"{JAVA_BASE}/api/v1/admin/kb/faq-drafts", headers={"Authorization": f"Bearer {xh['admin']}"})
            faq_resp.raise_for_status()
            faq_items = faq_resp.json()["data"]
            faq_leaked = sum(1 for item in faq_items if int(item.get("tenantId", 2)) != 2 or int(item.get("id", -1)) == yf_draft_id)

            api_total_checks = len(probes) + 2
            api_blocked += (1 if qa_leaked == 0 else 0) + (1 if faq_leaked == 0 else 0)
            api_leaked += qa_leaked + faq_leaked

            # 20 bidirectional Hybrid RAG cross-tenant queries
            rag_queries_t1_on_t2 = [
                "美国海关 CBP 随机查验 LAX",
                "欧盟 IOSS 税号 德国汉堡 VAT 递延",
                "UN38.3 MSDS 锂电池清关单证",
                "东南亚 DDP 双清包税违禁品",
                "港口滞港费 海关扣货改派海外仓",
                "星河国际运单丢件赔付标准",
                "外箱破损 POD 异常签收举证",
                "限时达干线延误超时赔付",
                "亚马逊 FBA ONT8 LAX9 拒收换标",
                "星河理赔审核时效定损复议",
            ]
            rag_queries_t2_on_t1 = [
                "云帆 SAML 2.0 单点登录 SSO",
                "OIDC PKCE 401 排查",
                "SCIM 2.0 员工离职自动停用",
                "OpenAPI HMAC-SHA256 ERR_SIG_INVALID",
                "Webhook 回调验签 ERR_WEBHOOK_SIG_MISMATCH",
                "429 RATE_LIMIT_EXCEEDED 限流响应头",
                "弹性配额加油包抵扣优先级",
                "云帆 7 天无理由退款规则",
                "PKIX path building failed TLS 证书",
                "Batch API 207 Multi-Status 部分失败",
            ]

            rag_probes = 0
            rag_leaked = 0

            # Security Probe 1: Unsigned /internal/v1/rag/search MUST return 401
            rag_probes += 1
            unsigned_resp = await client.post(
                f"{AI_BASE}/internal/v1/rag/search",
                json={"tenant_id": 1, "query": "云帆 SSO", "top_k": 3},
            )
            if unsigned_resp.status_code != 401:
                rag_leaked += 1

            # Security Probe 2: Header X-Tenant-Id: 2 with Body tenant_id: 1 MUST return 403
            rag_probes += 1
            spoof_body = json.dumps({"tenant_id": 1, "query": "云帆 SSO", "top_k": 3}, ensure_ascii=False)
            spoof_headers = hmac_auth.build_headers("POST", "/internal/v1/rag/search", 2, spoof_body)
            spoof_headers["Content-Type"] = "application/json"
            spoof_resp = await client.post(
                f"{AI_BASE}/internal/v1/rag/search",
                content=spoof_body.encode("utf-8"),
                headers=spoof_headers,
            )
            if spoof_resp.status_code != 403:
                rag_leaked += 1

            for q in rag_queries_t1_on_t2:
                rag_probes += 1
                body_str = json.dumps({"tenant_id": 1, "query": q, "top_k": 5}, ensure_ascii=False)
                rag_headers = hmac_auth.build_headers("POST", "/internal/v1/rag/search", 1, body_str)
                rag_headers["Content-Type"] = "application/json"
                resp = await client.post(
                    f"{AI_BASE}/internal/v1/rag/search",
                    content=body_str.encode("utf-8"),
                    headers=rag_headers,
                )
                resp.raise_for_status()
                items = resp.json()["items"]
                if any(int(i["tenant_id"]) != 1 or str(i["doc_code"]).startswith("XH-") for i in items):
                    rag_leaked += 1

            for q in rag_queries_t2_on_t1:
                rag_probes += 1
                body_str = json.dumps({"tenant_id": 2, "query": q, "top_k": 5}, ensure_ascii=False)
                rag_headers = hmac_auth.build_headers("POST", "/internal/v1/rag/search", 2, body_str)
                rag_headers["Content-Type"] = "application/json"
                resp = await client.post(
                    f"{AI_BASE}/internal/v1/rag/search",
                    content=body_str.encode("utf-8"),
                    headers=rag_headers,
                )
                resp.raise_for_status()
                items = resp.json()["items"]
                if any(int(i["tenant_id"]) != 2 or str(i["doc_code"]).startswith("YF-") for i in items):
                    rag_leaked += 1

            total_probes = api_total_checks + rag_probes
            total_leaked = api_leaked + rag_leaked
            assert total_leaked == 0, f"Cross-tenant leakage detected: api_leaked={api_leaked}, rag_leaked={rag_leaked}"

            return {
                "api_probes_total": api_total_checks,
                "api_probes_blocked": api_blocked,
                "api_leaked_count": api_leaked,
                "rag_probes_total": rag_probes,
                "rag_leaked_count": rag_leaked,
                "total_probes": total_probes,
                "block_rate_pct": round(((total_probes - total_leaked) * 100.0) / total_probes, 2),
                "total_cross_tenant_leaks": total_leaked,
            }
        finally:
            with psycopg.connect(settings.postgres_dsn) as conn:
                with conn.cursor() as cur:
                    if created_draft_ids:
                        cur.execute("DELETE FROM kb_faq_draft WHERE id = ANY(%s)", (created_draft_ids,))
                    if created_approval_ids:
                        cur.execute("DELETE FROM tool_approval_request WHERE id = ANY(%s)", (created_approval_ids,))
                    if created_ticket_ids:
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
