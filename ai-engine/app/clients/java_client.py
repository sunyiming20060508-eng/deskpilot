import asyncio
import json
from typing import Any

import httpx

from app.config import get_settings
from app.security.hmac_auth import InternalHmacAuth


class JavaInternalClient:
    def __init__(self, base_url: str | None = None, hmac_auth: InternalHmacAuth | None = None) -> None:
        settings = get_settings()
        self._base_url = (base_url or settings.java_server_base_url).rstrip("/")
        self._hmac = hmac_auth or InternalHmacAuth(
            settings.internal_hmac_secret,
            settings.internal_hmac_allowed_skew_seconds,
        )
        self._client: httpx.AsyncClient | None = None
        self._client_loop: asyncio.AbstractEventLoop | None = None

    def _get_client(self) -> httpx.AsyncClient:
        try:
            current_loop = asyncio.get_running_loop()
        except RuntimeError:
            current_loop = None

        loop_mismatch = (
            self._client_loop is not None
            and (self._client_loop is not current_loop or self._client_loop.is_closed())
        )
        if self._client is None or self._client.is_closed or loop_mismatch:
            self._client = httpx.AsyncClient(
                base_url=self._base_url,
                timeout=15.0,
                limits=httpx.Limits(max_connections=50, max_keepalive_connections=20),
            )
            self._client_loop = current_loop
        return self._client

    async def aclose(self) -> None:
        if self._client is not None and not self._client.is_closed:
            await self._client.aclose()
        self._client = None
        self._client_loop = None

    async def get_ticket_context(self, tenant_id: int, ticket_id: int) -> dict[str, Any] | None:
        path = f"/api/v1/internal/tickets/{ticket_id}"
        headers = self._hmac.build_headers("GET", path, tenant_id, "")
        resp = await self._get_client().get(path, headers=headers, timeout=10.0)
        if resp.status_code == 404:
            return None
        resp.raise_for_status()
        payload = resp.json()
        return payload.get("data")

    async def post_ai_reply(
        self,
        tenant_id: int,
        ticket_id: int,
        expected_epoch: int,
        content: str,
        citations: list[dict[str, Any]],
        trace_id: str,
        expected_msg_seq: int | None = None,
    ) -> dict[str, Any]:
        if expected_msg_seq is None:
            raise ValueError("expected_msg_seq is required for AI replies")
        path = f"/api/v1/internal/tickets/{ticket_id}/ai-reply"
        body_obj: dict[str, Any] = {
            "expectedEpoch": expected_epoch,
            "content": content,
            "citations": citations,
            "traceId": trace_id,
        }
        body_obj["expectedMsgSeq"] = expected_msg_seq
        body_str = json.dumps(body_obj, ensure_ascii=False)
        headers = self._hmac.build_headers("POST", path, tenant_id, body_str)
        headers["Content-Type"] = "application/json"
        resp = await self._get_client().post(path, content=body_str.encode("utf-8"), headers=headers, timeout=10.0)
        resp.raise_for_status()
        return resp.json().get("data", {})

    async def post_ai_handoff(
        self,
        tenant_id: int,
        ticket_id: int,
        expected_epoch: int,
        reason: str,
        intent: str,
        sentiment: str,
        retrieved_summary: str,
        knowledge_gap: str,
        suggested_skill_group_code: str,
        trace_id: str,
    ) -> dict[str, Any]:
        path = f"/api/v1/internal/tickets/{ticket_id}/ai-handoff"
        body_str = json.dumps(
            {
                "expectedEpoch": expected_epoch,
                "reason": reason,
                "intent": intent,
                "sentiment": sentiment,
                "retrievedSummary": retrieved_summary,
                "knowledgeGap": knowledge_gap,
                "suggestedSkillGroupCode": suggested_skill_group_code,
                "traceId": trace_id,
            },
            ensure_ascii=False,
        )
        headers = self._hmac.build_headers("POST", path, tenant_id, body_str)
        headers["Content-Type"] = "application/json"
        resp = await self._get_client().post(path, content=body_str.encode("utf-8"), headers=headers, timeout=10.0)
        resp.raise_for_status()
        return resp.json().get("data", {})

    async def execute_tool(
        self,
        tenant_id: int,
        ticket_id: int,
        tool_name: str,
        args: dict[str, Any] | None = None,
        approval_request_id: int | None = None,
        approval_token: str | None = None,
        idempotency_key: str | None = None,
    ) -> dict[str, Any]:
        path = "/api/v1/internal/tools/execute"
        body_str = json.dumps(
            {
                "ticketId": ticket_id,
                "toolName": tool_name,
                "args": args or {},
                "approvalRequestId": approval_request_id,
                "approvalToken": approval_token,
                "idempotencyKey": idempotency_key,
            },
            ensure_ascii=False,
        )
        headers = self._hmac.build_headers("POST", path, tenant_id, body_str)
        headers["Content-Type"] = "application/json"
        resp = await self._get_client().post(path, content=body_str.encode("utf-8"), headers=headers, timeout=15.0)
        if resp.status_code >= 400:
            detail = resp.text
            try:
                detail = resp.json().get("message", detail)
            except Exception:
                pass
            raise RuntimeError(f"ToolGateway HTTP {resp.status_code}: {detail}")
        return resp.json().get("data", {})

    async def create_approval(
        self,
        tenant_id: int,
        ticket_id: int,
        thread_id: str,
        tool_name: str,
        args: dict[str, Any],
        idempotency_key: str,
        summary: str = "",
    ) -> dict[str, Any]:
        path = "/api/v1/internal/approvals"
        body_str = json.dumps(
            {
                "ticketId": ticket_id,
                "threadId": thread_id,
                "toolName": tool_name,
                "args": args or {},
                "idempotencyKey": idempotency_key,
                "summary": summary,
            },
            ensure_ascii=False,
        )
        headers = self._hmac.build_headers("POST", path, tenant_id, body_str)
        headers["Content-Type"] = "application/json"
        resp = await self._get_client().post(path, content=body_str.encode("utf-8"), headers=headers, timeout=15.0)
        if resp.status_code >= 400:
            detail = resp.text
            try:
                detail = resp.json().get("message", detail)
            except Exception:
                pass
            raise RuntimeError(f"ApprovalGateway HTTP {resp.status_code}: {detail}")
        return resp.json().get("data", {})

    async def submit_faq_draft(
        self,
        tenant_id: int,
        source_ticket_id: int,
        title: str,
        category: str,
        question: str,
        answer: str,
        similarity_score: float,
        status: str,
    ) -> dict[str, Any]:
        path = "/api/v1/internal/kb/faq-drafts"
        body_str = json.dumps(
            {
                "sourceTicketId": source_ticket_id,
                "title": title,
                "category": category,
                "question": question,
                "answer": answer,
                "similarityScore": round(float(similarity_score), 4),
                "status": status,
            },
            ensure_ascii=False,
        )
        headers = self._hmac.build_headers("POST", path, tenant_id, body_str)
        headers["Content-Type"] = "application/json"
        resp = await self._get_client().post(path, content=body_str.encode("utf-8"), headers=headers, timeout=15.0)
        if resp.status_code >= 400:
            detail = resp.text
            try:
                detail = resp.json().get("message", detail)
            except Exception:
                pass
            raise RuntimeError(f"FaqDraftCallback HTTP {resp.status_code}: {detail}")
        return resp.json().get("data", {})


java_client = JavaInternalClient()
