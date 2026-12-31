# DeskPilot 正式试运行与运维手册（Pilot Runbook）

本手册面向将 DeskPilot 部署到单团队/小规模正式环境的工程师与管理员，覆盖**空库首次安装**、**历史库升级**、**首位管理员初始化**、**部署模式配置**、**备份与恢复演练**以及**常见故障处理**。

---

## 1. 部署模式与能力矩阵

通过环境变量 `DESKPILOT_DEPLOYMENT_MODE` 控制当前环境开放的能力，避免未配置外部模型或业务工具时向客户展示假能力：

| 模式 (`DESKPILOT_DEPLOYMENT_MODE`) | 适用阶段 | AI 自动接待 | 模拟业务工具 (`DESKPILOT_ALLOW_MOCK_TOOLS`) | 说明 |
|---|---|---|---|---|
| `HUMAN_ONLY`（生产默认） | 纯人工客服上线 | 关闭（工单直入人工队列） | `false`（禁止） | 最稳妥的首阶段试运行模式，无需配置外部 LLM API Key |
| `AI_ASSIST` | AI 辅助起草 + 人工审核 | 仅坐席 Copilot / 质检 | `false`（仅允许已接入的真实适配器） | 需配置真实 LLM Key，人工把关所有对外回复 |
| `FULL_AI` | 完整 AI 一线接待 + HITL 审批 | 开启（按路由规则） | `false`（生产严禁开启模拟工具） | 需同时配置真实 LLM Key 与真实外部业务工具接口 |

可通过 `GET /api/v1/admin/capabilities` 查看当前生效的部署模式与能力开关。

---

## 2. 必需环境变量与正式构建

### 2.1 后端（`server/`）关键环境变量

- `SPRING_PROFILES_ACTIVE=prod`（启用 `application-prod.yml`：默认 `FLYWAY_LOCATIONS=classpath:db/prod,classpath:db/common`、`DESKPILOT_DEPLOYMENT_MODE=HUMAN_ONLY`、`DESKPILOT_ALLOW_MOCK_TOOLS=false`）
- `POSTGRES_HOST` / `POSTGRES_PORT` / `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD`
- `REDIS_HOST` / `REDIS_PORT`
- `JWT_SECRET`（长度 ≥ 32 字节的高熵随机密钥，生产严禁使用默认值）
- `INTERNAL_HMAC_SECRET`（Java 与 Python 内部接口通信签名密钥，两端保持一致）
- `DESKPILOT_DEPLOYMENT_MODE=HUMAN_ONLY`（或按需升级为 `AI_ASSIST` / `FULL_AI`）

### 2.2 前端（`web/`）正式构建

默认生产构建**不包含**任何演示快捷登录按钮与默认密码：

```bash
cd web
npm ci
npm run build
```

仅在演示环境显式传入 `VITE_DEMO_MODE=true` 才会懒加载演示登录面板。

---

## 3. 空库首次安装与历史库升级

### 3.1 正式空库安装（Docker Compose 正式覆盖入口）

请使用独立 Docker 环境。基础文件固定了容器、网络和卷名，单改项目名仍可能复用开发卷。先核对目标卷为空，避免读取开发用 `.env`。下例使用 Bash 和支持 BuildKit 的 Compose v2，预先从部署密钥管理系统注入以下变量，密码和密钥不要写入仓库。

```bash
set -eu
: "${POSTGRES_PASSWORD:?}" "${JWT_SECRET:?}" "${INTERNAL_HMAC_SECRET:?}" "${DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD:?}"
export POSTGRES_PASSWORD JWT_SECRET INTERNAL_HMAC_SECRET DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD
export DESKPILOT_DEPLOYMENT_MODE=HUMAN_ONLY ENABLE_STREAM_WORKER=false
export DESKPILOT_BOOTSTRAP_ENABLED=true DESKPILOT_BOOTSTRAP_TENANT_CODE=acme
export DESKPILOT_BOOTSTRAP_TENANT_NAME="Acme 企业支持"
export DESKPILOT_BOOTSTRAP_ADMIN_USERNAME=admin DESKPILOT_BOOTSTRAP_ADMIN_EMAIL=admin@example.org
pilot() { docker compose --env-file .env.example -f docker-compose.yml -f docker-compose.prod.yml "$@"; }
pilot config --quiet
pilot up -d --build --wait
```

