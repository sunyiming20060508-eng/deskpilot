-- B05: Client request idempotency table for ticket creation and message submission.
CREATE TABLE IF NOT EXISTS sys_idempotency_key (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL REFERENCES sys_tenant(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL,
    operation VARCHAR(64) NOT NULL,
    client_request_id VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    target_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_scope UNIQUE (tenant_id, user_id, operation, client_request_id)
);

CREATE INDEX IF NOT EXISTS idx_idempotency_created_at ON sys_idempotency_key (created_at);
