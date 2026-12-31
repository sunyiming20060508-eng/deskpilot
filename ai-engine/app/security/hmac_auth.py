import hashlib
import hmac
import time
import uuid


class InternalHmacAuth:
    """
    与 Java InternalHmacSigner 100% 字节级一致的 HMAC-SHA256 双向签发与验签器。
    签名原文：{timestamp}\n{METHOD}\n{path}\n{tenantId}\n{nonce}\n{sha256_hex(rawBody)}
    """

    def __init__(self, secret: str, allowed_skew_seconds: int = 300) -> None:
        if not secret or not secret.strip():
            raise ValueError("INTERNAL_HMAC_SECRET must not be blank")
        self._secret_bytes = secret.encode("utf-8")
        self._allowed_skew_seconds = allowed_skew_seconds

    @staticmethod
    def build_canonical_string(
        epoch_seconds: int,
        method: str,
        path: str,
        tenant_id: str,
        body: str,
        nonce: str = "",
    ) -> str:
        norm_method = (method or "").upper()
        norm_path = path or ""
        norm_tenant = "" if tenant_id is None else str(tenant_id)
        norm_nonce = nonce or ""
        body_hash = hashlib.sha256((body or "").encode("utf-8")).hexdigest()
        return f"{epoch_seconds}\n{norm_method}\n{norm_path}\n{norm_tenant}\n{norm_nonce}\n{body_hash}"

    def sign(
        self,
        epoch_seconds: int,
        method: str,
        path: str,
        tenant_id: str,
        body: str = "",
        nonce: str = "",
    ) -> str:
        canonical = self.build_canonical_string(epoch_seconds, method, path, tenant_id, body, nonce=nonce)
        return hmac.new(self._secret_bytes, canonical.encode("utf-8"), hashlib.sha256).hexdigest()

    def build_headers(self, method: str, path: str, tenant_id: int | str, body: str = "") -> dict[str, str]:
        ts = int(time.time())
        nonce = uuid.uuid4().hex
        sig = self.sign(ts, method, path, str(tenant_id), body, nonce=nonce)
        return {
            "X-Tenant-Id": str(tenant_id),
            "X-Internal-Timestamp": str(ts),
            "X-Internal-Signature": sig,
            "X-Internal-Nonce": nonce,
        }

    def verify(
        self,
        epoch_seconds: int,
        method: str,
        path: str,
        tenant_id: str,
        body: str,
        provided_signature: str | None,
        now_epoch: int | None = None,
        nonce: str = "",
    ) -> bool:
        if not provided_signature or not provided_signature.strip():
            return False
        current = int(time.time()) if now_epoch is None else int(now_epoch)
        if abs(current - int(epoch_seconds)) > self._allowed_skew_seconds:
            return False
        expected = self.sign(int(epoch_seconds), method, path, str(tenant_id), body or "", nonce=nonce or "")
        return hmac.compare_digest(expected, provided_signature.strip().lower())
