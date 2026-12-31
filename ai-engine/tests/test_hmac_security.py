import hashlib
import hmac
import json

import httpx
import pytest

from app.config import get_settings
from app.main import app
from app.security.hmac_auth import InternalHmacAuth


def test_hmac_sign_verify_and_cross_language_vector():
    secret = "deskpilot-unit-test-internal-hmac-secret"
    auth = InternalHmacAuth(secret=secret, allowed_skew_seconds=300)

    ts = 1_760_000_000
    nonce = "nonce-001"
    body = '{"ticketId":1001,"action":"refund"}'
    sig = auth.sign(ts, "POST", "/internal/tools/refund", "1", body, nonce=nonce)

    # Verify canonical byte-level formula matching Java InternalHmacSigner
    body_sha = hashlib.sha256(body.encode("utf-8")).hexdigest()
    expected_canonical = f"{ts}\nPOST\n/internal/tools/refund\n1\n{nonce}\n{body_sha}"
    expected_sig = hmac.new(secret.encode("utf-8"), expected_canonical.encode("utf-8"), hashlib.sha256).hexdigest()
    assert sig == expected_sig
    assert len(sig) == 64

    assert auth.verify(ts, "POST", "/internal/tools/refund", "1", body, sig, now_epoch=ts, nonce=nonce) is True
    assert auth.verify(ts, "post", "/internal/tools/refund", "1", body, sig.upper(), now_epoch=ts, nonce=nonce) is True
    assert auth.verify(ts, "POST", "/internal/tools/refund", "1", body, sig, now_epoch=ts, nonce="tampered") is False
    assert auth.verify(ts, "POST", "/internal/tools/refund", "1", body, sig, now_epoch=ts, nonce="") is False


def test_hmac_rejects_tampered_body_tenant_and_expired_window():
    auth = InternalHmacAuth(secret="deskpilot-unit-test-internal-hmac-secret", allowed_skew_seconds=300)
    ts = 1_760_000_000
    body = '{"ticketId":1001,"amountCents":1000}'
    sig = auth.sign(ts, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body)

    # Tampered body
    assert auth.verify(ts, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", '{"ticketId":1001,"amountCents":9999}', sig, now_epoch=ts) is False
    # Tampered tenantId
    assert auth.verify(ts, "POST", "/api/v1/internal/tickets/1001/ai-reply", "2", body, sig, now_epoch=ts) is False
    # Outside time window
    assert auth.verify(ts - 301, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body, auth.sign(ts - 301, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body), now_epoch=ts) is False
    assert auth.verify(ts + 301, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body, auth.sign(ts + 301, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body), now_epoch=ts) is False
    # Boundary accepted
    assert auth.verify(ts - 300, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body, auth.sign(ts - 300, "POST", "/api/v1/internal/tickets/1001/ai-reply", "1", body), now_epoch=ts) is True


@pytest.mark.asyncio
async def test_internal_routes_enforce_hmac_and_tenant_consistency():
    settings = get_settings()
    auth = InternalHmacAuth(settings.internal_hmac_secret, settings.internal_hmac_allowed_skew_seconds)

    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        # 1. Missing HMAC headers MUST return 401 on all 3 previously optional routes
        for path, body in [
            ("/internal/v1/kb/sync", {"tenant_id": 1}),
            ("/internal/v1/rag/search", {"tenant_id": 1, "query": "SSO", "top_k": 3}),
            ("/internal/v1/triage/run", {"tenant_id": 1, "ticket_id": 1, "query": "SSO", "callback_java": False}),
        ]:
            resp = await client.post(path, json=body)
            assert resp.status_code == 401, f"Expected 401 on unsigned {path}, got {resp.status_code}"

        # 2. Signed with tenant 2 header but tenant 1 payload MUST return 403
        for path, body in [
            ("/internal/v1/kb/sync", {"tenant_id": 1}),
            ("/internal/v1/rag/search", {"tenant_id": 1, "query": "SSO", "top_k": 3}),
            ("/internal/v1/triage/run", {"tenant_id": 1, "ticket_id": 1, "query": "SSO", "callback_java": False}),
        ]:
            body_str = json.dumps(body, ensure_ascii=False)
            headers = auth.build_headers("POST", path, 2, body_str)
            headers["Content-Type"] = "application/json"
            resp = await client.post(path, content=body_str.encode("utf-8"), headers=headers)
            assert resp.status_code == 403, f"Expected 403 on mismatched tenant for {path}, got {resp.status_code}"

        # 3. Query string tampering MUST return 401
        body_str = json.dumps({"tenant_id": 1, "query": "SSO", "top_k": 3})
        headers_without_qs = auth.build_headers("POST", "/internal/v1/rag/search", 1, body_str)
        headers_without_qs["Content-Type"] = "application/json"
        resp_qs = await client.post(
            "/internal/v1/rag/search?tampered=1",
            content=body_str.encode("utf-8"),
            headers=headers_without_qs,
        )
        assert resp_qs.status_code == 401

        # 4. Missing X-Internal-Nonce or tampered X-Internal-Nonce MUST return 401
        valid_headers = auth.build_headers("POST", "/internal/v1/rag/search", 1, body_str)
        valid_headers["Content-Type"] = "application/json"

        missing_nonce_headers = {k: v for k, v in valid_headers.items() if k != "X-Internal-Nonce"}
        resp_no_nonce = await client.post(
            "/internal/v1/rag/search",
            content=body_str.encode("utf-8"),
            headers=missing_nonce_headers,
        )
        assert resp_no_nonce.status_code == 401

        tampered_nonce_headers = dict(valid_headers)
        tampered_nonce_headers["X-Internal-Nonce"] = "tampered-nonce-value"
        resp_tampered_nonce = await client.post(
            "/internal/v1/rag/search",
            content=body_str.encode("utf-8"),
            headers=tampered_nonce_headers,
        )
        assert resp_tampered_nonce.status_code == 401

        # 5. Valid first request -> 200; exact replay with same Nonce -> 401
        resp_ok = await client.post(
            "/internal/v1/rag/search",
            content=body_str.encode("utf-8"),
            headers=valid_headers,
        )
        assert resp_ok.status_code == 200

        resp_replay = await client.post(
            "/internal/v1/rag/search",
            content=body_str.encode("utf-8"),
            headers=valid_headers,
        )
        assert resp_replay.status_code == 401
