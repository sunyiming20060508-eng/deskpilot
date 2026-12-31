-- =====================================================================
-- DeskPilot V1: Multi-Tenant Enterprise Support & AI Core Schema
-- PostgreSQL 16 + pgvector
-- =====================================================================

CREATE EXTENSION IF NOT EXISTS vector;

-- 1. Organization & Multi-Tenant
CREATE TABLE sys_tenant (
    id              BIGSERIAL PRIMARY KEY,
    tenant_code     VARCHAR(64)  NOT NULL UNIQUE,
    name            VARCHAR(128) NOT NULL,
    industry        VARCHAR(64)  NOT NULL,
    description     TEXT         NOT NULL DEFAULT '',
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    settings_json   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE sys_user (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT       NOT NULL REFERENCES sys_tenant(id),
    username                VARCHAR(64)  NOT NULL,
    email                   VARCHAR(128) NOT NULL,
    display_name            VARCHAR(128) NOT NULL,
    password_hash           VARCHAR(255) NOT NULL,
    role                    VARCHAR(32)  NOT NULL, -- CUSTOMER | AGENT | SUPERVISOR | ADMIN
    agent_status            VARCHAR(32)  NOT NULL DEFAULT 'OFFLINE', -- ONLINE | BUSY | AWAY | OFFLINE
    max_concurrent_tickets  INT          NOT NULL DEFAULT 5,
    active                  BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_sys_user_tenant_username UNIQUE (tenant_id, username),
    CONSTRAINT uk_sys_user_tenant_email UNIQUE (tenant_id, email)
);
CREATE INDEX idx_sys_user_tenant_role ON sys_user (tenant_id, role);

CREATE TABLE sys_skill_group (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            BIGINT       NOT NULL REFERENCES sys_tenant(id),
    group_code           VARCHAR(64)  NOT NULL,
    name                 VARCHAR(128) NOT NULL,
    description          TEXT         NOT NULL DEFAULT '',
    tier                 INT          NOT NULL DEFAULT 1,
    escalation_group_id  BIGINT       REFERENCES sys_skill_group(id),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_sys_skill_group_tenant_code UNIQUE (tenant_id, group_code)
);

CREATE TABLE sys_group_member (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT      NOT NULL REFERENCES sys_tenant(id),
    skill_group_id   BIGINT      NOT NULL REFERENCES sys_skill_group(id) ON DELETE CASCADE,
    user_id          BIGINT      NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    priority_weight  INT         NOT NULL DEFAULT 1,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_sys_group_member UNIQUE (skill_group_id, user_id)
);
CREATE INDEX idx_sys_group_member_tenant_user ON sys_group_member (tenant_id, user_id);

-- 2. SLA & Routing Policies
CREATE TABLE sla_policy (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT        NOT NULL REFERENCES sys_tenant(id),
    priority                VARCHAR(16)   NOT NULL, -- P0 | P1 | P2 | P3
    name                    VARCHAR(128)  NOT NULL,
    first_response_minutes  INT           NOT NULL,
    resolve_minutes         INT           NOT NULL,
    warn_ratio              NUMERIC(4, 2) NOT NULL DEFAULT 0.80,
    escalation_group_id     BIGINT        REFERENCES sys_skill_group(id),
    active                  BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_sla_policy_tenant_priority UNIQUE (tenant_id, priority)
);

CREATE TABLE routing_rule (
    id                     BIGSERIAL PRIMARY KEY,
    tenant_id              BIGINT       NOT NULL REFERENCES sys_tenant(id),
    name                   VARCHAR(128) NOT NULL,
    category               VARCHAR(64)  NOT NULL,
    keywords_json          JSONB        NOT NULL DEFAULT '[]'::jsonb,
    target_skill_group_id  BIGINT       NOT NULL REFERENCES sys_skill_group(id),
    default_priority       VARCHAR(16)  NOT NULL DEFAULT 'P2',
    auto_ai_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    rule_order             INT          NOT NULL DEFAULT 100,
    active                 BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_routing_rule_tenant_order ON routing_rule (tenant_id, rule_order);

-- 3. Tickets & Conversation Messages
CREATE TABLE tkt_ticket (
    id                     BIGSERIAL PRIMARY KEY,
    tenant_id              BIGINT       NOT NULL REFERENCES sys_tenant(id),
    ticket_no              VARCHAR(64)  NOT NULL,
    title                  VARCHAR(255) NOT NULL,
    description            TEXT         NOT NULL,
    category               VARCHAR(64)  NOT NULL,
    status                 VARCHAR(32)  NOT NULL DEFAULT 'NEW',
    priority               VARCHAR(16)  NOT NULL DEFAULT 'P2',
    owner_mode             VARCHAR(32)  NOT NULL DEFAULT 'AI_AUTO', -- AI_AUTO | HUMAN
    assignment_epoch       BIGINT       NOT NULL DEFAULT 1,
    version                BIGINT       NOT NULL DEFAULT 0,
    customer_id            BIGINT       NOT NULL REFERENCES sys_user(id),
    assignee_id            BIGINT       REFERENCES sys_user(id),
    skill_group_id         BIGINT       REFERENCES sys_skill_group(id),
    tags_json              JSONB        NOT NULL DEFAULT '[]'::jsonb,
    handoff_brief_json     JSONB,
    csat_score             INT,
    csat_comment           TEXT,
    first_response_due_at  TIMESTAMPTZ,
    first_responded_at     TIMESTAMPTZ,
    resolve_due_at         TIMESTAMPTZ,
    resolved_at            TIMESTAMPTZ,
    closed_at              TIMESTAMPTZ,
    sla_warned             BOOLEAN      NOT NULL DEFAULT FALSE,
    sla_breached           BOOLEAN      NOT NULL DEFAULT FALSE,
    last_message_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_tkt_ticket_tenant_no UNIQUE (tenant_id, ticket_no)
);
CREATE INDEX idx_tkt_ticket_tenant_status ON tkt_ticket (tenant_id, status, updated_at DESC);
CREATE INDEX idx_tkt_ticket_tenant_assignee ON tkt_ticket (tenant_id, assignee_id, status);
CREATE INDEX idx_tkt_ticket_tenant_customer ON tkt_ticket (tenant_id, customer_id, created_at DESC);
CREATE INDEX idx_tkt_ticket_sla_due ON tkt_ticket (tenant_id, sla_breached, resolve_due_at);

CREATE TABLE tkt_message (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT      NOT NULL REFERENCES sys_tenant(id),
    ticket_id      BIGINT      NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    msg_seq        BIGINT      NOT NULL,
    sender_type    VARCHAR(32) NOT NULL, -- CUSTOMER | AGENT | AI | SYSTEM
    sender_id      BIGINT      REFERENCES sys_user(id),
    visibility     VARCHAR(32) NOT NULL DEFAULT 'PUBLIC', -- PUBLIC | INTERNAL_NOTE | COPILOT_DRAFT
    content        TEXT        NOT NULL,
    citations_json JSONB,
    metadata_json  JSONB,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_tkt_message_ticket_seq UNIQUE (ticket_id, msg_seq)
);
CREATE INDEX idx_tkt_message_tenant_ticket ON tkt_message (tenant_id, ticket_id, msg_seq);

CREATE TABLE tkt_event_log (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT      NOT NULL REFERENCES sys_tenant(id),
    ticket_id    BIGINT      NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    event_type   VARCHAR(64) NOT NULL,
    actor_type   VARCHAR(32) NOT NULL,
    actor_id     BIGINT,
    payload_json JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_tkt_event_log_ticket ON tkt_event_log (tenant_id, ticket_id, created_at DESC);

-- 4. Tool Gateway, Approvals & Simulated Tenant Business Entities
CREATE TABLE tool_approval_request (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT       NOT NULL REFERENCES sys_tenant(id),
    ticket_id             BIGINT       NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    thread_id             VARCHAR(128) NOT NULL,
    tool_name             VARCHAR(64)  NOT NULL,
    args_json             JSONB        NOT NULL,
    risk_level            VARCHAR(16)  NOT NULL, -- L1_READ | L2_HIGH_WRITE
    status                VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING | APPROVED | REJECTED | EXECUTED | FAILED
    idempotency_key       VARCHAR(128) NOT NULL UNIQUE,
    requested_by          VARCHAR(64)  NOT NULL DEFAULT 'AI_ENGINE',
    reviewer_id           BIGINT       REFERENCES sys_user(id),
    review_comment        TEXT,
    approval_token        VARCHAR(128),
    execution_result_json JSONB,
    reviewed_at           TIMESTAMPTZ,
    executed_at           TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_tool_approval_tenant_status ON tool_approval_request (tenant_id, status, created_at DESC);

CREATE TABLE biz_mock_order (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            BIGINT       NOT NULL REFERENCES sys_tenant(id),
    order_no             VARCHAR(64)  NOT NULL,
    customer_id          BIGINT       NOT NULL REFERENCES sys_user(id),
    product_name         VARCHAR(128) NOT NULL,
    amount_cents         BIGINT       NOT NULL,
    currency             VARCHAR(16)  NOT NULL DEFAULT 'CNY',
    status               VARCHAR(32)  NOT NULL DEFAULT 'PAID', -- PAID | REFUND_PENDING | REFUNDED | CANCELLED
    invoice_no           VARCHAR(64),
    refund_amount_cents  BIGINT       NOT NULL DEFAULT 0,
    extra_json           JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_biz_mock_order_tenant_no UNIQUE (tenant_id, order_no)
);

CREATE TABLE biz_mock_api_quota (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL REFERENCES sys_tenant(id),
    customer_id     BIGINT       NOT NULL REFERENCES sys_user(id),
    app_id          VARCHAR(64)  NOT NULL,
    plan_tier       VARCHAR(32)  NOT NULL,
    daily_limit     INT          NOT NULL,
    daily_used      INT          NOT NULL DEFAULT 0,
    qps_limit       INT          NOT NULL,
    api_key_masked  VARCHAR(64)  NOT NULL,
    key_version     INT          NOT NULL DEFAULT 1,
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_biz_mock_api_quota_tenant_app UNIQUE (tenant_id, app_id)
);

-- 5. Knowledge Base, Self-Growing FAQ Drafts & Vector/FTS Chunks
CREATE TABLE kb_document (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL REFERENCES sys_tenant(id),
    doc_code     VARCHAR(64)  NOT NULL,
    title        VARCHAR(255) NOT NULL,
    category     VARCHAR(64)  NOT NULL,
    summary      TEXT         NOT NULL DEFAULT '',
    content      TEXT         NOT NULL,
    tags_json    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    status       VARCHAR(32)  NOT NULL DEFAULT 'PUBLISHED', -- DRAFT | PUBLISHED | ARCHIVED
    version      INT          NOT NULL DEFAULT 1,
    source_type  VARCHAR(32)  NOT NULL DEFAULT 'MANUAL', -- MANUAL | FAQ_MINED
    created_by   BIGINT       REFERENCES sys_user(id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_kb_document_tenant_code UNIQUE (tenant_id, doc_code)
);
CREATE INDEX idx_kb_document_tenant_cat ON kb_document (tenant_id, status, category);

CREATE TABLE kb_faq_draft (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT        NOT NULL REFERENCES sys_tenant(id),
    source_ticket_id  BIGINT        REFERENCES tkt_ticket(id) ON DELETE SET NULL,
    title             VARCHAR(255)  NOT NULL,
    category          VARCHAR(64)   NOT NULL,
    question          TEXT          NOT NULL,
    answer            TEXT          NOT NULL,
    similarity_score  NUMERIC(5, 4),
    status            VARCHAR(32)   NOT NULL DEFAULT 'PENDING_REVIEW', -- PENDING_REVIEW | APPROVED | REJECTED | DUPLICATE_SKIPPED
    reviewer_id       BIGINT        REFERENCES sys_user(id),
    published_doc_id  BIGINT        REFERENCES kb_document(id),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_kb_faq_draft_tenant_status ON kb_faq_draft (tenant_id, status, created_at DESC);

CREATE TABLE ai_kb_chunks (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL REFERENCES sys_tenant(id),
    doc_id       BIGINT       NOT NULL REFERENCES kb_document(id) ON DELETE CASCADE,
    doc_code     VARCHAR(64)  NOT NULL,
    doc_title    VARCHAR(255) NOT NULL,
    category     VARCHAR(64)  NOT NULL,
    status       VARCHAR(32)  NOT NULL DEFAULT 'PUBLISHED',
    chunk_index  INT          NOT NULL,
    content      TEXT         NOT NULL,
    embedding    vector(1024),
    tsv          tsvector,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_ai_kb_chunks_doc_chunk UNIQUE (doc_id, chunk_index)
);
CREATE INDEX idx_ai_kb_chunks_tenant_status ON ai_kb_chunks (tenant_id, status);
CREATE INDEX idx_ai_kb_chunks_hnsw ON ai_kb_chunks USING hnsw (embedding vector_cosine_ops);
CREATE INDEX idx_ai_kb_chunks_tsv ON ai_kb_chunks USING gin (tsv);

-- 6. Transactional Outbox, QA Audit, Traces & EvalOps
CREATE TABLE outbox_event (
    id              BIGSERIAL PRIMARY KEY,
    event_id        VARCHAR(64) NOT NULL UNIQUE,
    tenant_id       BIGINT      NOT NULL,
    aggregate_type  VARCHAR(64) NOT NULL,
    aggregate_id    BIGINT      NOT NULL,
    event_type      VARCHAR(64) NOT NULL,
    payload_json    JSONB       NOT NULL,
    status          VARCHAR(32) NOT NULL DEFAULT 'PENDING', -- PENDING | PUBLISHED | FAILED
    retry_count     INT         NOT NULL DEFAULT 0,
    next_retry_at   TIMESTAMPTZ,
    published_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_outbox_event_status_retry ON outbox_event (status, next_retry_at, id);

CREATE TABLE ai_qa_audit (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT        NOT NULL REFERENCES sys_tenant(id),
    ticket_id         BIGINT        NOT NULL REFERENCES tkt_ticket(id) ON DELETE CASCADE,
    accuracy_score    INT           NOT NULL,
    politeness_score  INT           NOT NULL,
    compliance_score  INT           NOT NULL,
    resolution_score  INT           NOT NULL,
    overall_score     NUMERIC(5, 2) NOT NULL,
    red_flag          BOOLEAN       NOT NULL DEFAULT FALSE,
    red_flag_reason   TEXT,
    summary           TEXT          NOT NULL DEFAULT '',
    suggestions_json  JSONB         NOT NULL DEFAULT '[]'::jsonb,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_ai_qa_audit_ticket UNIQUE (ticket_id)
);
CREATE INDEX idx_ai_qa_audit_tenant_created ON ai_qa_audit (tenant_id, created_at DESC);

CREATE TABLE ai_trace_spans (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT       NOT NULL,
    ticket_id      BIGINT,
    trace_id       VARCHAR(64)  NOT NULL,
    span_name      VARCHAR(128) NOT NULL,
    graph_name     VARCHAR(64)  NOT NULL,
    status         VARCHAR(32)  NOT NULL,
    latency_ms     INT          NOT NULL,
    input_tokens   INT          NOT NULL DEFAULT 0,
    output_tokens  INT          NOT NULL DEFAULT 0,
    metadata_json  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_ai_trace_spans_ticket ON ai_trace_spans (tenant_id, ticket_id, created_at DESC);

CREATE TABLE ai_eval_runs (
    id           BIGSERIAL PRIMARY KEY,
    run_name     VARCHAR(128) NOT NULL,
    mode         VARCHAR(32)  NOT NULL,
    total_cases  INT          NOT NULL,
    passed_cases INT          NOT NULL,
    metrics_json JSONB        NOT NULL,
    details_json JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
