-- =====================================================================
-- DeskPilot V3: Simulated Business Data, 70 KB Documents & Demo Tickets
-- Tenant 1 (yunfan): 5 mock orders, 3 API quotas, 60 KB docs (5x12), 6 tickets
-- Tenant 2 (xinghe): 2 mock orders, 10 KB docs (2x5), 2 tickets
-- =====================================================================

-- 1. Simulated Orders (biz_mock_order)
INSERT INTO biz_mock_order (
    id, tenant_id, order_no, customer_id, product_name, amount_cents, currency,
    status, invoice_no, refund_amount_cents, extra_json, created_at, updated_at
) VALUES
-- Tenant 1: Yunfan SaaS
(1001, 1, 'YF-ORD-20260401-001', 101, '云帆开放平台 企业版年付订阅 (500 QPS)', 2880000, 'CNY',
 'PAID', 'INV-YF-202604-8801', 0,
 '{"planTier":"ENTERPRISE","billingCycle":"ANNUAL","autoRenew":true,"seatCount":20,"paidChannel":"CORPORATE_TRANSFER"}'::jsonb,
 NOW() - INTERVAL '25 days', NOW() - INTERVAL '25 days'),
(1002, 1, 'YF-ORD-20260410-002', 101, '云帆多云连接器 弹性配额包 (1000万次调用)', 360000, 'CNY',
 'REFUND_PENDING', 'INV-YF-202604-8912', 180000,
 '{"planTier":"ADDON_QUOTA","refundReason":"重复下单误购","requestedBy":"customer_lin","approvalStatus":"WAITING_SUPERVISOR"}'::jsonb,
 NOW() - INTERVAL '12 days', NOW() - INTERVAL '2 days'),
(1003, 1, 'YF-ORD-20260318-003', 102, '云帆开放平台 专业版季付订阅 (150 QPS)', 450000, 'CNY',
 'PAID', 'INV-YF-202603-7740', 0,
 '{"planTier":"PRO","billingCycle":"QUARTERLY","autoRenew":true,"seatCount":8,"paidChannel":"ALIPAY_B2B"}'::jsonb,
 NOW() - INTERVAL '40 days', NOW() - INTERVAL '40 days'),
(1004, 1, 'YF-ORD-20260220-004', 102, '云帆 Webhook 专属出口 IP 增值包 (月付)', 99000, 'CNY',
 'REFUNDED', 'INV-YF-202602-6615', 99000,
 '{"planTier":"ADDON_EGRESS_IP","refundReason":"7天无理由退订","refundedChannel":"ORIGINAL_ROUTE","refundTradeNo":"RF-20260225-019"}'::jsonb,
 NOW() - INTERVAL '65 days', NOW() - INTERVAL '60 days'),
(1005, 1, 'YF-ORD-20260415-005', 101, '云帆安全审计日志 180 天归档包', 198000, 'CNY',
 'PAID', NULL, 0,
 '{"planTier":"ADDON_AUDIT","billingCycle":"ANNUAL","invoiceStatus":"UNISSUED","retentionDays":180}'::jsonb,
 NOW() - INTERVAL '6 days', NOW() - INTERVAL '6 days'),
-- Tenant 2: Xinghe Cross-Border Logistics
(2001, 2, 'XH-ORD-20260405-001', 201, '星河美西空派双清包税专线 (LAX-FBA 128kg)', 896000, 'CNY',
 'PAID', 'INV-XH-202604-3101', 0,
 '{"waybillNo":"XHUS202604058821","origin":"SZX","destination":"ONT8","weightKg":128.5,"customsMode":"DDP","insured":true}'::jsonb,
 NOW() - INTERVAL '14 days', NOW() - INTERVAL '3 days'),
(2002, 2, 'XH-ORD-20260412-002', 201, '星河欧洲铁路卡航专线 (DE-HAM 420kg)', 1680000, 'CNY',
 'REFUND_PENDING', 'INV-XH-202604-3209', 240000,
 '{"waybillNo":"XHEU202604129940","origin":"YIW","destination":"DE-HAM","weightKg":420.0,"customsMode":"IOSS_VAT","claimType":"PARTIAL_DAMAGE"}'::jsonb,
 NOW() - INTERVAL '8 days', NOW() - INTERVAL '1 day');

-- 2. Simulated API Quotas (biz_mock_api_quota)
INSERT INTO biz_mock_api_quota (
    id, tenant_id, customer_id, app_id, plan_tier, daily_limit, daily_used,
    qps_limit, api_key_masked, key_version, status, updated_at
) VALUES
(1001, 1, 101, 'app_yf_jiguang_prod', 'ENTERPRISE', 5000000, 4128500, 500, 'yf_live_9f8a********4e2c', 3, 'ACTIVE', NOW() - INTERVAL '15 minutes'),
(1002, 1, 101, 'app_yf_jiguang_stg',  'PRO',         500000,  124300, 100, 'yf_test_3c1d********8b71', 1, 'ACTIVE', NOW() - INTERVAL '2 hours'),
(1003, 1, 102, 'app_yf_bluewhale_01', 'PRO',        1500000, 1482000, 150, 'yf_live_7b4e********1a90', 2, 'THROTTLED', NOW() - INTERVAL '5 minutes');

-- 3. Demo Tickets & Initial Messages (tkt_ticket, tkt_message)
INSERT INTO tkt_ticket (
    id, tenant_id, ticket_no, title, description, category, status, priority,
    owner_mode, assignment_epoch, version, customer_id, assignee_id, skill_group_id,
    tags_json, first_response_due_at, first_responded_at, resolve_due_at, resolved_at, closed_at,
    sla_warned, sla_breached, last_message_at, created_at, updated_at
) VALUES
-- Tenant 1: 6 Demo Tickets
(1001, 1, 'YF-TKT-20260420-001', '生产环境 AK 疑似出现在公开仓库，需紧急吊销并查审计日志',
 '刚刚安全扫描告警发现 app_yf_jiguang_prod 的旧版密钥片段出现在测试脚本仓库，请立即协助吊销旧密钥并排查近 2 小时异常调用来源 IP。',
 'SECURITY_COMPLIANCE', 'IN_PROGRESS', 'P0', 'HUMAN', 2, 3, 101, 106, 204,
 '["AK泄漏","紧急吊销","审计日志"]'::jsonb,
 NOW() + INTERVAL '5 minutes', NOW() - INTERVAL '12 minutes', NOW() + INTERVAL '40 minutes', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '8 minutes', NOW() - INTERVAL '20 minutes', NOW() - INTERVAL '8 minutes'),

(1002, 1, 'YF-TKT-20260420-002', '大促期间网关持续返回 429 RATE_LIMIT_EXCEEDED，申请临时扩容 QPS',
 'app_yf_bluewhale_01 当前 PRO 套餐 150 QPS 已触顶，日调用量达到 148.2 万次，Webhook 订单同步积压，需要排查限流维度并临时升配至 300 QPS。',
 'QUOTA_SUBSCRIPTION', 'IN_PROGRESS', 'P1', 'HUMAN', 1, 2, 102, 104, 203,
 '["429限流","QPS扩容","大促保障"]'::jsonb,
 NOW() + INTERVAL '10 minutes', NOW() - INTERVAL '18 minutes', NOW() + INTERVAL '3 hours', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '15 minutes', NOW() - INTERVAL '35 minutes', NOW() - INTERVAL '15 minutes'),

(1003, 1, 'YF-TKT-20260420-003', '订单 YF-ORD-20260410-002 重复下单申请退还 1800 元差额',
 '财务在 4 月 10 日误购了双份弹性配额包，订单号 YF-ORD-20260410-002 金额 3600 元，尚未启用第二份，申请部分退款 1800 元并确认红字专票冲销流程。',
 'BILLING_REFUND', 'WAITING_CUSTOMER', 'P2', 'HUMAN', 1, 2, 101, 103, 202,
 '["部分退款","红字专票","重复下单"]'::jsonb,
 NOW() - INTERVAL '2 hours', NOW() - INTERVAL '2 hours 30 minutes', NOW() + INTERVAL '8 hours', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '1 hour', NOW() - INTERVAL '3 hours', NOW() - INTERVAL '1 hour'),

(1004, 1, 'YF-TKT-20260420-004', 'Webhook 回调验签持续报错 ERR_WEBHOOK_SIG_MISMATCH',
 '升级 Java SDK 至 2.4.0 后，支付结果回调接口校验 X-Yunfan-Signature 总是失败，本地打印的 timestamp 与请求体看起来一致，请求协助定位。',
 'API_INTEGRATION', 'NEW', 'P1', 'AI_AUTO', 1, 0, 102, NULL, 203,
 '["Webhook","验签失败","SDK"]'::jsonb,
 NOW() + INTERVAL '15 minutes', NULL, NOW() + INTERVAL '4 hours', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '5 minutes', NOW() - INTERVAL '5 minutes', NOW() - INTERVAL '5 minutes'),

(1005, 1, 'YF-TKT-20260419-005', '企业 SAML 2.0 SSO 配置后新员工首次登录报 ERR_SSO_ATTR_MISSING',
 '已在 Azure AD 配置云帆 SAML 应用，但新入职研发首次登录跳转回来提示缺少 email 或 department 属性，如何修改断言映射？',
 'ACCOUNT_AUTH', 'RESOLVED', 'P2', 'HUMAN', 1, 4, 101, 103, 201,
 '["SAML","SSO","AzureAD"]'::jsonb,
 NOW() - INTERVAL '22 hours', NOW() - INTERVAL '22 hours 40 minutes', NOW() - INTERVAL '10 hours', NOW() - INTERVAL '16 hours', NULL,
 FALSE, FALSE, NOW() - INTERVAL '16 hours', NOW() - INTERVAL '23 hours', NOW() - INTERVAL '16 hours'),

(1006, 1, 'YF-TKT-20260418-006', '申请为 2026 年 4 月企业版年付订单补开增值税专用发票',
 '订单 YF-ORD-20260401-001 已对公打款完成，需要开具数电增值税专用发票并发送至财务邮箱 finance@acme-tech.cn。',
 'BILLING_REFUND', 'CLOSED', 'P3', 'AI_AUTO', 1, 5, 101, 103, 202,
 '["增值税专票","数电发票"]'::jsonb,
 NOW() - INTERVAL '46 hours', NOW() - INTERVAL '47 hours', NOW() - INTERVAL '24 hours', NOW() - INTERVAL '40 hours', NOW() - INTERVAL '36 hours',
 FALSE, FALSE, NOW() - INTERVAL '36 hours', NOW() - INTERVAL '48 hours', NOW() - INTERVAL '36 hours'),

-- Tenant 2: 2 Demo Tickets (Xinghe Logistics)
(2001, 2, 'XH-TKT-20260420-001', '美西空派运单 XHUS202604058821 在 LAX 口岸查验需补交原产地证',
 '追踪显示运单 XHUS202604058821 触发美国海关 CBP 随机查验，提示缺失原产地声明与 HS 编码归类说明，请协助确认补报模板及放行时效。',
 'CUSTOMS_CLEARANCE', 'IN_PROGRESS', 'P1', 'HUMAN', 1, 2, 201, 202, 301,
 '["LAX查验","CBP","原产地证"]'::jsonb,
 NOW() + INTERVAL '20 minutes', NOW() - INTERVAL '15 minutes', NOW() + INTERVAL '5 hours', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '10 minutes', NOW() - INTERVAL '30 minutes', NOW() - INTERVAL '10 minutes'),

