-- =====================================================================
-- DeskPilot V5: Phase 3 AI Hybrid RAG, Independent Ticket No Seq & Traces
-- =====================================================================

CREATE SEQUENCE IF NOT EXISTS tkt_ticket_no_seq START WITH 3001;

ALTER TABLE ai_kb_chunks
    ADD COLUMN IF NOT EXISTS metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE INDEX IF NOT EXISTS idx_ai_kb_chunks_tenant_doc
    ON ai_kb_chunks (tenant_id, doc_id);

CREATE INDEX IF NOT EXISTS idx_ai_trace_spans_ticket
    ON ai_trace_spans (tenant_id, ticket_id, created_at DESC);
