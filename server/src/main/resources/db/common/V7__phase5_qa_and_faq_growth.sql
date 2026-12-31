-- =====================================================================
-- DeskPilot V7: Phase 5 QA Audit & FAQ Self-Growth Indexes
-- =====================================================================

-- Accelerate red-flag QA audit dashboard & list queries per tenant
CREATE INDEX IF NOT EXISTS idx_ai_qa_audit_tenant_red_flag
    ON ai_qa_audit (tenant_id, red_flag, created_at DESC);

-- Prevent duplicate FAQ drafts for the same source ticket within a tenant
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_faq_draft_tenant_source_ticket
    ON kb_faq_draft (tenant_id, source_ticket_id)
    WHERE source_ticket_id IS NOT NULL;