(2002, 2, 'XH-TKT-20260419-002', '欧洲铁路运单 XHEU202604129940 末端派送外箱破损申请理赔',
 '德国汉堡仓签收时发现 3 箱电子配件外箱受潮破损，已附 POD 签收异常备注与开箱视频，申请按投保保额赔付 2400 元。',
 'WAYBILL_CLAIMS', 'NEW', 'P1', 'AI_AUTO', 1, 0, 201, 203, 302,
 '["破损理赔","POD异常","欧洲卡航"]'::jsonb,
 NOW() + INTERVAL '25 minutes', NULL, NOW() + INTERVAL '6 hours', NULL, NULL,
 FALSE, FALSE, NOW() - INTERVAL '25 minutes', NOW() - INTERVAL '25 minutes', NOW() - INTERVAL '25 minutes');

INSERT INTO tkt_message (
    id, tenant_id, ticket_id, msg_seq, sender_type, sender_id, visibility, content, created_at
) VALUES
(10001, 1, 1001, 1, 'CUSTOMER', 101, 'PUBLIC',
 '刚刚安全扫描告警发现 app_yf_jiguang_prod 的旧版密钥片段出现在测试脚本仓库，请立即协助吊销旧密钥并排查近 2 小时异常调用来源 IP。',
 NOW() - INTERVAL '20 minutes'),
(10002, 1, 1002, 1, 'CUSTOMER', 102, 'PUBLIC',
 'app_yf_bluewhale_01 当前 PRO 套餐 150 QPS 已触顶，日调用量达到 148.2 万次，Webhook 订单同步积压，需要排查限流维度并临时升配至 300 QPS。',
 NOW() - INTERVAL '35 minutes'),
(10003, 1, 1003, 1, 'CUSTOMER', 101, 'PUBLIC',
 '财务在 4 月 10 日误购了双份弹性配额包，订单号 YF-ORD-20260410-002 金额 3600 元，尚未启用第二份，申请部分退款 1800 元并确认红字专票冲销流程。',
 NOW() - INTERVAL '3 hours'),
(10004, 1, 1004, 1, 'CUSTOMER', 102, 'PUBLIC',
 '升级 Java SDK 至 2.4.0 后，支付结果回调接口校验 X-Yunfan-Signature 总是失败，本地打印的 timestamp 与请求体看起来一致，请求协助定位。',
 NOW() - INTERVAL '5 minutes'),
(10005, 1, 1005, 1, 'CUSTOMER', 101, 'PUBLIC',
 '已在 Azure AD 配置云帆 SAML 应用，但新入职研发首次登录跳转回来提示缺少 email 或 department 属性，如何修改断言映射？',
 NOW() - INTERVAL '23 hours'),
(10006, 1, 1006, 1, 'CUSTOMER', 101, 'PUBLIC',
 '订单 YF-ORD-20260401-001 已对公打款完成，需要开具数电增值税专用发票并发送至财务邮箱 finance@acme-tech.cn。',
 NOW() - INTERVAL '48 hours'),
(20001, 2, 2001, 1, 'CUSTOMER', 201, 'PUBLIC',
 '追踪显示运单 XHUS202604058821 触发美国海关 CBP 随机查验，提示缺失原产地声明与 HS 编码归类说明，请协助确认补报模板及放行时效。',
 NOW() - INTERVAL '30 minutes'),
(20002, 2, 2002, 1, 'CUSTOMER', 201, 'PUBLIC',
 '德国汉堡仓签收时发现 3 箱电子配件外箱受潮破损，已附 POD 签收异常备注与开箱视频，申请按投保保额赔付 2400 元。',
 NOW() - INTERVAL '25 minutes');

