-- Stage 1 (P0-4 & P0-5): EvalOps 多租户评测隔离 + 工具审批单幂等键租户级唯一约束

ALTER TABLE ai_eval_runs
    ADD COLUMN IF NOT EXISTS tenant_id BIGINT REFERENCES sys_tenant(id);

CREATE INDEX IF NOT EXISTS idx_ai_eval_runs_tenant_created
    ON ai_eval_runs (tenant_id, created_at DESC);

ALTER TABLE tool_approval_request
    DROP CONSTRAINT IF EXISTS tool_approval_request_idempotency_key_key;

ALTER TABLE tool_approval_request
    ADD CONSTRAINT uk_tool_approval_tenant_idem UNIQUE (tenant_id, idempotency_key);