用企业实际信息替换示例。首次登录成功后关闭初始化，卸载初始密码，再执行部署。重建 Java 后同步重建 Nginx 以刷新上游地址。

```bash
export DESKPILOT_BOOTSTRAP_ENABLED=false
unset DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD
pilot up -d --wait --force-recreate server web
```

正式覆盖文件选用 prod 迁移、禁用模拟工具、模拟模型和演示登录。默认入口仅监听本机，外部开放前配置企业域名与 TLS。开通 AI 时另行注入模型和向量服务配置并验证可用性。自动消费还需显式启用 `ENABLE_STREAM_WORKER=true`，手工质检补跑可独立调用。

启动后核对：
1. `/api/v1/health` 返回 200；
2. 登录管理员访问 `GET /api/v1/admin/capabilities`，确认 `deploymentMode=HUMAN_ONLY`、`autoAiAllowed=false`、`copilotDraftAllowed=false`、`allowMockTools=false`；
3. 在 `/admin` →「团队与目录配置」中创建客户/坐席/主管、配置技能组与至少一个启用的服务分类并执行路由试算，无需手写 HTTP 请求。

### 3.2 历史库升级

先按第 5 节备份，在副本查 `flyway_schema_history` 和原部署配置。正式库沿用 `db/prod`，演示库沿用 `db/migration`，两者均追加 `db/common`，当前版本 V18。正式覆盖文件固定了正式路径，勿直接套在演示库上。先在副本启动新 Java，确认迁移成功、V1 为 SQL、原账号与工单可查，再按同样顺序升级正式库、AI 和 Web。失败时停写并按 5.5 回退，保留原库和日志。

---

## 4. 初始化首个企业与管理员（可重复执行）

首次上线时，通过环境变量触发一次性安全初始化（或由管理员 API 后续维护）：

```bash
DESKPILOT_BOOTSTRAP_ENABLED=true \
DESKPILOT_BOOTSTRAP_TENANT_CODE=acme \
DESKPILOT_BOOTSTRAP_TENANT_NAME="Acme Support" \
DESKPILOT_BOOTSTRAP_INDUSTRY="SaaS" \
DESKPILOT_BOOTSTRAP_ADMIN_USERNAME=admin_acme \
DESKPILOT_BOOTSTRAP_ADMIN_EMAIL=admin@acme.com \
DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD='<强密码至少8位>'
```

单事务内自动创建：企业租户、默认人工接待技能组、首位 `ADMIN` 账号、P0–P3 基础 SLA 策略与人工兜底路由规则。重复运行同一 `tenantCode` 时不会覆盖已有数据，并明确输出差异。

初始化完成后，使用管理员登录 `/admin` 按以下顺序完成开服配置：
1. **组织与账号**（`/api/v1/admin/users`）：创建客户、坐席、主管账号并设置并发上限。
2. **技能组与成员**（`/api/v1/admin/skill-groups`）：建立技能组、分配成员与权重。
3. **服务目录与路由**（`/api/v1/admin/service-categories`、`/api/v1/admin/routing-rules`）：配置客户提单分类与路由规则，使用 `/api/v1/admin/routing-rules/dry-run` 试算验证。

### 4.1 邀请新员工

1. 管理员通过员工能访问的正式站点进入「团队与目录配置」，勾选「邀请员工自行设置密码」。填写用户名、邮箱、姓名、角色和容量后生成邀请。客户账号仍使用原有直接创建流程。
2. 通过可信渠道私下交付完整链接，包括井号后的内容。链接按当前站点地址生成，24 小时内仅能使用一次。关闭面板后无法再次查看原链接，重新生成会让旧链接失效。不会自动发送邮件。
3. 员工打开链接，自行设置并确认密码。激活后坐席进入坐席工作台，主管和管理员进入管理页面。管理员可在列表按用户名查找账号。待激活、过期或撤销的账号保持未启用，需要重新生成邀请才能激活。激活后再按岗位加入技能组。
4. 管理端通过 `POST /api/v1/admin/invitations` 创建，`POST /api/v1/admin/invitations/{id}` 重新生成，`DELETE /api/v1/admin/invitations/{id}` 撤销。id 为员工账号 ID。激活页通过 `POST /api/v1/auth/activate` 提交邀请和新密码，成功后返回与正常登录相同的响应。

先部署含 V14 的 Java 服务，再更新前端。V14 为 sys_user 增加两个可空字段、状态约束和摘要唯一索引。历史账号不需要回填。回退时先停止生成并撤销未交付邀请，保留 V14 结构，旧版页面无法处理待激活账号。重新部署后再生成链接。

