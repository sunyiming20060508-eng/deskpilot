-- =====================================================================
-- DeskPilot V4: Phase 2 Ticket Lifecycle, SLA Escalation & Outbox Relay
-- =====================================================================

ALTER TABLE tkt_ticket
    ADD COLUMN IF NOT EXISTS sla_escalated BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE outbox_event
    ADD COLUMN IF NOT EXISTS stream_message_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS last_error TEXT;

CREATE INDEX IF NOT EXISTS idx_tkt_ticket_tenant_status_prio_due
    ON tkt_ticket (tenant_id, status, priority, resolve_due_at);

CREATE INDEX IF NOT EXISTS idx_tkt_ticket_tenant_sla_risk
    ON tkt_ticket (tenant_id, sla_warned, sla_breached, status);