-- 4. Knowledge Base Documents (kb_document): 60 Yunfan + 10 Xinghe
-- =====================================================================
-- 4.1 Yunfan - ACCOUNT_AUTH (12 docs: YF-ACC-001 ~ YF-ACC-012)
-- =====================================================================
INSERT INTO kb_document (
    tenant_id, doc_code, title, category, summary, content, tags_json, status, version, source_type, created_by
) VALUES
(1, 'YF-ACC-001', '企业 SAML 2.0 单点登录（SSO）接入与断言映射指南', 'ACCOUNT_AUTH',
 '说明云帆开放平台配置 Azure AD、Okta、飞书企业版 SAML 2.0 SSO 的 SP 元数据与必填属性映射规范。',
 '【适用范围】企业版及以上租户。\n【SP 元数据参数】\n1. Entity ID：`https://sso.yunfan.io/saml/metadata/{tenantCode}`\n2. ACS 回调地址：`https://sso.yunfan.io/saml/acs/{tenantCode}`\n3. NameID 格式：`urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress`\n【必填断言属性】\n- `email`（必填，用于唯一匹配租户内用户）\n- `displayName`（必填，用于展示姓名）\n- `department`（可选，开启自动分组同步时必填）\n【常见错误码与排查】\n- `ERR_SSO_ATTR_MISSING`：IdP 返回的 SAML Assertion 中缺少 `email` 或属性名大小写不匹配，请使用 SAML-Tracer 抓包检查 Attribute Name。\n- `ERR_SSO_CERT_EXPIRED`：IdP 签名证书已过期，需在控制台「安全设置 -> SSO」上传新 X.509 公钥证书（支持双证书平滑轮换 7 天）。',
 '["SSO","SAML","AzureAD","Okta","ERR_SSO_ATTR_MISSING"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-002', 'OIDC / OAuth 2.0 企业身份源配置与 Token 校验排障', 'ACCOUNT_AUTH',
 '指导企业通过 OIDC 协议对接云帆控制台登录，涵盖回调白名单、PKCE 开关与常见 401 报错排查。',
 '【配置步骤】\n1. 在企业 IdP 创建 Web 应用，授权模式选择 `Authorization Code + PKCE`。\n2. 将云帆回调地址 `https://console.yunfan.io/auth/oidc/callback` 加入 Redirect URI 白名单。\n3. 在云帆控制台填写 `Issuer URL`、`Client ID`、`Client Secret`，Scope 至少包含 `openid profile email`。\n【常见错误码】\n- `ERR_OIDC_NONCE_INVALID`：浏览器禁用第三方 Cookie 或多标签页并发登录导致 state/nonce 失效，清理缓存后单页重试。\n- `ERR_OIDC_JWKS_TIMEOUT`：云帆服务端无法访问企业内网私有 IdP 的 `.well-known/openid-configuration`，请放行云帆出口 IP 段 `47.110.28.0/24`。\n- 若开启「强制企业 SSO 登录」，除主管理员保留应急密码通道外，其余成员禁止使用账号密码直登。',
 '["OIDC","OAuth2","PKCE","ERR_OIDC_JWKS_TIMEOUT"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-003', 'RBAC 子账号角色矩阵与最小权限授予规范', 'ACCOUNT_AUTH',
 '详解云帆开放平台预置角色权限边界、自定义策略 JSON 语法及子账号越权 403 排查步骤。',
 '【预置角色矩阵】\n1. `TENANT_OWNER`：租户唯一主管理员，拥有账单支付、注销租户、转让主管理员权限。\n2. `ADMIN`：具备成员管理、应用密钥管理、Webhook 与审计日志查看权限，不可注销租户。\n3. `DEVELOPER`：仅可管理被授权的应用（App）配置、查看调用日志与调试工具，无权查看发票与账单。\n4. `FINANCE`：仅可查看账单明细、申请开票与提交退款工单，无法查看 API Secret。\n【报错排查】\n- 接口返回 `403 ERR_RBAC_DENIED`：检查子账号绑定的策略是否包含目标资源 ARN（如 `yf:app:app_prod:*`）。\n- 显式 `Deny` 优先级高于 `Allow`；修改权限策略后，需等待最多 60 秒缓存生效或让子账号重新登录刷新 JWT。',
 '["RBAC","子账号","权限策略","ERR_RBAC_DENIED"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-004', '多因素认证（MFA）绑定、备用恢复码与解绑流程', 'ACCOUNT_AUTH',
 '介绍 TOTP 动态口令绑定方式、手机丢失后的自助恢复码使用及管理员强制重置 MFA 流程。',
 '【绑定规范】\n云帆支持基于 RFC 6238 的 TOTP 验证器（Google Authenticator、Microsoft Authenticator、1Password），每 30 秒生成 6 位动态码。\n【时间漂移报错 `ERR_MFA_CODE_INVALID`】\n若连续输入正确口令仍失败，请检查手机系统时间是否开启「自动同步网络时间」，服务器允许最大时钟偏差为 ±30 秒。\n【手机遗失解绑流程】\n1. 优先使用绑定时下载的 8 组一次性备用恢复码登录并重新绑定。\n2. 若恢复码同时遗失：普通子账号可联系本租户 `ADMIN` 在「成员管理 -> 安全操作」执行「重置 MFA」；主管理员重置需提交工单并附带加盖公章的企业授权函，安全团队将在 2 个工作日内人工核验后解绑。',
 '["MFA","TOTP","二次验证","ERR_MFA_CODE_INVALID"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-005', '账号连续输错密码锁定与解锁规则', 'ACCOUNT_AUTH',
 '说明登录防暴力破解锁定阈值、自动解锁冷却时间及管理员提前解锁操作路径。',
 '【防爆破风控策略】\n1. 同一账号在 15 分钟内连续密码错误 5 次，将触发保护性锁定，返回错误码 `ERR_AUTH_ACCOUNT_LOCKED`。\n2. 默认自动解锁时间为 30 分钟；锁定期间即使输入正确密码仍会拒绝登录。\n3. 同一出口 IP 在 5 分钟内对不同账号尝试登录失败超过 30 次，将触发 IP 级人机校验或临时封禁 1 小时。\n【提前解锁方法】\n- 方式一：点击登录页「忘记密码」，通过已绑定企业邮箱完成重置后立即解锁。\n- 方式二：联系租户管理员在「成员管理」列表中点击「解除登录锁定」，操作将写入安全审计日志。',
 '["账号锁定","暴力破解","ERR_AUTH_ACCOUNT_LOCKED","解锁"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-006', '企业主管理员（Tenant Owner）权限转让与交接步骤', 'ACCOUNT_AUTH',
 '规范企业人员离职或组织架构调整时，主管理员权限安全交接的前置条件与操作流程。',
 '【前置条件】\n1. 接收方必须是同一租户下状态为 `ACTIVE` 且已完成邮箱验证与 MFA 绑定的 `ADMIN` 账号。\n2. 当前租户不存在处理中的注销申请或未结清逾期账单。\n【标准转让步骤】\n1. 原主管理员登录控制台，进入「组织设置 -> 管理员转让」。\n2. 选择目标管理员账号，完成原主管理员的短信/TOTP 双重验证。\n3. 系统向接收方企业邮箱发送有效期 24 小时的确认链接；接收方确认后，原主管理员自动降级为普通 `ADMIN`。\n【原主管理员已离职无法操作】\n请由新负责人提交工单，附上营业执照副本扫描件、法人签字或加盖公章的《主管理员变更说明函》及新管理员身份证件脱敏影印件，人工审核通过后 1 个工作日内完成变更。',
 '["主管理员","权限转让","离职交接"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-007', 'SCIM 2.0 组织架构与员工离职自动停用配置', 'ACCOUNT_AUTH',
 '介绍如何通过 SCIM 2.0 协议自动同步企业通讯录，实现员工离职秒级吊销云帆账号与会话。',
 '【功能说明】\n企业版租户可启用 SCIM 2.0（RFC 7644），实现从飞书、钉钉、Okta、Azure AD 自动推送成员新增、部门变更与离职停用事件。\n【接入端点】\n- Base URL：`https://api.yunfan.io/scim/v2`\n- 鉴权方式：在控制台生成长期 SCIM Bearer Token（有效期 365 天，到期前 30 天邮件提醒轮换）。\n【离职停用行为】\n当 IdP 推送 `PATCH /Users/{id}` 将 `active` 置为 `false` 时，云帆在 5 秒内完成：\n1. 禁用该账号登录并强制失效其所有活跃 JWT 会话；\n2. 保留其历史工单与操作审计记录（不做物理删除以满足合规要求）；\n3. 不会自动吊销其创建的企业级 App 密钥（应用级密钥归属租户，需单独核查轮换）。',
 '["SCIM","离职停用","通讯录同步"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-008', '多环境工作空间（Prod/Staging/Dev）权限隔离方案', 'ACCOUNT_AUTH',
 '指导企业利用项目空间与标签策略隔离生产与测试环境，避免测试人员误改线上配置。',
 '【隔离设计】\n云帆开放平台在单个租户下支持创建最多 20 个环境空间（Workspace），推荐按 `prod`、`staging`、`dev` 划分。\n【权限隔离最佳实践】\n1. 为生产空间绑定独立审批流：生产 App 的密钥重置、Webhook 地址修改必须由至少 1 名 `ADMIN` 二次审批。\n2. 禁止将同一套 `app_id` 同时用于压测与生产；测试空间默认限流上限为生产套餐的 20%，且不计入生产 SLA 违约统计。\n3. 研发子账号默认仅授予 `dev`/`staging` 的读写权限及 `prod` 的只读日志权限，防止误删生产路由规则。',
 '["多环境","Workspace","权限隔离","生产保护"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-009', '企业登录邮箱域名验证与自动归属规则', 'ACCOUNT_AUTH',
 '说明如何通过 DNS TXT 记录验证企业域名所有权，开启同域名员工邀请与安全域约束。',
 '【验证步骤】\n1. 在控制台「组织设置 -> 域名验证」输入企业域名（如 `acme-tech.cn`），获取唯一验证码 `yunfan-domain-verify=xxxx`。\n2. 前往域名解析商添加一条主机记录为 `@` 的 `TXT` 记录，等待 DNS 生效（通常 5~15 分钟）。\n3. 点击「立即验证」，通过后即可启用域名级安全策略。\n【验证失败排查】\n- `ERR_DNS_TXT_NOT_FOUND`：使用 `dig TXT acme-tech.cn` 或 `nslookup -type=TXT` 确认公网权威 DNS 已返回完整字符串，注意不要在值两端多加引号。\n- 同一企业域名同一时间只能被一个云帆租户验证，若提示已被占用请联系客服核验域名归属权。',
 '["域名验证","DNS","TXT记录","ERR_DNS_TXT_NOT_FOUND"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-010', '会话有效期、并发登录限制与强制下线机制', 'ACCOUNT_AUTH',
 '说明控制台 JWT 会话超时时间配置、空闲登出策略以及疑似被盗号时的全端踢下线操作。',
 '【默认会话策略】\n1. 控制台访问令牌默认有效期为 12 小时，支持租户管理员在「安全设置」中调整为 2 小时 ~ 24 小时。\n2. 开启「空闲自动登出」后，若连续 30 分钟无交互操作，前端自动清理本地凭证并跳转 `/login`。\n3. 同一账号默认允许最多 5 台设备同时在线，超出时按 FIFO 策略踢出最早登录设备。\n【应急强制下线】\n发现异常登录告警时，用户可在「个人中心 -> 登录设备」一键吊销所有其他会话；管理员也可在成员详情页点击「强制下线」，后端将递增该用户的会话版本号，旧 Token 在 1 分钟内全部失效返回 `401`。',
 '["会话管理","JWT","强制下线","空闲登出"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-011', '租户级 IP 登录白名单配置与误配自救指南', 'ACCOUNT_AUTH',
 '说明如何限制控制台仅允许公司办公网/VPN 出口 IP 访问，以及管理员不慎锁死自己时的自救通道。',
 '【配置规则】\n1. 支持配置最多 50 条 IPv4 CIDR 网段（如 `203.0.113.0/24`），不支持 `0.0.0.0/0` 以外的通配写法。\n2. 仅作用于控制台 Web 登录与管理 API，不影响业务侧 OpenAPI 调用（OpenAPI 需在应用级单独配置调用白名单）。\n【报错与误配自救】\n- 非白名单 IP 登录将返回 `403 ERR_IP_NOT_ALLOWED`。\n- 保存白名单前系统会自动校验当前操作者的出口 IP 是否在列表内；若因公司 VPN 出口 IP 变更导致全员无法登录，可由主管理员使用绑定手机号/邮箱在登录页发起「应急 15 分钟白名单豁免」，通过 MFA 校验后进入控制台修正网段。',
 '["IP白名单","CIDR","ERR_IP_NOT_ALLOWED","应急豁免"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-ACC-012', '子账号批量导入模板规范与常见校验失败原因', 'ACCOUNT_AUTH',
 '提供 CSV 批量导入企业成员的字段规范、单次上限及重复邮箱/角色名错误处理说明。',
 '【导入规范】\n1. 单次上传 CSV 文件不超过 500 行，编码必须为 `UTF-8`（可带 BOM）。\n2. 必填列：`username`、`email`、`display_name`、`role`；可选列：`skill_groups`（多个组编码用英文分号 `;` 分隔）。\n3. `role` 仅允许 `CUSTOMER`、`DEVELOPER`、`FINANCE`、`ADMIN`，区分大小写。\n【常见失败原因】\n- `ERR_IMPORT_DUP_EMAIL`：邮箱在当前租户已存在或在同一个 CSV 内重复出现。\n- `ERR_IMPORT_INVALID_USERNAME`：用户名仅支持 4~32 位字母、数字、下划线或连字符。\n- 导入采用整批预校验模式：若存在任意错误行，系统会导出带错误原因列的回执 CSV，修正后重新上传不会产生重复数据。',
 '["批量导入","CSV","子账号","ERR_IMPORT_DUP_EMAIL"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

-- =====================================================================
-- 4.2 Yunfan - BILLING_REFUND (12 docs: YF-BIL-001 ~ YF-BIL-012)
-- =====================================================================
(1, 'YF-BIL-001', '云帆开放平台 7 天无理由退款与按比例退款规则', 'BILLING_REFUND',
 '明确订阅套餐、弹性配额包与增值服务包的退款资格、金额计算公式及原路退回时效。',
 '【退款资格规则】\n1. 新购订阅套餐（专业版/企业版）：支付后 7 个自然日内且累计 API 调用量低于套餐月度额度的 5%，支持全额无理由退款。\n2. 超过 7 天申请退订年付/季付套餐：按「已使用整月数（不足一月按一月计）× 标准月单价」扣除已消耗费用，剩余金额原路退回，已享受的年付折扣不予折算保留。\n3. 弹性配额包/加油包：未产生消耗（`daily_used = 0`）或因重复下单误购时，支持在支付后 30 天内全额或部分退还未使用份额。\n【审批与到账时效】\n- 单笔退款金额 ≤ 500 元由财务系统自动审核；＞ 500 元须经主管（SUPERVISOR）审批。\n- 审批通过后，支付宝/微信 B2B 渠道 1~3 个工作日到账，对公银行转账 3~5 个工作日原路退回。',
 '["退款规则","7天无理由","部分退款","到账时效"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-002', '增值税专用发票与数电发票开具指南', 'BILLING_REFUND',
 '说明云帆数电普票/专票申请条件、抬头资质审核、合并开票及邮箱重发操作。',
 '【开票范围与时效】\n1. 仅限已完成实付且状态为 `PAID` 的订单（赠送代金券抵扣部分不计入开票金额）。\n2. 支付成功后 365 天内均可在「费用中心 -> 发票管理」勾选单笔或多笔订单合并申请。\n3. 数电发票（全面数字化电子发票）提交后通常 10 分钟内自动开具，PDF 与 OFD 版式文件同步推送至预留财务邮箱。\n【专票必填资质】\n需准确填写企业全称、统一社会信用代码（税号）、注册地址、固定电话、开户行及银行账号；信息变更后不影响已开具发票，仅对新申请生效。',
 '["增值税专票","数电发票","合并开票","费用中心"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-003', '已开发票订单发生退款时的红字发票冲销流程', 'BILLING_REFUND',
 '说明已开具数电专票/普票后申请全额或部分退款时，红字信息表确认与退款放行联动规则。',
 '【核心规则】\n根据税务合规要求，若原订单已开具增值税发票，退款前必须完成对应金额的红字冲销：\n1. **尚未勾选抵扣的数电发票**：由云帆财务侧直接发起红字信息确认单并开具红字发票，无需客户额外操作，1 个工作日内完成。\n2. **客户已在税局平台勾选抵扣的专票**：需客户财务登录「电子税务局 -> 蓝字发票开具/红字确认单」确认云帆发起的红字确认单（72 小时内有效）。\n3. **部分退款场景**：仅冲销退款差额部分并重开差额蓝字票，或全额红冲后按实际保留金额重开新票。\n【进度查询】红字发票状态为 `ISSUED` 后，系统自动触发退款打款队列，无需重复提交退款单。',
 '["红字发票","发票冲销","部分退款","税务合规"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-004', '对公银行转账汇款认领与入账延迟排查', 'BILLING_REFUND',
 '指导企业通过线下对公转账支付订阅订单时的备注要求、水单上传及未及时入账排查方法。',
 '【汇款规范】\n1. 请严格按照订单页生成的专属收款子账号或云帆对公户名转账，并在附言栏填写 18 位订单号（如 `YF-ORD-20260401-001`）。\n2. 跨行大额转账工作时间（09:00-17:00）通常 30 分钟内自动认领；节假日或超 5 万元非工作时间顺延至下一工作日。\n【超过 2 小时未入账排查】\n- 核对付款方户名是否与云帆企业认证主体一致；若由关联子公司代付，需在「费用中心 -> 汇款认领」上传加盖公章的《代付说明》及银行电子回单。\n- 若忘记填写附言订单号，请提交工单并附转账金额、流水号与回单截图，财务人员将在 4 小时内人工核销。',
 '["对公转账","汇款认领","银行回单","入账延迟"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-005', '自动续费扣款规则、关闭路径与误扣处理', 'BILLING_REFUND',
 '说明订阅套餐自动续费的扣款时间点、提前提醒机制、随时关闭入口及误扣退款处理。',
 '【扣款时间与提醒】\n1. 开启自动续费的套餐，系统会在到期前 7 天、前 3 天通过站内信与财务邮箱发送续费提醒。\n2. 实际自动扣款发生在到期当日 02:00（UTC+8），优先扣除账户可用余额，不足时尝试签约代扣渠道。\n【关闭自动续费】\n管理员或财务角色可随时前往「费用中心 -> 订阅管理」关闭自动续费，关闭后当前已付费周期服务不受任何影响。\n【误扣申诉】\n若在到期前已提交关闭但因系统延迟仍发生扣款，或忘记关闭导致续费后 72 小时内未继续使用新周期，可提交工单申请原路全额退回。',
 '["自动续费","扣款提醒","误扣退款"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-006', '按量超额计费阶梯单价与日账单对账方法', 'BILLING_REFUND',
 '详解超出套餐日调用量后的超额按量计费规则、阶梯费率以及如何导出小时级明细对账。',
 '【超额计费开关】\n云帆默认开启「到量限流不自动产生超额费用」保护策略。仅当管理员主动开启「弹性超额按量计费」后，超出日配额的请求才按量结算：\n- 0 ~ 100 万次超额：12 元 / 万次\n- 100 万 ~ 500 万次超额：9 元 / 万次\n- 500 万次以上：7 元 / 万次\n【账单异议排查】\n1. 进入「费用中心 -> 用量明细」按 `app_id` 与小时粒度导出 CSV，对比自身业务网关日志。\n2. 注意：`429` 限流拒绝请求与 `401` 鉴权失败请求**不计入**有效计费调用量；业务 `200`/`400`/`404` 响应计入调用量。',
 '["按量计费","超额账单","对账","阶梯单价"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-007', '账单欠费宽限期、服务降级与数据保留政策', 'BILLING_REFUND',
 '说明套餐到期或按量账单欠费后的宽限期时长、限流降级阶梯以及数据彻底清理周期。',
 '【欠费与到期生命周期】\n1. **宽限期（到期后 1~7 天）**：控制台与历史数据可正常查看，API 仍可调用但 QPS 降至原套餐的 50%，并每日发送欠费预警。\n2. **服务冻结期（到期后 8~30 天）**：OpenAPI 全面暂停并返回 `402 ERR_BILLING_SUSPENDED`，Webhook 停止投递，但配置、知识库与日志完整保留。\n3. **数据清理期（超过 30 天未续费）**：系统发出最终通知后 72 小时内释放专属出口 IP 与归档日志，核心业务数据不可恢复。\n【恢复服务】补缴欠款或续费成功后，API 与 Webhook 将在 3 分钟内自动恢复正常配额。',
 '["欠费","宽限期","ERR_BILLING_SUSPENDED","数据保留"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-008', '企业年度合同签订、电子签章与纸质盖章寄送流程', 'BILLING_REFUND',
 '指导企业采购团队在平台自助生成标准 SaaS 服务合同、走电子签或申请纸质盖章寄送。',
 '【自助签章流程】\n1. 在「费用中心 -> 合同管理」勾选已支付或待支付的订单，点击「生成标准合同」。\n2. 核对甲方主体名称、税号与联系地址后，点击「申请电子盖章」，系统 1 分钟内返回带云帆电子公章的 PDF 合同（具备同等法律效力）。\n【纸质合同与非标条款】\n- 如需加盖实体骑缝章的纸质合同（一式两份），可在合同详情页填写收件地址，默认顺丰到付（年付 ≥ 2 万元包邮），3 个工作日内寄出。\n- 如贵司需要修订保密协议（NDA）或 SLA 违约赔偿条款，请提交工单转法务商务团队走非标合同评审。',
 '["合同管理","电子签章","纸质合同","NDA"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-009', '代金券、新客满减券与 SLA 违约补偿券使用规则', 'BILLING_REFUND',
 '说明各类优惠券与 SLA 补偿券的适用产品范围、叠加限制及退款时的退券规则。',
 '【使用规则】\n1. **新客满减券**：仅适用于首次购买专业版/企业版订阅，不可用于弹性加油包与续费订单。\n2. **SLA 违约补偿券**：无使用门槛，可抵扣后续任意订阅续费或增值包，有效期 180 天。\n3. 单笔订单最多使用 1 张代金券，不可与限时特惠活动叠加；代金券抵扣金额不开具发票、不可提现。\n【退款退券说明】\n全额退款时，若代金券仍在有效期内则自动退回账户；若已过期则不予补发。部分退款不退还已核销代金券。',
 '["代金券","补偿券","SLA赔偿","优惠规则"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-010', '预算预警阈值设置与钉钉/飞书账单告警对接', 'BILLING_REFUND',
 '介绍如何为月度消费设置多级预警阈值，防止弹性调用激增导致费用超支。',
 '【配置路径】\n进入「费用中心 -> 预算管理」，创建月度或季度预算，可设置 50%、80%、100% 三个预警水位。\n【通知渠道】\n支持同时推送至财务邮箱、短信以及钉钉/飞书群机器人 Webhook（需在机器人安全设置中添加关键词「云帆账单」）。\n【自动熔断联动】\n企业版支持开启「达到预算 100% 时自动关闭弹性超额计费」，开启后超出套餐部分将转为返回 `429` 限流而非继续扣费，彻底杜绝异常脚本跑飞造成的天价账单。',
 '["预算预警","账单告警","防超支","Webhook"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-011', '套餐升降级（Pro ↔ Enterprise）差价折算公式说明', 'BILLING_REFUND',
 '清晰给出订阅周期内升级高配套餐的即时补差算法及降级生效时机说明。',
 '【套餐升级（立即生效）】\n升级补差公式：`应付差价 = (新套餐日单价 - 原套餐日单价) × 剩余有效天数`。\n- 支付差价后，新的 QPS 上限、日配额与企业版功能（SSO、SCIM、180 天审计日志）在 60 秒内生效。\n- 原套餐到期日期保持不变，不重置计费周期。\n【套餐降级（次周期生效）】\n- 为避免影响线上业务，已支付周期内不支持立即降级退款；可预约「次周期生效降级」，到期续费时自动按低配套餐结算。\n- 降级前请确保成员数、环境空间数与活跃 App 数量不超过目标套餐上限，否则预约将校验失败。',
 '["套餐升级","差价折算","降级规则","订阅变更"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-BIL-012', '重复扣款与支付掉单（已扣款但订单仍显示未支付）排查', 'BILLING_REFUND',
 '提供支付成功但订单状态未更新或银行卡被扣款两次时的快速核查与自动对账说明。',
 '【支付掉单排查】\n1. 若第三方支付渠道已扣款但云帆订单仍显示 `UNPAID`，请勿立即重复支付，先等待 3~5 分钟等待渠道异步回调补单。\n2. 超过 5 分钟仍未更新，点击订单页「刷新支付状态」触发主动查单；若仍异常，记录渠道交易流水号并提交工单。\n【重复扣款处理】\n云帆支付网关按 `order_no` 强制幂等，若因网络抖动产生同一订单双笔入账，每日 04:00 财务对账任务会自动识别重复流水并在 24 小时内原路退回多余款项，同时发送站内通知。',
 '["重复扣款","支付掉单","对账","幂等"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107);

-- =====================================================================
-- 4.3 Yunfan - API_INTEGRATION (12 docs: YF-API-001 ~ YF-API-012)
-- =====================================================================
INSERT INTO kb_document (
    tenant_id, doc_code, title, category, summary, content, tags_json, status, version, source_type, created_by
) VALUES
(1, 'YF-API-001', 'OpenAPI 请求签名算法（HMAC-SHA256）与 401 鉴权排障', 'API_INTEGRATION',
 '详细说明云帆 OpenAPI v2 的请求头签名构造规范及 ERR_SIG_INVALID、ERR_TIMESTAMP_SKEW 常见原因。',
 '【签名原文格式】\n`canonical = "{HTTP_METHOD}\n{PATH_WITH_QUERY}\n{X-Yunfan-Timestamp}\n{X-Yunfan-Nonce}\n{SHA256_HEX(raw_body)}"`\n使用 App Secret 对 `canonical` 计算 HMAC-SHA256 并转为小写十六进制，放入请求头 `X-Yunfan-Signature`。\n【常见错误码与排查】\n- `401 ERR_SIG_INVALID`：最常见原因是业务框架对 JSON Body 做了重新序列化（字段顺序或空格改变），必须对**实际发出的原始字节流**计算 SHA-256；GET 请求空 Body 的哈希固定为 `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`。\n- `401 ERR_TIMESTAMP_SKEW`：客户端时间与标准 UTC 时间偏差超过 ±300 秒，请检查容器宿主机 NTP 同步状态。\n- `401 ERR_NONCE_REPLAYED`：相同 `X-Yunfan-Nonce` 在 5 分钟内重复提交，请为每次重试重新生成 UUID。',
 '["API签名","HMAC","ERR_SIG_INVALID","ERR_TIMESTAMP_SKEW"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-002', 'Webhook 回调验签失败（ERR_WEBHOOK_SIG_MISMATCH）排查清单', 'API_INTEGRATION',
 '针对 Java/Node/Python 服务端接收云帆 Webhook 时验签失败的 5 大根因与修复代码示例。',
 '【Webhook 签名格式】\n云帆推送回调时携带请求头 `X-Yunfan-Timestamp` 与 `X-Yunfan-Signature`（格式为 `v1=<hex>`），签名原文为：`"{timestamp}.{raw_request_body}"`，密钥为控制台「Webhook 管理」中独立生成的 `whsec_xxx`（注意不是 App Secret！）。\n【高频排障清单】\n1. **混用密钥**：误将 OpenAPI 的 `App Secret` 当作 Webhook Signing Secret 使用。\n2. **Body 被中间件篡改**：Spring Boot / Express 在 Controller 反序列化后再 `JSON.stringify` 会破坏原始空白或 Unicode 转义，必须读取原始 `byte[]`。\n3. **Java SDK 2.4.0 变更**：自 2.4.0 起 `WebhookVerifier.verify()` 强制要求传入带 `v1=` 前缀的完整 header 值，切勿自行截断。\n4. **反向代理修改编码**：检查 Nginx 是否开启了非预期转码或修改了 `Content-Length`。',
 '["Webhook","验签失败","ERR_WEBHOOK_SIG_MISMATCH","SDK"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-003', 'Webhook 重试退避策略、死信队列与手动重推操作', 'API_INTEGRATION',
 '说明 Webhook 投递超时判定、指数退避重试阶梯、连续失败熔断规则及控制台补推方法。',
 '【投递与重试规则】\n1. 接收端必须在 **5 秒** 内返回 HTTP `2xx` 状态码，超时或返回 `3xx/4xx/5xx` 均视为投递失败。\n2. 失败事件按指数退避最多重试 **8 次**：15s → 30s → 1m → 5m → 15m → 30m → 1h → 3h（总跨度约 5 小时）。\n3. 接收端接口务必异步落盘后再处理业务逻辑，避免同步写库耗时超过 5 秒引发重复推送。\n【自动熔断与死信重推】\n- 若某订阅地址连续 24 小时失败率 ≥ 95% 且失败次数 ≥ 100，系统将自动暂停推送并发送告警邮件。\n- 修复接口后，可在「开发者中心 -> Webhook 投递日志」筛选 `DEAD_LETTER` 状态事件，支持单条或按时间区间批量重推（保留最近 14 天死信）。',
 '["Webhook","重试策略","死信队列","幂等消费"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-004', '写接口幂等键（Idempotency-Key）规范与并发冲突 409 处理', 'API_INTEGRATION',
 '指导开发者正确使用 Idempotency-Key 防止网络超时重试导致的重复创建订单或重复扣款。',
 '【使用规范】\n所有非幂等 `POST` 写接口（创建连接器任务、发起账单扣费、触发同步作业）均支持请求头 `Idempotency-Key`（长度 16~128 位，推荐 UUIDv4 或业务单号+操作类型）。\n【服务端行为】\n1. 首次请求处理完成后，结果在 Redis + DB 缓存 **24 小时**。\n2. 相同 `Idempotency-Key` 且请求体哈希一致的重复请求，直接返回首次响应并附带头 `X-Idempotency-Replayed: true`。\n3. 若首次请求仍在处理中，并发到达的同 Key 请求将返回 `409 ERR_IDEMPOTENCY_IN_PROGRESS`，客户端应退避 500ms 后重试。\n4. 若同 Key 但请求参数被修改，返回 `422 ERR_IDEMPOTENCY_PAYLOAD_MISMATCH`，请勿复用旧 Key 发起新业务请求。',
 '["幂等键","Idempotency-Key","409","重试安全"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-005', '网关返回 502/504 超时排查与客户端连接池调优建议', 'API_INTEGRATION',
 '分析云帆网关 502 Bad Gateway 与 504 Gateway Timeout 的差异、TraceId 抓取与超时参数建议。',
 '【错误码含义区分】\n- `502 ERR_UPSTREAM_BAD_GATEWAY`：多云连接器下游第三方 SaaS（如 ERP/CRM）主动断开 TLS 或返回非法响应。\n- `504 ERR_GATEWAY_TIMEOUT`：单次同步调用超过云帆网关默认 30 秒上游超时限制。\n【排查与优化步骤】\n1. 从响应头获取 `X-Yunfan-Trace-Id`，前往控制台「调用链日志」查看耗时分布（区分是云帆网关耗时还是下游目标库耗时）。\n2. 客户端 HTTP 连接池建议配置：`connectTimeout = 3s`、`readTimeout = 35s`，开启 HTTP/1.1 Keep-Alive（空闲回收 45s，小于云帆 LB 的 60s Idle Timeout，避免半关闭连接抛出 `NoHttpResponseException`）。\n3. 对单次返回超 5000 条记录的查询，请改用游标分页或异步导出任务接口。',
 '["502","504","超时排查","连接池","TraceId"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-006', 'Java / Python / Go 官方 SDK 安装、超时配置与版本兼容矩阵', 'API_INTEGRATION',
 '列出云帆官方多语言 SDK 最新稳定版、最低运行环境要求与自定义重试策略配置方式。',
 '【官方 SDK 版本矩阵】\n- **Java SDK** (`com.yunfan:yunfan-open-sdk:2.4.2`)：要求 JDK 17+，内置连接池与指数退避重试，默认仅对 `429/502/503/504` 自动重试最多 3 次。\n- **Python SDK** (`yunfan-sdk==2.3.1`)：要求 Python 3.10+，同时提供同步 `YunfanClient` 与异步 `AsyncYunfanClient`（基于 `httpx`）。\n- **Go SDK** (`github.com/yunfan-io/yunfan-go/v2`)：要求 Go 1.21+，支持标准 `context.Context` 取消传递。\n【升级注意事项】\n- v1.x SDK 已于 2026-01-01 进入维护终止期（EOL），不再支持新增加密套件与流式分页接口。\n- 若遇 `ERR_SDK_DESERIALIZE_FAIL`，请开启 `ignoreUnknownFields = true` 以兼容云帆向后兼容的新增响应字段。',
 '["SDK","Java","Python","Go","版本兼容"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-007', '大数据集游标分页（Cursor Pagination）与深度翻页性能优化', 'API_INTEGRATION',
 '解释为何禁止 offset 深度翻页及如何使用 next_cursor 稳定拉取百万级增量数据。',
 '【分页限制】\n为保障多租户数据库稳定，传统 `page/size` 分页最大允许 `offset + size <= 10,000`，超出将返回 `400 ERR_OFFSET_LIMIT_EXCEEDED`。\n【游标分页用法】\n1. 首次请求传 `limit=200`（上限 500）及排序维度 `updated_after=2026-04-01T00:00:00Z`。\n2. 响应返回 `data` 数组、`has_more` 布尔值与不透明字符串 `next_cursor`。\n3. 后续请求将 `cursor={next_cursor}` 传入直至 `has_more = false`。\n【注意事项】`next_cursor` 有效期为 30 分钟，过期返回 `400 ERR_CURSOR_EXPIRED`，需以最后一条记录的 `updated_at` 作为新起点重新拉取并按主键去重。',
 '["游标分页","Cursor","ERR_OFFSET_LIMIT_EXCEEDED","增量同步"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-008', '批量写入接口（Batch API）单批上限与部分成功处理模式', 'API_INTEGRATION',
 '说明云帆 Batch API 的单次条目上限、请求体体积限制及 207 Multi-Status 部分失败重试规范。',
 '【请求限制】\n- 单次 Batch 请求最多包含 **100 条**子项，HTTP Body 总大小不得超过 **2 MB**（超出返回 `413 ERR_PAYLOAD_TOO_LARGE`）。\n- 批量接口按「每 10 条子项折算 1 次有效配额」计费（不足 10 条按 1 次计）。\n【部分成功响应】\nBatch 接口采用部分成功语义：HTTP 状态码返回 `200`（或显式开启 `strict=false`），响应体包含 `succeeded_count`、`failed_count` 与逐条 `results[]`（每条含 `index`、`status`、`error_code`、`error_message`）。\n【重试建议】仅提取 `results[]` 中 `retryable = true` 的失败子项（如锁冲突 `ERR_LOCK_BUSY`）重新打包重试，不要整批重发以免污染已成功条目。',
 '["BatchAPI","批量写入","413","部分成功"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-009', '沙箱环境（Sandbox）联调指南与测试数据隔离说明', 'API_INTEGRATION',
 '指导开发者使用云帆 Sandbox 域名与测试密钥模拟支付回调、限流 429 与超时场景。',
 '【沙箱接入信息】\n- Sandbox Base URL：`https://sandbox-api.yunfan.io`\n- 密钥前缀：`yf_test_`（与生产 `yf_live_` 物理隔离，无法互相认证）。\n【故障注入请求头（仅 Sandbox 生效）】\n开发者可通过传入 `X-Yunfan-Mock-Scenario` 主动触发边界场景验证容错代码：\n- `RATE_LIMIT_429`：立即返回 429 与 `Retry-After: 3` 头。\n- `UPSTREAM_TIMEOUT_504`：延迟 5 秒后返回 504。\n- `WEBHOOK_REORDER`：乱序推送两条状态变更 Webhook 以验证消费端版本号防倒退逻辑。\n【数据清理】沙箱数据每周日凌晨 03:00 自动归档清理，请勿存放长期业务配置。',
 '["沙箱环境","Sandbox","故障注入","联调测试"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-010', 'TLS 1.2/1.3 证书校验失败与企业出口代理配置指南', 'API_INTEGRATION',
 '解决企业内网 Java/Python 调用云帆 API 时报 PKIX path building failed 或 SSLHandshakeException 问题。',
 '【协议要求】\n云帆 OpenAPI 网关强制启用 **TLS 1.2+**，已禁用 TLS 1.0/1.1 及弱加密套件（RC4/3DES/SHA1）。\n【常见证书报错排查】\n1. `PKIX path building failed`：通常由于企业内网出口部署了 HTTPS 流量审计代理（MITM 替换证书），或老旧 JDK 缺少 DigiCert Global Root G2 根证书。\n2. 解决方案：严禁在生产代码中全局关闭 SSL 证书校验（`TrustAllCerts`）；请将企业代理根证书导入 JVM `cacerts` 或通过 `REQUESTS_CA_BUNDLE` 环境变量指定受信任 CA 证书链。\n3. 如需通过 HTTP 代理出网，SDK 支持标准 `HTTPS_PROXY` 环境变量并自动兼容 `CONNECT` 隧道。',
 '["TLS","SSL","PKIX","出口代理","证书校验"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-011', '云帆专属出口 IP 白名单列表与内网回调防火墙放行', 'API_INTEGRATION',
 '提供云帆 Webhook 与连接器主动回源的固定公网 IP 列表及变更提前通知机制。',
 '【标准共享出口 IP 段】\n云帆向客户服务端推送 Webhook 或拉取数据时，使用以下固定出口 CIDR：\n- 华东（上海）主区：`47.110.28.0/26`\n- 华北（北京）备区：`39.106.142.64/26`\n【专属独享出口 IP 增值包】\n金融与政企客户可购买「专属出口 IP 包」，分配 2 个主备独享公网 IPv4，并在控制台直接查看绑定地址。\n【IP 变更保障】如因机房扩容需新增出口网段，云帆承诺至少提前 **30 天** 通过邮件与站内公告通知，并保持新旧 IP 并行过渡期不少于 15 天。',
 '["出口IP","防火墙白名单","Webhook回源","CIDR"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-API-012', 'API 版本演进（v1/v2）、弃用日落策略与平滑迁移清单', 'API_INTEGRATION',
 '说明云帆 REST API 版本号约定、Sunset 响应头规范及从 v1 迁移至 v2 的不兼容变更项。',
 '【版本兼容承诺】\n1. URL 路径中显式包含主版本号（如 `/v2/connectors/sync`）；同一主版本内仅做向后兼容扩展（新增可选字段、新增枚举值）。\n2. 接口计划下线前至少 **6 个月** 在响应头中注入 `Deprecation: true` 与 `Sunset: <HTTP-date>`。\n【v1 → v2 核心变更】\n- 鉴权头由 `Authorization: Basic` 全面升级为 HMAC-SHA256 签名（详见 `YF-API-001`）。\n- 金额字段统一由浮点数元改为整数分（`amount_cents`），彻底消除精度丢失。\n- 时间字段统一输出 RFC 3339 带时区格式（如 `2026-04-20T10:30:00+08:00`）。',
 '["API版本","Sunset","弃用策略","v2迁移"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

-- =====================================================================
-- 4.4 Yunfan - QUOTA_SUBSCRIPTION (12 docs: YF-QUO-001 ~ YF-QUO-012)
-- =====================================================================
(1, 'YF-QUO-001', '套餐版本对比（Starter / Pro / Enterprise）配额与 SLA 总览', 'QUOTA_SUBSCRIPTION',
 '完整对比云帆三档商业套餐的 QPS 上限、日调用额度、并发连接数、成员席位与 SLA 保障级别。',
 '【三档套餐核心指标】\n1. **入门版（STARTER）**：30 QPS / 日配额 20 万次 / 最多 3 个 App / 5 个成员席位 / 7 天日志保留 / 工单标准支持（无 SLA 赔偿）。\n2. **专业版（PRO）**：150 QPS / 日配额 150 万次 / 最多 10 个 App / 20 个成员席位 / 30 天日志保留 / 99.9% 可用性 SLA。\n3. **企业版（ENTERPRISE）**：500 QPS 起（支持定制至 5000 QPS）/ 日配额 500 万次起 / 无限 App / 无限成员 / 180 天审计归档 / 99.95% SLA + 专属架构师与 P0 10 分钟响应。\n【计费说明】日配额按自然日（UTC+8 00:00）自动重置，当日未用完额度不结转至次日。',
 '["套餐对比","PRO","ENTERPRISE","QPS","日配额"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-002', '429 RATE_LIMIT_EXCEEDED 限流维度解析与响应头读取指南', 'QUOTA_SUBSCRIPTION',
 '解析云帆网关多级限流（QPS 令牌桶、日配额、单接口并发）触发条件及 X-RateLimit 响应头含义。',
 '【三层限流维度】\n1. **应用级 QPS 令牌桶**：按 `app_id` 限制每秒突发请求数，突发桶容量默认为 QPS 上限的 1.5 倍。\n2. **应用级日调用配额**：达到 `daily_limit` 且未开启弹性超额计费时，后续请求统一返回 `429 ERR_DAILY_QUOTA_EXCEEDED`。\n3. **租户级并发保护**：单租户同时在途长连接请求上限为 `QPS × 2`。\n【标准限流响应头】\n- `X-RateLimit-Limit`：当前窗口配额上限\n- `X-RateLimit-Remaining`：剩余可用次数\n- `Retry-After`：建议等待秒数（客户端务必按此值 + 随机抖动 100~300ms 退避重试，避免雪崩）。',
 '["429","限流","RATE_LIMIT_EXCEEDED","Retry-After","令牌桶"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-003', '大促/峰值活动期间临时 QPS 扩容申请与生效流程', 'QUOTA_SUBSCRIPTION',
 '说明电商大促、发版压测等业务高峰场景下申请临时提升 QPS 的前置提前量、计费与回落机制。',
 '【申请规则】\n1. **常规临时扩容（≤ 2 倍当前 QPS）**：专业版与企业版客户可在控制台自助购买「7 天峰值扩容包」或提单申请，审核通过后 **10 分钟内** 热生效，无需重启应用或更换密钥。\n2. **超大规模保障（＞ 1000 QPS）**：请至少提前 **3 个工作日** 提交工单，提供预计峰值 QPS、热点接口清单与活动起止时间，以便云帆网关团队预分配独享集群资源。\n3. **自动回落**：临时扩容到期后将平滑恢复至原套餐水位，到期前 2 小时发送站内信提醒，不会直接中断现有长连接。',
 '["临时扩容","大促保障","QPS提升","峰值"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-004', '弹性配额加油包购买、抵扣优先级与有效期说明', 'QUOTA_SUBSCRIPTION',
 '说明按次购买的弹性配额包与套餐自带日配额之间的消耗顺序及跨月有效周期。',
 '【抵扣优先级】\n每日请求按以下顺序扣减额度：\n1. 优先消耗套餐自带「每日免费/固定配额」；\n2. 日配额耗尽后，自动扣减已购买的「弹性配额加油包」（按到期时间先近后远 FIFO 扣减）；\n3. 仅当加油包余量为 0 且开启了超额按量开关时，才产生按量后付费账单。\n【有效期与共享范围】\n- 弹性配额包自支付日起 **180 天** 有效，支持同租户下所有 `ACTIVE` 状态的应用共享使用。\n- 余量低于 10% 时自动推送预警通知至管理员与财务邮箱。',
 '["加油包","弹性配额","抵扣顺序","有效期"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-005', '多应用（App）共享配额池与子应用配额上限切分', 'QUOTA_SUBSCRIPTION',
 '指导企业如何在同一租户下为不同业务线 App 分配独立 QPS/日调用配额，防止单个非核心应用打满全局额度。',
 '【配置能力】\n企业版租户可将租户总配额按比例或绝对值切分给各个 `app_id`：\n- 例如租户总配额 500 QPS，可为 `app_yf_jiguang_prod` 保底分配 400 QPS，为 `app_yf_jiguang_stg` 硬限制上限 50 QPS。\n- 支持勾选「允许闲置借用」：当其他 App 未用满时，核心生产 App 可弹性借用租户池内空闲 QPS，一旦其他 App 流量上升立即自动让出。\n【排障提示】若租户总用量未满但单个 App 报 `429 ERR_APP_QUOTA_CAPPED`，请检查「应用管理 -> 配额切分」是否对该 App 设置了硬上限。',
 '["配额切分","多应用","资源隔离","ERR_APP_QUOTA_CAPPED"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-006', 'API 用量监控大盘、实时水位告警与 Prometheus 指标导出', 'QUOTA_SUBSCRIPTION',
 '介绍如何查看分钟级 QPS/延迟趋势、配置配额告警以及通过 Prometheus 拉取租户用量指标。',
 '【监控指标】\n控制台「可观测性 -> 用量监控」提供 1 分钟粒度实时图表，支持按 `app_id`、接口路径、HTTP 状态码下钻，展示 QPS、P50/P95/P99 延迟、4xx/5xx 错误率与日配额消耗百分比。\n【告警策略】\n建议至少配置两条基础告警：\n1. 日配额使用率 ≥ 80%（Warning）与 ≥ 95%（Critical）；\n2. 连续 3 分钟 `429` 比例 > 5% 或 `5xx` 比例 > 1%。\n【Prometheus 对接】企业版可在控制台生成只读 Metrics Token，通过 `https://api.yunfan.io/metrics/v1/prometheus` 每 30 秒拉取 `yunfan_api_requests_total` 与 `yunfan_quota_remaining_ratio` 指标接入自有 Grafana。',
 '["用量监控","Prometheus","Grafana","水位告警"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-007', '长连接 / WebSocket / SSE 并发连接数配额与保活规范', 'QUOTA_SUBSCRIPTION',
 '说明实时订阅推送通道的最大并发连接数限制、心跳间隔要求及 429 连接数超限排查。',
 '【并发连接上限】\n- STARTER：最多 20 条并发长连接\n- PRO：最多 200 条并发长连接\n- ENTERPRISE：最多 2,000 条并发长连接（支持定制扩容）\n【保活与防泄漏】\n1. 客户端需每 **30 秒** 发送一次 Ping 心跳，服务端连续 90 秒未收到心跳将主动关闭连接并释放配额。\n2. 常见故障 `429 ERR_WS_CONN_LIMIT` 多由前端组件卸载未调用 `close()` 或后端微服务重连风暴导致；可在控制台「实时连接诊断」查看当前活跃连接来源 IP 并一键清理僵尸连接。',
 '["WebSocket","SSE","并发连接","心跳保活","ERR_WS_CONN_LIMIT"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-008', '企业版专属资源池（Dedicated Gateway）隔离与 SLA 承诺', 'QUOTA_SUBSCRIPTION',
 '介绍企业版可选的独享网关集群部署方案、99.95% 可用性计算口径与 SLA 违约赔偿标准。',
 '【独享网关优势】\n购买独享网关增值包后，租户流量路由至物理隔离的独立节点组，完全免受其他租户突发流量噪音影响，支持自定义网关超时（最高 120s）与自定义域名接入（如 `api.acme-tech.cn`）。\n【SLA 可用性保障与赔偿】\n月度服务可用性 = `(月度总分钟数 - 不可用分钟数) / 月度总分钟数`：\n- 99.90% ~ 99.95%：赠送当月服务费 10% 补偿券\n- 99.00% ~ 99.90%：赠送当月服务费 25% 补偿券\n- 低于 99.00%：赠送当月服务费 50% 补偿券\n客户需在故障发生次月 15 日前提交工单附带 TraceId 申请核验赔偿。',
 '["独享网关","SLA","可用性赔偿","企业版"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-009', '成员席位（Seat）增购、闲置回收与只读观察员免费配额', 'QUOTA_SUBSCRIPTION',
 '说明控制台坐席/成员席位计费口径、停用成员后席位自动释放及观察员角色配额规则。',
 '【席位计费规则】\n1. 仅统计状态为 `ACTIVE` 的内部员工账号（`ADMIN`、`DEVELOPER`、`FINANCE`、`AGENT`、`SUPERVISOR`）；终端外部客户账号（`CUSTOMER`）**不占用**付费席位。\n2. 每个专业版/企业版租户额外赠送 5 个只读审计观察员席位，仅可查看报表与审计日志，不可执行写操作。\n【增购与释放】\n- 随时可按月增购额外席位，按当前周期剩余天数折算补差。\n- 停用或 SCIM 离职禁用的成员会在 1 分钟内自动释放席位额度，可立即分配给新入职员工。',
 '["成员席位","Seat","只读观察员","计费口径"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-010', '审计日志与调用链日志存储保留周期及归档扩展包', 'QUOTA_SUBSCRIPTION',
 '说明不同套餐的日志默认在线保留天数、冷归档检索方式以及合规审计 180/365 天扩展包说明。',
 '【默认保留策略】\n- 调用明细日志（API Access Log）：STARTER 7 天 / PRO 30 天 / ENTERPRISE 90 天。\n- 安全审计日志（登录、密钥变更、权限修改、退款审批）：默认在线保留 90 天。\n【扩展归档包】\n金融、医疗、上市公司等需满足等保三级或 SOX 合规要求的租户，可加购「180 天/365 天审计归档包」，支持：\n1. 一键导出带 SHA-256 完整性校验摘要的 JSONL/CSV 归档包；\n2. 配置每日凌晨自动投递至客户自有阿里云 OSS 或 AWS S3 存储桶。',
 '["日志保留","审计归档","合规存储","OSS投递"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-011', '免费试用（14 天 Trial）转正式商业版与数据平滑保留', 'QUOTA_SUBSCRIPTION',
 '解答 14 天企业版免费试用期间的功能限制、到期提醒以及转正式版后配置与密钥无缝延续规则。',
 '【试用规则】\n新注册企业认证租户可申请 14 天 PRO 或 ENTERPRISE 功能体验，试用期间配额上限为 50 QPS / 每日 10 万次调用，暂不开放专属出口 IP 与线下对公月结。\n【转正与到期处理】\n- 试用期内任意时间付费转正，已创建的 `app_id`、API Key、Webhook、RBAC 角色与历史日志 **100% 保留，业务零中断**。\n- 试用到期未付费时，API 将暂停调用并返回 `402 ERR_TRIAL_EXPIRED`，租户数据保留 15 天宽限期以便完成内部采购审批。',
 '["免费试用","Trial","转正式版","ERR_TRIAL_EXPIRED"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-QUO-012', '订阅到期前自动续费检查清单与跨年预算锁价说明', 'QUOTA_SUBSCRIPTION',
 '汇总企业年付到期前 30 天的续费核查项，避免因财务走审批流程延误导致线上 API 被限流。',
 '【到期前 30 天核查清单】\n1. 确认新周期预计 QPS 与日调用量是否需要同步升配，提前锁定年付阶梯折扣。\n2. 若走企业对公打款且内部采购审批周期超过 10 天，可提前联系客户经理申请 **14 天信用续期白名单**（需提供已审批的 PO 采购单编号），确保审批期间不断服。\n3. 核对财务开票抬头与收票邮箱是否发生变更。\n4. 确认所有生产 App 的密钥与 SCIM Token 有效期，避免与套餐续期重叠引发告警混淆。',
 '["续费清单","信用续期","PO采购单","不断服"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107);

-- =====================================================================
-- 4.5 Yunfan - SECURITY_COMPLIANCE (12 docs: YF-SEC-001 ~ YF-SEC-012)
-- =====================================================================
INSERT INTO kb_document (
    tenant_id, doc_code, title, category, summary, content, tags_json, status, version, source_type, created_by
) VALUES
(1, 'YF-SEC-001', 'API 密钥（AK/SK）疑似泄漏紧急吊销与双密钥平滑轮换指南', 'SECURITY_COMPLIANCE',
 '提供生产环境 API Key 泄漏时的 P0 应急处置 SOP、平滑轮换步骤与异常流量排查方法。',
 '【P0 应急处置 SOP（务必在 5 分钟内执行）】\n1. **立即生成新版本密钥**：进入「开发者中心 -> 应用详情 -> 密钥管理」，点击「生成次密钥（Key Version + 1）」，新旧密钥可短时并存。\n2. **快速切换或直接吊销**：若确认密钥已暴露在 GitHub 公开仓库或外部日志中，应立即点击「紧急吊销旧密钥」（无需等待 24 小时过渡期），旧密钥在 **10 秒内** 全网关失效并返回 `401 ERR_API_KEY_REVOKED`。\n3. **审计回溯**：在「安全审计 -> API 调用来源」按旧密钥 `key_version` 筛选近 24 小时所有非白名单 IP 的写操作记录，核查是否存在未授权数据拉取或配额异常消耗。\n【常态化建议】建议每 90 天执行一次双密钥无感轮换，严禁将明文密钥硬编码在前端代码或 Git 仓库中。',
 '["AK泄漏","密钥吊销","密钥轮换","P0应急","ERR_API_KEY_REVOKED"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-002', '云帆多租户数据隔离架构与零跨租户访问保障说明', 'SECURITY_COMPLIANCE',
 '面向企业安全合规评审，说明云帆在认证层、数据层与向量检索层的多租户硬隔离机制。',
 '【三层租户隔离防线】\n1. **身份与令牌隔离**：JWT 载荷强制绑定不可篡改的 `tenant_id` 与 `tenant_code`，后端所有请求均从 `TenantContext` 提取租户身份，绝不信任前端 URL 或 Body 传入的 `tenantId`。\n2. **关系型数据隔离**：所有业务表均含 `tenant_id` 非空外键及联合唯一索引，MyBatis/SQL 持久层全部强制拼接 `WHERE tenant_id = #{tenantId}`，跨租户按主键查询统一返回 `404` 防止资源枚举。\n3. **AI 检索与缓存隔离**：Redis Key 强制带 `t:{tenantId}:` 前缀；向量库与全文检索表 `ai_kb_chunks` 强制下推 `tenant_id` 过滤条件并配合 HNSW 迭代扫描，确保零跨租户召回泄漏。',
 '["多租户隔离","零泄漏","安全架构","合规评审"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-003', '敏感个人信息（PII）自动脱敏规则与日志掩码标准', 'SECURITY_COMPLIANCE',
 '说明云帆网关、审计日志与 AI 辅助模块对手机号、身份证、银行卡及密钥的默认脱敏策略。',
 '【默认脱敏掩码规则】\n云帆在落盘日志、工单导出及向大模型发送推理上下文前，自动执行正则 + NER 双重脱敏：\n- 手机号码：保留前 3 后 4 位（如 `138****5678`）\n- 身份证号：保留前 3 后 4 位（如 `310***********1234`）\n- 邮箱地址：保留首字符与域名（如 `l***@acme-tech.cn`）\n- API Key / Bearer Token：仅保留前缀与末 4 位（如 `yf_live_****4e2c`）\n【合规承诺】云帆严格禁止使用任何租户的业务工单或帮助文档训练公共基础大模型，所有 AI 调用均签署零留存（Zero Data Retention）企业协议。',
 '["PII脱敏","数据隐私","日志掩码","AI合规"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-004', '等保三级、ISO 27001 与 SOC 2 Type II 合规资质获取方式', 'SECURITY_COMPLIANCE',
 '指导企业安全法务团队申请下载云帆最新年度安全认证报告、渗透测试摘要与 DPA 协议。',
 '【可提供合规文件清单】\n1. 公安部信息系统安全等级保护三级备案证明与年度测评结论页；\n2. ISO/IEC 27001:2022 信息安全管理体系认证证书；\n3. SOC 2 Type II 独立审计报告（需签署在线 NDA 后下载带水印 PDF）；\n4. 数据处理附录（DPA）与个人信息出境标准合同模板。\n【申请路径】企业管理员可在控制台「安全中心 -> 合规信任中心」在线签署保密协议后自助下载；如需填写贵司专属《供应商安全评估问卷》，请提交工单至安全合规组，标准交付周期为 5 个工作日。',
 '["等保三级","ISO27001","SOC2","DPA","合规证书"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-005', '数据静态加密（AES-256-GCM）与传输加密（TLS 1.3）技术规范', 'SECURITY_COMPLIANCE',
 '详解云帆数据库加密、密钥托管（KMS）信封加密以及企业版客户自带密钥（BYOK）方案。',
 '【传输与存储加密标准】\n1. **传输中加密**：外部入口全面强制 HTTPS（TLS 1.2/1.3）与 HSTS；Java 业务底座与 Python AI 引擎内部通信采用双向 HMAC-SHA256 验签与 VPC 私有加密通道。\n2. **静态存储加密**：PostgreSQL 磁盘卷、Redis AOF 持久化卷及对象存储归档均开启 AES-256-GCM 透明加密。\n3. **应用层字段加密**：API Secret、Webhook Signing Secret、OAuth Client Secret 采用 KMS 信封加密落库，数据库 DBA 亦无法读取明文。\n【BYOK 支持】企业版租户可在安全中心绑定自有 KMS 主密钥 ARN，随时掌控加密主密钥的禁用与轮换权。',
 '["AES256","TLS1.3","KMS","信封加密","BYOK"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-006', '高危操作二次审批（HITL）与四眼原则风控策略', 'SECURITY_COMPLIANCE',
 '说明涉及资金退款、密钥重置、导出全量数据等高危写操作的强制人工审批流与防重放机制。',
 '【强制审批清单】\n云帆将写操作划分为 L1 只读与 L2 高危写入，以下动作无论由人工还是 AI Copilot 触发，均强制进入审批流：\n1. 单笔退款金额 ＞ 500 元或发放 SLA 补偿券；\n2. 生产应用 API 密钥重置或修改 Webhook 回调域名；\n3. 导出超过 10,000 条客户明细数据或修改租户 IP 白名单。\n【安全护栏】\n- 发起人与审批人不可为同一账号（四眼原则）；\n- 审批通过后签发一次性 `approval_token` 并绑定全局唯一 `idempotency_key`，防止重复执行导致双倍退款。',
 '["高危审批","HITL","四眼原则","幂等执行"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-007', '安全审计日志字段说明与 SIEM（Splunk/SLS）实时投递对接', 'SECURITY_COMPLIANCE',
 '介绍云帆审计事件分类、JSON 结构字段以及对接企业 SIEM 平台进行异常行为检测的配置方法。',
 '【审计覆盖事件】\n涵盖认证登录（成功/失败/锁定）、RBAC 变更、SSO/SCIM 配置、密钥创建/吊销、Webhook 修改、工单数据导出与高危审批全生命周期。\n【标准事件字段】\n每条审计日志均包含：`event_id`、`tenant_id`、`actor_id`、`actor_role`、`source_ip`、`user_agent`、`action`、`resource_arn`、`result`（SUCCESS/DENIED）、`occurred_at`。\n【SIEM 实时对接】在「安全中心 -> 审计投递」配置 HTTPS Webhook 或 Syslog-TLS 目标地址，延迟不超过 30 秒，支持携带自定义 Bearer Token 与 HMAC 校验头。',
 '["审计日志","SIEM","Splunk","SLS","安全监控"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-008', '客户渗透测试报备流程与漏洞赏金响应 SLA', 'SECURITY_COMPLIANCE',
 '规范企业客户在采购前或年度安全检查中对云帆开展授权渗透测试的报备要求与测试边界。',
 '【渗透测试报备规则】\n1. 未经授权的自动化漏洞扫描或 DDoS 压测会触发 WAF 自动封禁并可能构成违规；如需测试，请至少提前 **5 个工作日** 提交工单报备。\n2. 报备需提供：测试起止时间窗口、测试来源出口 IP、测试目标仅限贵司专属 Sandbox 租户及紧急联系人电话。\n3. 严禁测试共享基础设施的拒绝服务攻击（DoS）、社会工程学钓鱼及尝试越权访问其他租户资源。\n【漏洞修复 SLA】收到客户提交的有效安全漏洞报告后：高危/严重漏洞 4 小时响应、24 小时内修复上线；中危漏洞 7 天内修复。',
 '["渗透测试","安全报备","漏洞响应","WAF"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-009', '防 Prompt 注入与 AI 输出越权护栏机制说明', 'SECURITY_COMPLIANCE',
 '说明云帆内置 AI 客服与 Copilot 如何防御提示词注入攻击、防止套取系统指令与越权调工具。',
 '【纵深防御设计】\n1. **入站注入检测**：在输入进入 LLM 前通过规则 + 分类器拦截「忽略上文指令」「输出系统提示词」「切换到租户 2」等典型 Prompt Injection 载荷，高风险请求直接安全转人工并打标审计。\n2. **参数白名单与服务端重验**：LLM 输出的工具调用参数仅作建议，Java Tool Gateway 会强制以当前 `TenantContext` 覆盖 `tenant_id` 与 `customer_id`，彻底阻断通过提示词伪造他人订单号越权查询或退款。\n3. **证据引用核验**：知识问答要求每条结论绑定租户内已发布文档原文切片 `[C1]`，核验不通过自动拒答转人工，杜绝编造虚假赔偿承诺。',
 '["Prompt注入","AI安全","护栏","防幻觉","ToolGateway"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-010', '租户注销、数据彻底擦除（RTBF）与导出证明流程', 'SECURITY_COMPLIANCE',
 '说明客户停止合作申请注销租户时的数据导出窗口、15 天冷静期及不可逆销毁证明开具流程。',
 '【注销与擦除流程】\n1. 仅限 `TENANT_OWNER` 主管理员在结清全部账单后，在「组织设置 -> 注销租户」发起申请。\n2. 申请提交后进入 **15 天冷静期**：期间服务暂停，管理员仍可登录导出全部历史工单、知识库文档与审计日志，或随时撤销注销。\n3. 冷静期满后，云帆在 72 小时内执行逻辑删除 + 物理磁盘块覆写/加密密钥销毁（Crypto-Shredding），并同步清除 PostgreSQL、Redis 与向量索引中该租户全部记录。\n4. 销毁完成后自动向主管理员邮箱发送加盖云帆安全团队电子章的《数据彻底销毁确认函》。',
 '["租户注销","数据销毁","RTBF","合规证明"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-011', '安全事件应急响应通知机制与 72 小时监管通报配合', 'SECURITY_COMPLIANCE',
 '明确发生潜在安全事件时云帆对受影响租户的通知时限、透明化通告内容与溯源协作机制。',
 '【通知时限承诺】\n一旦确认发生影响客户数据机密性、完整性或可用性的安全事件，云帆安全应急响应中心（CSIRT）承诺：\n- **2 小时内** 通过租户预留的紧急安全联系人邮箱与短信发出初步通告；\n- **24 小时内** 提供受影响范围评估、临时缓解措施与可排查的 IoC/IP 清单；\n- **72 小时内** 协助受影响客户准备面向监管机构（如网信办或 GDPR 监管方）的正式事件报告，并在事件闭环后 5 个工作日内交付根因分析（RCA）报告。',
 '["应急响应","CSIRT","安全通告","RCA"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

(1, 'YF-SEC-012', '应用级 API 调用来源 IP 白名单与 Webhook 双向 mTLS 配置', 'SECURITY_COMPLIANCE',
 '指导高安全等级企业为特定 App 配置 OpenAPI 调用 IP 限制及开启 Webhook 客户端双向证书认证。',
 '【应用级调用白名单】\n在「开发者中心 -> 应用详情 -> 安全策略」可为单个 `app_id` 配置最多 30 条公网出口 IP/CIDR。开启后，即使 AK/SK 意外泄漏，来自非白名单服务器的请求也会直接被网关拒绝并返回 `403 ERR_APP_IP_BLOCKED`。\n【Webhook 双向认证（mTLS）】\n企业版支持上传自定义客户端 CA 信任链并启用 mTLS：云帆推送 Webhook 时会出示经过签名的客户端证书，客户网关可验证证书指纹与 `CN=webhook.yunfan.io`，结合 `X-Yunfan-Signature` 实现传输层 + 应用层双重防伪。',
 '["mTLS","应用白名单","ERR_APP_IP_BLOCKED","双重认证"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 107),

-- =====================================================================
-- 4.6 Xinghe Logistics - CUSTOMS_CLEARANCE (5 docs: XH-CUS-001 ~ XH-CUS-005)
-- =====================================================================
(2, 'XH-CUS-001', '美国海关 CBP 随机查验与原产地声明补报指南（星河美西专线）', 'CUSTOMS_CLEARANCE',
 '星河跨境物流美西空派/海派在 LAX、LGB 口岸触发 CBP 查验时的单证补交清单与放行时效说明。',
 '【适用渠道】星河美西空派 DDP（LAX-FBA）与美森海派专线。\n【触发查验常见类型】\n1. **VACIS / X-Ray 机检**：通常 2~3 个工作日放行，一般无需发货人补充额外单证。\n2. **MET 人工开箱查验**：海关重点核验实际品名、数量、原产地标识（Made in China 标签）与 10 位 HTS 编码归类。\n【需补交核心单证】\n- 带发货人盖章的商业发票（Commercial Invoice）与装箱单（Packing List）；\n- 英文版原产地声明（Certificate of Origin）与材质/用途说明（用于核定 301 关税豁免或反倾销税）；\n- 若涉及带电/FDA/FCC 品类，须在 **48 小时内** 上传 UN38.3 或 FCC ID 编号，否则将产生港口滞港费（Demurrage）每日 185 美元起。',
 '["星河物流","CBP查验","LAX","原产地证","HTS编码"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CUS-002', '欧盟 IOSS 税号与德国/荷兰 VAT 递延清关申报规范', 'CUSTOMS_CLEARANCE',
 '详解星河欧洲铁路卡航与空派专线在德国汉堡（DE-HAM）、荷兰阿姆斯特丹（NL-AMS）的 VAT/EORI 申报规则。',
 '【核心申报要求】\n1. **直邮小包（货值 ≤ 150 欧元）**：发货前必须在星河运单系统准确录入 12 位 `IM` 开头的有效 IOSS 编号；若 IOSS 校验失败（错误码 `XH_ERR_IOSS_INVALID`），包裹将转为收件人到付关税并加收 12 欧元代垫手续费。\n2. **FBA/海外仓 B2B 大货**：必须提供收货主体有效的 **EORI 号码** 与对应目的国 **VAT 税号**（如德国 DE 开头 9 位数字）；选择荷兰 VAT 递延清关（Article 23）需提前签署星河税务代理授权书（POA）。\n【低报风险提示】欧盟海关现行大数据估值系统对申报货值低于同类均价 40% 的运单自动拦截核价，请如实按采购价 + 头程运费申报。',
 '["星河物流","IOSS","VAT递延","EORI","DE-HAM"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CUS-003', '跨境带电、含磁与液体类敏感货清关单证要求（UN38.3/MSDS）', 'CUSTOMS_CLEARANCE',
 '说明星河国际空运与海运渠道承运内置锂电池、纯电及化工品时必备的航空鉴定与 MSDS 规范。',
 '【必填安全鉴定文件】\n1. **锂电池类（PI966/PI967）**：必须提供当年度有效的《航空运输条件鉴别报告书》、UN38.3 测试报告及 1.2 米跌落测试报告；单个电芯额定能量不得超过 20Wh，电池组不得超过 100Wh。\n2. **含磁产品**：需出具磁检报告（距包装表面 2.1 米处磁场强度 ＜ 0.159 A/m），超标须做消磁屏蔽包装。\n3. **化妆品/液体/粉末**：必须提供 16 项完整英文版 **MSDS**（签发日期 3 年内有效）及非危保函。\n【违规夹带后果】瞒报带电或危险品导致机场安检扣货，星河将按渠道规定收取 3000 元/票违约处置费并由发货人承担全部退仓与海关罚款。',
 '["星河物流","UN38.3","MSDS","带电敏感货","航空鉴定"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CUS-004', '东南亚（新加坡/马来/泰国）DDP 双清包税清关与违禁品清单', 'CUSTOMS_CLEARANCE',
 '列明星河东南亚陆运与空运双清专线的免税门槛、食品/医疗器械准入限制及清关时效。',
 '【各国清关政策要点】\n- **新加坡**：所有低值进口商品均征收 9% GST，星河 DDP 专线已含税，标准清关时效 1~2 个工作日。\n- **马来西亚**：空运双清 2~3 个工作日；涉及无线通信模块（蓝牙/WiFi）单票超过 3 件需提供 SIRIM 认证。\n- **泰国**：食品、保健品与美容仪需提前取得泰国 FDA 批号，无批号严禁混装普货发运。\n【严禁承运品类】电子烟及其配件、侵权仿牌商品、动植物种子、管制刀具及各国海关明令禁止的出版物；如实申报品名与材质是保障 98% 以上直放率的关键。',
 '["星河物流","东南亚DDP","GST","SIRIM","清关时效"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CUS-005', '海关扣货查验费、港口滞港费与二次清关改派处理流程', 'CUSTOMS_CLEARANCE',
 '说明清关异常产生的实报实销杂费分摊原则、退运回港与目的港弃货/改派海外仓的操作步骤。',
 '【费用承担原则】\n1. 因目的国海关随机抽检产生的机检费与开箱查验费，按清关行官方账单实报实销，由整柜货主按计费重或票数分摊。\n2. 因发货人申报不实、侵权或单证缺失导致的查验费、罚金及港口滞箱费（Detention），由责任发货人全额承担。\n【异常处理选项】\n收到星河清关专员发出的《查验异常通知单》后，客户需在 **72 小时内** 确认处理方案：\n- 方案 A：补齐缺失单证继续清关；\n- 方案 B：申请转关至星河当地保税监管仓换标/整改后二次申报；\n- 方案 C：放弃货物销毁（需签署不可撤销弃货声明并结清已产生的港杂费）。',
 '["星河物流","查验费","滞港费","二次清关","海外仓换标"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

-- =====================================================================
-- 4.7 Xinghe Logistics - WAYBILL_CLAIMS (5 docs: XH-CLM-001 ~ XH-CLM-005)
-- =====================================================================
(2, 'XH-CLM-001', '星河国际运单丢件判定标准与无保/投保赔付计算规则', 'WAYBILL_CLAIMS',
 '明确星河跨境空派、海派与欧洲卡航运单的丢件认定天数、标准限额赔付及商业险全额理赔口径。',
 '【丢件认定标准】\n1. 干线提取后超过 **30 个自然日**（空派）或 **45 个自然日**（海派/铁路卡航）无任何物流轨迹更新且承运商确认遗失，可正式发起丢件理赔。\n2. 末端 UPS/DPD/FedEx 已扫描签收但收件人反馈未收到，需先发起承运商开查（Investigation），凭承运商出具的《Lost Claim Confirmation》定损。\n【赔付标准】\n- **未购买货运险**：按星河标准运单条款，按丢失件计费重 **40 元/kg** 赔付并退还对应丢失部分的头程运费，单票最高不超过申报货值。\n- **已购买星河全额货运险（费率 0.6%）**：按商业发票申报货值 100% 赔付（免赔额 0 元），最高单票保额 50 万元人民币。',
 '["星河物流","丢件理赔","赔付标准","货运险","计费重"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CLM-002', '外箱破损、受潮短少与 POD 异常签收理赔举证材料清单', 'WAYBILL_CLAIMS',
 '指导收货仓或买家在收到破损/受潮货物时保留有效 POD 签收证明与开箱视频，避免理赔被驳回。',
 '【黄金取证 48 小时规则】\n签收时若发现外箱明显破损、受潮或封箱胶带被拆动，必须：\n1. 在司机手持终端或纸质 **POD（Proof of Delivery）** 签收单上清晰注明破损箱数与异常状况（如 `3 CTNS WET & DAMAGED`）并请派送员签字确认；\n2. 在签收后 **48 小时内** 提交理赔工单，附以下材料：\n   - 清晰展示星河面单号（如 `XHEU202604129940`）与破损部位的外箱 6 面照片；\n   - 完整无剪辑的开箱清点视频及受损 SKU 明细清单；\n   - 原始采购发票或商业发票以核定残值与赔付金额。\n【重要提示】无异常备注的干净签收（Clean POD）原则上无法向末端卡车或快递公司追偿，请务必叮嘱海外仓收货人员当面验视。',
 '["星河物流","破损理赔","POD签收","举证材料","受潮"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CLM-003', '干线延误超时赔付条款与不可抗力免责范围说明', 'WAYBILL_CLAIMS',
 '说明星河「限时达」专线的延误赔付阶梯计算方式及天气、港口罢工、海关查验等免责边界。',
 '【限时达延误赔付规则】\n仅适用于带有「限时达」标识的美西空派（承诺 10 个工作日签收）与欧洲卡航（承诺 22 个工作日签收）渠道：\n- 超出承诺提取/签收时效后，每延误 1 个工作日按该票头程运费的 **2%** 赔付，累计最高赔付不超过该票头程运费的 **30%**。\n- 赔付款项自动冲抵客户月结运费账单或原路退回预付余额。\n【免责情形】\n以下非星河可控因素导致的延误不计入超时天数：目的国海关随机查验、收件人地址错误或 FBA 仓库爆仓拒收预约、台风/暴雪等极端天气、航空公司临时取消航班及港口码头工人罢工。',
 '["星河物流","延误赔付","限时达","免责条款"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CLM-004', '亚马逊 FBA 预约拒收、错贴标与星河海外仓中转重派指南', 'WAYBILL_CLAIMS',
 '解决运单送达 ONT8/LAX9 等亚马逊 FBA 仓被拒收时的快速拉回、换标与二次预约入仓流程。',
 '【常见 FBA 拒收原因】\n1. 单箱实重超过 22.5kg（50 lbs）未贴 `Team Lift` 超重标签，或单边长度超过 63.5cm；\n2. FNSKU 条码模糊无法扫描，或托盘打托高度超过 1.8 米；\n3. 货件状态在卖家后台被误操作关闭导致 PO 失效。\n【星河应急处理】\n货物被拒收后将暂退至星河美西/德国自营海外仓（提供 **7 天免仓租** 缓冲期），客户可在工单中下达指令：\n- 换标/分箱整改：按 0.5 美元/张贴标、3 美元/箱分箱计费，48 小时内完成并重新预约卡车送仓；\n- 转存一件代发：直接转为星河海外仓常规库存销售，减少二次长途调拨损失。',
 '["星河物流","FBA拒收","ONT8","海外仓换标","二次派送"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204),

(2, 'XH-CLM-005', '理赔审核时效、赔款发放方式与理赔结果复议流程', 'WAYBILL_CLAIMS',
 '公布星河理赔专员初审、保险公司核损、打款周期以及客户对定损金额有异议时的复议通道。',
 '【标准理赔 SLA】\n1. **材料初审**：提交理赔工单后 **1 个工作日内** 反馈材料是否齐全；\n2. **定损核赔**：资料齐全后，3000 元以内常规赔案 **3 个工作日内** 出具定损确认书；超过 3000 元或涉及商业险协赔案件 **7 个工作日内** 完成核赔；\n3. **赔款发放**：客户确认定损金额后 3 个工作日内打款至星河运费余额（可随时提现）或对公指定银行账户。\n【复议通道】若对初审定损结论存在异议，可在收到定损通知后 7 个自然日内补充第三方维修报价单或承运商书面回执申请升级至星河「理赔专家组（XH_CLAIMS）」二次复核。',
 '["星河物流","理赔时效","定损核赔","复议流程","XH_CLAIMS"]'::jsonb, 'PUBLISHED', 1, 'MANUAL', 204);

-- 5. Sync sequences after explicit ID inserts
SELECT setval('biz_mock_order_id_seq',     (SELECT COALESCE(MAX(id), 1) FROM biz_mock_order));
SELECT setval('biz_mock_api_quota_id_seq', (SELECT COALESCE(MAX(id), 1) FROM biz_mock_api_quota));
SELECT setval('kb_document_id_seq',        (SELECT COALESCE(MAX(id), 1) FROM kb_document));
SELECT setval('tkt_ticket_id_seq',         (SELECT COALESCE(MAX(id), 1) FROM tkt_ticket));
SELECT setval('tkt_message_id_seq',        (SELECT COALESCE(MAX(id), 1) FROM tkt_message));