#### 改角色与停用已登录账号

先部署含 V15 的 Java 服务，再更新 Web。V15 给 sys_user 增加 session_version，已有账号默认值为 0。服务端从下一次请求起按当前角色和启用状态处理。前台每 5 秒检查一次，切回页面时也会检查。改角色后页面切换到对应工作台并清空本地草稿，操作前请提醒员工先保存工作。

停用后员工下线，原会话失效。重新启用后需要重新登录。停用不会自动转走在办单，请按下方流程交接。当前实时连接断开通知仅在处理变更的 Java 实例内生效。回退后端会失去会话版本校验，保留 V15 字段，回退时更换 JWT 签名密钥并安排全员重新登录。

#### 停用员工后的工单交接

1. 在「团队与目录配置」停用员工，点击提示里的「立即交接」。稍后处理时，筛选停用账号，点击该行的「交接 N 单」。
2. 队列只列出该员工处理中、等待客户和等待审批的工单。勾选后点击「批量交接」，核对技能组、接收人和可用容量。指定坐席后工单转为处理中，留空则退回组内排队。按逐单结果核对失败项，再通过「返回账号管理」检查剩余数量。
3. 先部署 Java，再更新 Web。主管或管理员可通过 GET /api/v1/agent/tickets?tab=HANDOVER&handoverFrom=员工ID 查询。单笔转派和批量交接新增可选字段 expectedAssigneeId，交接页面传原处理人 ID。处理人已变化或工单已不在办时，刷新后再核对。转派事件新增 previousAssigneeId。无数据库迁移，回退时先回退 Web，旧后端不支持该队列筛选。

#### 停用技能组并选择替代组

1. 在「团队与目录配置」中确认替代组的成员和容量。建组时可选择升级目标。组员不会随停用自动移入替代组，空组可能导致新工单持续排队。
2. 管理员点击「停用组」，核对路由、未完结工单、默认组标记、SLA 策略和其他组的升级目标。至少保留一个启用组，替代组的升级路径不能指回原组。确认后原组退出可选列表，原组编码保留。
3. 点击「确认停用并迁移」。影响范围有变化时刷新预览并重新核对。迁移保留工单状态、处理人和原有接待负载。已解决、已关闭工单保留原组，重开后进入当前替代组。可查 SKILL_GROUP_REPLACED 事件核对迁移前后的组 ID。已打开的其他工作台请刷新。
4. GET /api/v1/admin/skill-groups/{groupId}/retirement 返回预览，向同一路径 POST 提交 replacementGroupId 与预览中的 revision。先备份数据库并部署含 V16 的 Java 服务，再更新 Python 和 Web，全部实例更新后再停用。V16 新增可空 replacement_group_id 和工单重开时的重定向触发器。停用实际修改业务引用，没有一键撤销。旧服务不识别停用标记，已执行迁移后不能只回退应用，须先核对并恢复相关业务数据，避免覆盖停用后新增的工单。

#### 坐席在线与断线恢复（D04）

1. 先备份数据库，部署 Java 服务并确认 Flyway V17 成功，再更新 Web，让坐席刷新工作台。V17 新增可空的 sys_user.agent_seen_at 和 effective_agent_status 函数。存量用户首次心跳前暂停自动接单，避免混跑仍只看手动状态的旧实例。回滚应用可保留新增字段和函数，旧版会恢复按手动状态派单。
2. 工作台打开时、浏览器恢复联网和标签页可见性变化时发送 POST /api/v1/agent/heartbeat，并每 20 秒续期。接口返回 agentStatus 与本次补派数 dispatched。PATCH /api/v1/agent/status 同时更新手动状态与活跃时间。多个标签页共用最近一次成功心跳，关闭页面不主动修改状态。
3. 最后一次成功续期满 90 秒后暂停自动派单，原有在办单保留。浏览器休眠或后台冻结也可能触发超时。手动在线的坐席恢复连接后按优先级、等待时间和剩余容量补派，忙碌、离开或手动离线不会自动改为在线。主管指定交接沿用原容量校验。
4. 排查时同时核对手动状态和有效状态。管理页面刷新后可查看最新结果。

```sql
SELECT id, agent_status, agent_seen_at,
       effective_agent_status(agent_status, agent_seen_at) AS effective_status
FROM sys_user WHERE tenant_id = :tenant_id AND id = :agent_id;
```

