-- =====================================================================
-- DeskPilot V2: Dual-Tenant Seed Data (Yunfan SaaS + Xinghe Logistics)
-- Dev password for all seeded accounts: DeskPilot@2026
-- =====================================================================

-- 1. Tenants
INSERT INTO sys_tenant (id, tenant_code, name, industry, description, status, settings_json) VALUES
(1, 'yunfan', '云帆开放平台 SaaS', 'B2B Cloud / Developer Platform',
 '面向企业开发者的开放 API、多云连接器与计费平台，覆盖账号权限、账单退款、API 排障、订阅配额与安全合规五大支持域。',
 'ACTIVE', '{"brandColor":"#0f172a","aiAutoEnabled":true,"defaultLocale":"zh-CN"}'::jsonb),
(2, 'xinghe', '星河跨境物流', 'Cross-Border Logistics',
 '覆盖欧美与东南亚干线的国际货运与海外仓服务商，用于多租户业务数据与知识库向量零泄漏隔离验证。',
 'ACTIVE', '{"brandColor":"#0369a1","aiAutoEnabled":true,"defaultLocale":"zh-CN"}'::jsonb);

-- 2. Users (BCrypt hash for 'DeskPilot@2026')
INSERT INTO sys_user (id, tenant_id, username, email, display_name, password_hash, role, agent_status, max_concurrent_tickets, active) VALUES
-- Tenant 1: Yunfan
(101, 1, 'customer_lin',  'lin@acme-tech.cn',     '林致远 (极光数科)', '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'CUSTOMER',   'OFFLINE', 0, TRUE),
(102, 1, 'customer_zhou', 'zhou@bluewhale.io',    '周敏 (蓝鲸电商)',   '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'CUSTOMER',   'OFFLINE', 0, TRUE),
(103, 1, 'agent_chen',    'chen.agent@yunfan.io', '陈思源',           '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'AGENT',      'ONLINE',  6, TRUE),
(104, 1, 'agent_wu',      'wu.agent@yunfan.io',   '吴晓晨',           '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'AGENT',      'ONLINE',  5, TRUE),
(105, 1, 'agent_he',      'he.agent@yunfan.io',   '何明哲',           '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'AGENT',      'BUSY',    5, TRUE),
(106, 1, 'supervisor_xu', 'xu.sup@yunfan.io',     '许嘉宁 (主管)',     '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'SUPERVISOR', 'ONLINE',  8, TRUE),
(107, 1, 'admin_yunfan',  'admin@yunfan.io',      '苏清晏 (管理员)',   '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'ADMIN',      'OFFLINE', 10, TRUE),
-- Tenant 2: Xinghe
(201, 2, 'customer_song',  'song@haiyun-trade.cn',         '宋明辉 (海韵外贸)', '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'CUSTOMER',   'OFFLINE', 0, TRUE),
(202, 2, 'agent_lu',       'lu.agent@xinghe-logistics.com','陆文博',           '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'AGENT',      'ONLINE',  5, TRUE),
(203, 2, 'supervisor_gao', 'gao.sup@xinghe-logistics.com', '高语桐 (主管)',     '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'SUPERVISOR', 'ONLINE',  8, TRUE),
(204, 2, 'admin_xinghe',   'admin@xinghe-logistics.com',   '顾怀安 (管理员)',   '$2a$10$W53FY8fuD8CnWxejcrQsKe8Eg1VYN81hYVWpna3.v9YXv4tx/unAi', 'ADMIN',      'OFFLINE', 10, TRUE);

-- 3. Skill Groups (insert tier 2 first so tier 1 can reference escalation_group_id)
INSERT INTO sys_skill_group (id, tenant_id, group_code, name, description, tier, escalation_group_id) VALUES
(204, 1, 'YF_SEC_L2',   '安全合规与二线专家组', '处理安全漏洞、权限审计、SLA 超时升级与高危工单', 2, NULL),
(201, 1, 'YF_ACCOUNT',  '账号与权限支持组',     '处理企业 SSO、RBAC 子账号、MFA 解绑与登录异常', 1, 204),
(202, 1, 'YF_BILLING',  '账单发票与退款组',     '处理订阅续费、专票开具、扣费异议与退款审批',   1, 204),
(203, 1, 'YF_API_TECH', 'API 集成与排障组',     '处理 Webhook 验签、限流配额、SDK 报错与网关 5xx', 1, 204),
(302, 2, 'XH_CLAIMS',   '国际运单与理赔专家组', '处理丢件定损、保险理赔与超时升级运单',         2, NULL),
(301, 2, 'XH_CUSTOMS',  '跨境清关异常处理组',   '处理欧美/东南亚清关查验、税号补报与商检单据',   1, 302);

-- 4. Group Members
INSERT INTO sys_group_member (tenant_id, skill_group_id, user_id, priority_weight) VALUES
(1, 201, 103, 1),
(1, 202, 103, 1),
(1, 202, 104, 1),
(1, 203, 104, 2),
(1, 203, 105, 1),
(1, 204, 106, 2),
(1, 204, 105, 1),
(2, 301, 202, 1),
(2, 302, 203, 2);

-- 5. SLA Policies (P0 ~ P3 per tenant)
INSERT INTO sla_policy (tenant_id, priority, name, first_response_minutes, resolve_minutes, warn_ratio, escalation_group_id, active) VALUES
(1, 'P0', 'P0 生产阻断紧急响应', 10,  60,   0.80, 204, TRUE),
(1, 'P1', 'P1 核心链路高优响应', 20,  240,  0.80, 204, TRUE),
(1, 'P2', 'P2 标准企业支持',     60,  720,  0.80, 204, TRUE),
(1, 'P3', 'P3 一般产品咨询',     120, 1440, 0.80, 204, TRUE),
(2, 'P0', 'P0 港口扣货/加急清关', 15,  90,   0.80, 302, TRUE),
(2, 'P1', 'P1 干线延误/异常运单', 30,  360,  0.80, 302, TRUE),
(2, 'P2', 'P2 常规单证与查件',   60,  720,  0.80, 302, TRUE),
(2, 'P3', 'P3 运费与渠道咨询',   180, 1440, 0.80, 302, TRUE);

-- 6. Routing Rules
INSERT INTO routing_rule (tenant_id, name, category, keywords_json, target_skill_group_id, default_priority, auto_ai_enabled, rule_order, active) VALUES
(1, '安全合规与密钥泄漏强制高优', 'SECURITY_COMPLIANCE', '["泄漏","AK","SK","渗透","安全","越权","审计"]'::jsonb, 204, 'P0', TRUE, 10, TRUE),
(1, 'API 集成排障路由',          'API_INTEGRATION',     '["429","502","Webhook","签名","SDK","超时","回调"]'::jsonb, 203, 'P1', TRUE, 20, TRUE),
(1, '订阅配额扩容路由',          'QUOTA_SUBSCRIPTION',  '["QPS","配额","限流","套餐","升级","并发"]'::jsonb, 203, 'P2', TRUE, 30, TRUE),
(1, '账单发票与退款路由',        'BILLING_REFUND',      '["退款","发票","扣费","账单","续费","补偿"]'::jsonb, 202, 'P2', TRUE, 40, TRUE),
(1, '账号与权限支持路由',        'ACCOUNT_AUTH',        '["SSO","SAML","MFA","权限","子账号","登录"]'::jsonb, 201, 'P2', TRUE, 50, TRUE),
(2, '跨境清关异常路由',          'CUSTOMS_CLEARANCE',   '["清关","扣货","VAT","EORI","申报","海关"]'::jsonb, 301, 'P1', TRUE, 10, TRUE),
(2, '国际运单与理赔路由',        'WAYBILL_CLAIMS',      '["丢件","破损","理赔","运单","时效","索赔"]'::jsonb, 302, 'P1', TRUE, 20, TRUE);

-- Sync sequences after explicit ID inserts
SELECT setval('sys_tenant_id_seq',      (SELECT COALESCE(MAX(id), 1) FROM sys_tenant));
SELECT setval('sys_user_id_seq',        (SELECT COALESCE(MAX(id), 1) FROM sys_user));
SELECT setval('sys_skill_group_id_seq', (SELECT COALESCE(MAX(id), 1) FROM sys_skill_group));
