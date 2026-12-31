-- D03: Tenant service catalog categories (independent of published KB articles)
CREATE TABLE IF NOT EXISTS tkt_service_category (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL REFERENCES sys_tenant(id) ON DELETE CASCADE,
    category_code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    sort_order INT NOT NULL DEFAULT 100,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_service_category_code UNIQUE (tenant_id, category_code)
);

-- Seed initial service categories from existing routing rules for historical databases
INSERT INTO tkt_service_category (tenant_id, category_code, name, sort_order, active)
SELECT DISTINCT tenant_id, category, category, MIN(rule_order), TRUE
FROM routing_rule
GROUP BY tenant_id, category
ON CONFLICT (tenant_id, category_code) DO NOTHING;

-- D05: Per-user, per-ticket read cursor for unread message badge & pending-reply views
CREATE TABLE IF NOT EXISTS tkt_user_read_state (
    tenant_id BIGINT NOT NULL REFERENCES sys_tenant(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    ticket_id BIGINT NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    last_read_msg_seq BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (tenant_id, user_id, ticket_id)
);

CREATE INDEX IF NOT EXISTS idx_user_read_state_user ON tkt_user_read_state (tenant_id, user_id);