#### 未读与队列同步（D05）

- 无新增数据库迁移。先部署 Java 服务，再部署 Web。新版门户订阅 `/topic/tenant/{tenantId}/customer/{userId}/queue`，仅当前客户可订阅自己的通知。公开消息触发 UNREAD_CHANGED，通知只含事件类型和工单编号，详情从工单频道或接口获取。旧服务不支持此频道，回滚时先回退 Web。
- 双端 POST `/api/v1/{agent|portal}/tickets/{id}/read` 提交 lastReadMessageSeq，返回工单 ID 与实际保存的序号。省略请求体沿用标记全部可见消息已读的行为。已读位置只前进，客户只计公开消息，自己发送的消息不计未读。
- 坐席列表的 PENDING_REPLY 只看本人在办单最后一条客户、坐席或 AI 的公开发言。GROUP_UNASSIGNED 只取组内未分配的排队单。DUE_SOON 取首响或解决时限中已预警、仍待处理且未到期的项目。SLA_RISK 保留已超时工单。

#### 主管待办与质检恢复（D06）

- 升级前备份数据库，暂停审批执行与结单消费。先让 Flyway 执行 V18，再协调更新 Java、AI 引擎和 Web，确认三端版本一致后恢复流量。V18 只新增 ai_qa_run 和索引，回滚时可保留表，应用一起回退。旧 AI 引擎不识别 Java 已写入通知的标记，混用可能重复发消息。
- 运营首页点“待审批工具”进入最久待批项。审批分页接口的 status 支持 PENDING、APPROVED（等待执行）、NOTIFY_PENDING、COMPLETED，保留 REJECTED 和 EXECUTED 原始筛选。HTTP 409 表示已有决定时刷新队列。等待执行可重试，结果待通知请先核对公开消息。历史 AI 回复可能没有审批编号，不要据此重复执行。已完成只确认消息写入，不代表客户已读。
- 未质检列表按 CLOSED 工单与评分表的差集计算。qaStatus 为 NOT_RUN、RUNNING 或 FAILED，attemptCount 为尝试次数。早于 V18 的失败没有历史记录。运行中每 3 秒刷新，超过 10 分钟无结果可重新领取，旧任务不能覆盖新评分。按 tenant_id、ticket_id 查询 ai_qa_run，按 id 排序可核对自动或人工来源、状态、起止时间和历次成功分数。重跑复用已有 FAQ，避免覆盖人工审核结果。
- 若触发请求超时，先刷新待办与质检记录。若引擎已接单，后台可能仍在执行。未质检数量减少后，去质检页核对工单编号及评分。

#### 运营报表核对（D07）

- 管理端「运营总览与报表」按浏览器本地时区选择起止日，包含结束日。接口 `GET /api/v1/admin/analytics/report` 接收带偏移的 `from` 和 `to`，包括起点、排除终点。技能组、处理人按当前归属。每次请求使用同一个数据库快照，返回查询时刻 `asOf`。翻页会重新查询，遇到新消息或状态变化请按最新返回的总数核对。
- 除重开外，筛选的是期内建单，展示查询时的现状。例如 2 月建单、3 月办结，查询 2 月建单仍能看到最终解决耗时。重开率按期内有解决事件的工单去重，含此前建单，要求重开发生在期内首次解决之后且早于结束边界和查询时刻。缺少解决事件时仅重开口径和最终解决时间可使用 `resolved_at` 兜底。
- 选择 `detail=pending` 查看待回复，最久等待排第一。统计仍在途、最后一条有效公开发言为客户的工单，包括未分配单。客户连续追问按首条尚未答复的时间计算，公开系统提示和内部备注不改变起点。
- `detail=firstResponse|firstResolution|finalResolution` 分别对应首次公开答复、首次解决事件、当前完成单的最后一次解决。均从建单算自然耗时，最终解决包含重开期间。缺失时间不计入平均，缺少公开消息时可沿用已记录的首响时间，答复方记未知。各自返回 `sampleCount` 和 `averageSeconds`，单行秒数相加除以对应样本数可复核，页面取整秒。
- `frt` 和 `ttr` 分别统计有期限且目标完成、已到期或已有违约记录的工单。按对应期限和违约标志核对达成，尚未到期的在途目标见 `frtPending` 和 `ttrPending`。本租户概览不受上方筛选影响，SLA 目标达成率按两项达成数之和除以两项考核数之和。空分母返回 null。满意度只计实际评价。
- `completed` 的归类依据公开答复和处理事件。AI 公开答复且有 AI 解决事件、无人工处理证据才算纯 AI。AI 答复后有人工回复、接管、抢单、转派、审批或人工解决等证据归辅助。只有人工答复归人工，证据不足记未知。其余明细可选 `created|backlog|resolved|reopened|csat`，页码从 1 开始，每页 20 条。
- 技术评测单独查看最近 50 条记录，配对要求批次、题集内容哈希、样本数、全局或具体租户范围均一致。缺少配对字段的旧记录保留，不纳入比较。新版评测器在已有 metrics_json 中保存 batch_id、dataset_version，不新增表。对比评测仅在隔离样例库运行，避免向业务库同步样例索引。
- 无新增数据库迁移。Java 和 Web 应配套更新，升级或回退时注意空分母会影响旧页面的数值格式化。先部署能处理空值的 Web，再升级 Java，旧服务阶段页面会提示报表版本较旧。回退先恢复 Java 再回退 Web。

