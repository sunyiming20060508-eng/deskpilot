-- Preserve attempts independently from the latest score in ai_qa_audit.
CREATE TABLE ai_qa_run (
    id BIGSERIAL PRIMARY KEY,
    run_id UUID NOT NULL UNIQUE,
    tenant_id BIGINT NOT NULL,
    ticket_id BIGINT NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    source TEXT NOT NULL CHECK (source IN ('MANUAL', 'AUTO')),
    status TEXT NOT NULL CHECK (status IN ('RUNNING', 'FAILED', 'SUCCEEDED')),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    overall_score NUMERIC(5,2)
);
CREATE UNIQUE INDEX uk_qa_running ON ai_qa_run (tenant_id, ticket_id) WHERE status = 'RUNNING';
CREATE INDEX idx_qa_history ON ai_qa_run (tenant_id, ticket_id, id DESC);
