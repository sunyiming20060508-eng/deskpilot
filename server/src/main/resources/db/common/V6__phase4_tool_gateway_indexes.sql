-- =====================================================================
-- DeskPilot V6: Phase 4 Tool Gateway & Approval Query Indexes
-- =====================================================================

CREATE INDEX IF NOT EXISTS idx_tool_approval_tenant_ticket
    ON tool_approval_request (tenant_id, ticket_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_tool_approval_tenant_thread
    ON tool_approval_request (tenant_id, thread_id);