### 4.2 隔离环境验证空库首问

在仓库根目录运行以下命令。需要 Docker、Compose、JDK 17、Maven、uv、Node.js 和 npm，Web 依赖通过 `npm ci` 安装。脚本使用独立的 PostgreSQL 和 Redis 容器，默认只绑定本机 25432 和 26379。端口冲突可用 `-PgPort`、`-RedisPort` 指定空闲端口。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
```

第 2 步在专用的 `deskpilot_first_question` 库用正式迁移和初始化器开设新企业。仅测试进程启用 FULL_AI、离线模拟模型与向量生成。脚本从管理接口配置路由和发布第一篇文章，再从客户接口提交一次工单，最多等待 35 秒，检查第一条 AI 回复的正文与文档引用。正常输出 `FIRST QUESTION PASSED`。首问之前不要执行评测或人工同步索引。

随后 `check_supervisor.py` 用独立空库验证两人同时决策、引擎离线、补跑和再次执行。手工补跑期间关闭自动消费，核对 3 次尝试、1 条评分和 1 份 FAQ。Python 测试另行覆盖自动与人工争抢同单。

后续阶段分别检查历史升级、样例测试、离线评测、Web 生产包和 Compose 配置。查看开头的 `CI artifacts` 路径下的 `evaluation.json`。任何阶段失败都应中止脚本。默认结束时清理本次容器，使用 `-KeepContainers` 时按日志中的唯一名称保留现场。此流程不验证真实模型质量或生产数据恢复。

---

### 4.3 通过 Nginx 复跑 D08

在仓库根目录执行。需要 Docker、Compose v2、BuildKit 和 uv。设置 `PILOT_CHROME` 为本机 Chrome 可执行文件路径时，额外检查真实登录页渲染。仅构建阶段使用固定的镜像项目名。验收脚本读取合并配置，去除固定资源名，仅发布随机本机 Web 端口，每轮结束销毁自己的临时项目和卷。

```bash
docker compose --env-file .env.example -p dpd08build -f docker-compose.yml -f docker-compose.prod.yml build &&
uv run --project ai-engine --frozen python scripts/check_pilot.py
```

第一轮纯人工，第二轮只在隔离环境开启 AI_ASSIST 和模拟模型，两轮均关闭自动消费。核对两组派单、停 AI 后交接、追问重开、评价、主管报表及恢复后的公开消息。第二轮另做手动质检和 FAQ 发布。队列积压恢复单独执行 5.4。

## 5. 备份、恢复与回退演练

### 5.1 先确定一致的恢复点

暂停新请求并排空进行中的写入，停止 Java 和 AI 消费者，记录时间、数据库版本、应用版本及队列位置。核对 `deskpilot:events:ticket` 消费组的 lag、pending 和死信数量。若存在已投递但未确认的事件，需单独核对认领与去重情况，本节演练只覆盖尚未投递的积压。

`outbox_event.status=PUBLISHED` 只表示写入了 Redis。保留同一停写点的业务流及消费组位置、死信流、SLA 告警和违约计划。只恢复 PostgreSQL 时不能假定这些事件会再次发布。切换前按工单和事件核对缺口，避免整批重复发送。

### 5.2 逻辑备份（PostgreSQL 自定义压缩格式）

```bash
pg_dump -h "$POSTGRES_HOST" -p "$POSTGRES_PORT" -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f "deskpilot_$(date +%Y%m%d_%H%M%S).dump"
```

### 5.3 恢复到新库并核对记录数

```bash
createdb -h "$POSTGRES_HOST" -p "$POSTGRES_PORT" -U "$POSTGRES_USER" deskpilot_restore
pg_restore --exit-on-error --single-transaction -h "$POSTGRES_HOST" -p "$POSTGRES_PORT" -U "$POSTGRES_USER" -d deskpilot_restore --no-owner --role="$POSTGRES_USER" deskpilot_YYYYMMDD_HHMMSS.dump

# 核对核心表记录数
psql -h "$POSTGRES_HOST" -p "$POSTGRES_PORT" -U "$POSTGRES_USER" -d deskpilot_restore -c \
  "SELECT 'tkt_ticket' AS tbl, COUNT(*) FROM tkt_ticket
   UNION ALL SELECT 'tkt_message', COUNT(*) FROM tkt_message
   UNION ALL SELECT 'tool_approval_request', COUNT(*) FROM tool_approval_request;"
```

### 5.4 本地隔离演练

在仓库根目录运行以下命令。脚本创建两套临时 PostgreSQL 和 Redis，使用本机随机端口，结束时关闭这四个容器。备份留在进程内存，脚本只用于小规模模拟数据。

```powershell
mvn -B -f server/pom.xml -DskipTests package
if ($LASTEXITCODE -ne 0) { throw "Java 打包失败" }
uv run --project ai-engine --frozen python scripts/check_recovery.py
```

1. 在源端发布知识并完成一次客户问答，再停止 AI 服务。验证人工接单回复，注入两条模拟审批记录，创建两张待答工单，等待数据库待投递事件全部发布。
2. 停写后备份，演练特意排除 `ai_kb_chunks` 数据。对业务流、死信流、SLA 的 warn 和 breach 有序集合使用 Redis DUMP 和 RESTORE。目标端按主键比较八张表的完整行，并比对流条目、消费进度和 SLA 计划。
3. 在恢复端启动 Java 和 AI，核对启动补建结果、审批列表、客户消息、知识引用以及消费组 lag、pending 和死信数。再次重启，确认无重复建索引或回复，验证新工单仍可正常办理。成功输出 `RECOVERY PASSED`。
4. 正式切流前还要核对实际启用的外部工具、运行中的审批流程和未确认事件。演练不恢复用户登录状态，不覆盖生产规模耗时或仅剩数据库备份的场景。

### 5.5 回退步骤

1. 停止应用写入流量（下线 `server` 与 `ai-engine` 容器）。
2. 在独立环境恢复同一停写点的 PostgreSQL 和 Redis 业务数据，核对记录、队列位置和 SLA 计划。记录恢复点后的写入并安排补录，避免旧新两端同时消费。
3. 回退镜像标签至上一稳定版本并重启，检查 `/api/v1/health` 与 `/ready`。

---

## 6. 常见故障排查

| 现象 | 检查项 | 处置建议 |
|---|---|---|
| 新装 V4 报缺少 tkt_ticket | 检查 V1 是否为 BASELINE、是否已有 checkpoint 表 | 先保留故障卷。确认是无业务数据的新装时换用全新空库，等 Java 健康后启动 AI。已有业务数据按 5.5 恢复，勿删历史表或强改版本 |
| AI 引擎 `/ready` 返回 HTTP 503 | 查看 `postgres`、`worker_enabled`、`worker`、`metrics` 与 `index_sync` | 检查 Postgres/Redis 连通性；worker 异常会在消费组重试后自动恢复或重启容器 |
| 客户提单后长时间停在 `QUEUED` | 检查对应技能组是否有 `ONLINE` 且当前负载 `< maxConcurrentTickets` 的坐席 | 坐席切为 `ONLINE` 后会自动按优先级补派组内排队工单 |
| 工单关闭后未生成 AI 质检 | 查看 `GET /api/v1/admin/qa/unaudited` | 检查 AI 引擎状态后调用 `POST /api/v1/admin/qa/tickets/{id}/trigger` 单单补跑（返回 `triggered=false` 时查看原因，运行中的工单等待刷新） |
| 停用坐席仍有历史在办单 | 查看停用接口返回的 `pendingHandoverTickets` | 主管使用 `POST /api/v1/agent/tickets/batch-transfer` 批量移交并附内部交接备注 |
