# DeskPilot 系统设计与架构说明

## 1. 设计目标与边界

DeskPilot 是一个面向 B2B 客户支持场景的多租户工单系统，设计上遵循三个约束：

1. **AI 与主链路解耦**：去掉 Python AI 服务后，系统仍具备完整的工单生命周期、多租户鉴权、技能组路由、SLA 超时升级和人工对话能力；AI 不可用或超时时自动回落到人工队列。
2. **AI 介入具体业务节点**：覆盖入站自动分流与引用核验、坐席 Copilot 流式草拟、高风险工具审批（HITL）以及关单后的异步质检与 FAQ 整理。
3. **范围边界**：聚焦 Web 端多角色工作台与标准工单流转，暂不包含邮件 IMAP 收发、呼叫中心（CTI）和三方 IM 开放平台接入。

基础配置说明：
- **存储与检索**：使用 PostgreSQL 16 + `pgvector` 统一承载业务表、租户内向量/全文索引和 LangGraph Checkpoint 状态；Redis 7 负责 Stream 异步消息、SLA 延迟集合和并发控制。
- **内置演示租户**：提供「云帆开放平台」（账号/账单/API 集成/配额/安全 5 类场景 + 60 篇文档）与「星河跨境物流」（10 篇文档），用于功能演示与多租户隔离验证。
- **模型适配**：AI 服务统一使用 OpenAI 兼容接口，可通过 `.env` 切换 DeepSeek、DashScope 或本地 Ollama；同时提供 `LLM_MOCK_MODE=true` 以便离线运行自动化测试。

---

## 2. 总体架构与服务边界

### 2.1 架构图

```mermaid
flowchart TB
    subgraph Clients["React 19 + TypeScript 前端"]
        Portal["客户门户 /portal<br/>自助知识库 · 提工单 · 实时对话 · CSAT 评价"]
        Desk["坐席工作台 /agent<br/>队列 · 公开/内部备注 · Copilot 草拟 · HITL 审批"]
        Admin["管理后台 /admin<br/>路由/SLA 配置 · 知识库与 FAQ 审核 · 质检 · 评测记录"]
    end

    Nginx["Nginx 网关 (:18088)<br/>静态资源 · /api 反代 · WS/SSE 透传"]

    subgraph JavaCore["Java 业务服务 deskpilot-server (Spring Boot 3.4, :8080)"]
        Auth["多租户 JWT + RBAC 过滤器<br/>TenantContext 绑定"]
        TicketFSM["工单状态机 + assignment_epoch 并发控制<br/>技能组最小负载路由"]
        SLA["SLA 计时引擎<br/>Redis ZSet + DB 补偿"]
        Realtime["WebSocket (STOMP) + SSE 转发"]
        ToolGW["分级工具网关 Tool Gateway<br/>HMAC 验签 · 参数白名单 · 审批校验 · 幂等键"]
        Outbox["Transactional Outbox 本地消息表<br/>定时中继至 Redis Stream"]
    end

    subgraph PythonAI["Python AI 服务 deskpilot-ai-engine (FastAPI + LangGraph, :8000)"]
        Guard["安全与核验护栏<br/>PII 脱敏 · 注入检测 · 引用与数值检查"]
        L1Graph["L1 入站分流图<br/>意图/情绪识别 · CRAG 门控 · 引用核验 · 转人工摘要"]
        CopilotGraph["坐席 Copilot 图<br/>流式回复草稿 · 摘要 · 建议标签"]
        HitlGraph["HITL 工具审批图<br/>PostgresSaver Checkpoint + interrupt() 挂起/恢复"]
        QaGraph["关单质检与 FAQ 整理图<br/>异步消费 · 脱敏 · 相似度查重"]
        EvalRunner["离线评测脚本<br/>60 题模拟回归 · 本地真模型对照"]
    end

    subgraph Infra["基础设施 (Docker Compose)"]
        PG[("PostgreSQL 16 + pgvector<br/>业务表 + ai_kb_chunks + checkpoints")]
        Redis[("Redis 7<br/>Stream · SLA ZSet · 幂等与在线状态")]
    end

    LLM["OpenAI 兼容模型<br/>DeepSeek / DashScope / Ollama"]

    Clients --> Nginx
    Nginx -->|REST / WS / SSE| JavaCore
    JavaCore --> PG
    JavaCore --> Redis
    Outbox -->|Redis Stream 异步事件| PythonAI
    JavaCore -->|HTTP/SSE + HMAC| PythonAI
    PythonAI -->|回调 API / Tool Gateway + HMAC| JavaCore
    PythonAI -->|仅读写 ai_* 表与 checkpoints| PG
    PythonAI --> LLM
```

### 2.2 Java 与 Python 职责划分

| 维度 | Java (`server/`) | Python (`ai-engine/`) |
|---|---|---|
| **数据库访问** | 读写全部业务主表（`sys_*`、`tkt_*`、`sla_*`、`kb_document`、`biz_*`、`outbox_*`） | 仅读写 `ai_*` 表（`ai_kb_chunks`、`checkpoints`、`ai_trace_spans`、`ai_eval_*`），不直接修改业务表 |
| **认证与租户隔离** | 统一外部入口，校验 JWT 与 RBAC，生成带租户标识的 HMAC 内部请求头 | 校验内部 HMAC 签名与时间窗，强制将 `tenant_id` 传入检索条件与图状态 |
| **写操作执行** | Tool Gateway 校验权限、参数白名单、审批凭证和 `idempotency_key` 后落库 | 负责工具规划与编排；遇到 L2 写操作通过 `interrupt()` 持久化挂起，等待审批回调 |
| **降级与容错** | 独立运行工单、SLA、人工对话与报表；调用 AI 超时或失败时降级至人工队列 | 编排状态落在 PostgreSQL Checkpoint，进程重启后可按 `thread_id` 恢复审批中的任务 |

---

## 3. 关键机制设计

### 3.1 工单状态机与 `assignment_epoch` 并发防冲突

- **问题**：AI 异步推理通常耗时数秒，若坐席在此期间先接管并回复客户，延迟返回的 AI 回答如果直接发出，会造成客户侧看到两条互相矛盾的回复。
- **实现**：`tkt_ticket` 维护 `owner_mode`（`AI_AUTO` / `HUMAN`）与单调递增字段 `assignment_epoch`。每次接管或转派原子递增 `assignment_epoch`。AI 回调写入回复时在事务内校验 `expectedEpoch` 与 `expectedMsgSeq`：
  ```sql
  UPDATE tkt_ticket
  SET last_message_at = NOW(), updated_at = NOW()
  WHERE id = :ticketId AND tenant_id = :tenantId
    AND owner_mode = 'AI_AUTO' AND assignment_epoch = :expectedEpoch;
  ```
  若更新行数为 `0`，回复不会对客户可见，而是落库为 `COPILOT_DRAFT` 供坐席参考，并累计指标 `deskpilot_ai_race_dropped_total`。多坐席并发抢单通过 `WHERE assignee_id IS NULL AND version = :v` 乐观锁控制，冲突返回 `409 Conflict`。

### 3.2 多租户混合检索与引用核验

1. **租户隔离检索**：`ai_kb_chunks` 建立 `pgvector` HNSW 索引与 `tsvector` GIN 索引；检索时执行 `SET LOCAL hnsw.iterative_scan = relaxed_order` 缓解租户与发布状态过滤下的 HNSW 召回衰减，向量 Top-20 与全文 Top-20 经 RRF（`k=60`）融合和词法覆盖重排后取 Top-5。
2. **门控与引用校验**：重排最高分低于阈值，或生成回答未通过 `[Ck]` 引用、带单位数值/区间、方向词、政策正反极性及显式拒答检测时，阻止自动回复并附带检索摘要转人工处理。

### 3.3 基于 `PostgresSaver` 的可恢复 HITL 审批

```mermaid
stateDiagram-v2
    [*] --> SecurityGuard: 收到入站事件 (tenant_id, epoch)
    SecurityGuard --> HandoffNode: 高情绪 / 显式转人工 / 注入拦截
    SecurityGuard --> IntentClassifier: 放行并脱敏 PII
    IntentClassifier --> HybridRAG: 知识咨询 / 排障问答
    IntentClassifier --> ToolPlanner: 需查询或修改业务状态
    HybridRAG --> CitationVerify: 混合检索 + 重排
    CitationVerify --> ReplyCustomer: 证据充分且引用校验通过
    CitationVerify --> HandoffNode: 置信度不足或校验未通过
    ToolPlanner --> ReadOnlyTool: L1 只读工具 (查订单 / 查配额)
    ReadOnlyTool --> ReplyCustomer: 汇总查询结果回复
    ToolPlanner --> InterruptWait: L2 高危写工具 (退款 / 调配额 / 重置密钥)
    state InterruptWait {
        [*] --> SaveCheckpoint: 写入 PostgreSQL Checkpoint
        SaveCheckpoint --> CreateApproval: 回调 Java 创建审批单并推送主管
        CreateApproval --> Suspended: interrupt() 挂起等待
    }
    Suspended --> ResumeToolExec: 主管批准 -> 携带 approval_token 恢复
    Suspended --> RejectedReply: 主管驳回 -> 携带理由恢复
    ResumeToolExec --> ReplyCustomer: 凭幂等键调用 Java 工具网关执行
    RejectedReply --> ReplyCustomer: 返回说明或转人工
    HandoffNode --> [*]: 写入交接摘要并路由人工队列
    ReplyCustomer --> [*]: 校验 epoch 后下发回复
```

审批挂起期间重启 Python 进程后，主管批准仍可按 `thread_id` 从 PostgreSQL Checkpoint 恢复上下文，携带审批凭证与全局 `idempotency_key` 调用 Java 工具网关完成单次执行。

### 3.4 SLA 计时与 Transactional Outbox

- **SLA 引擎**：建单时写入 `first_response_due_at` / `resolve_due_at` 并注册至 Redis ZSet（`deskpilot:sla:warn` / `deskpilot:sla:breach`）。定时任务每 5 秒扫描触发预警与超时升级（转至二线技能组并记录审计），另由 60 秒数据库补偿任务防止 Redis 异常导致漏判。
- **Transactional Outbox**：工单创建、新消息、关单等事件与业务变更在同一数据库事务内写入 `outbox_event`，由中继线程投递到 Redis Stream，Python 消费者按 `event_id` 幂等去重。

### 3.5 关单异步质检与 FAQ 草案整理

关单事件异步触发 `post_close_graph`：先进行 4 维质检评分与违规标记，再对敏感信息（手机号、密钥、邮箱、单号等）脱敏并提炼 FAQ 草案，通过 `pgvector` 在当前租户内查重（余弦相似度 `> 0.90` 标记为 `DUPLICATE_SKIPPED`），新草案进入管理员审核列表，批准发布后触发单篇增量向量同步。

---

## 4. 目录结构

```text
deskpilot/
├── docker-compose.yml           # 开发演示环境（含双租户初始化数据）
├── docker-compose.prod.yml      # 生产空库覆盖配置
├── .env.example                 # 环境变量模板
├── infra/nginx/                 # Nginx 反代、静态资源与 WS/SSE 配置
├── server/                      # Java 17 + Spring Boot 3.4 后端服务
├── ai-engine/                   # Python 3.12 + FastAPI + LangGraph 服务
├── web/                         # React 19 + TypeScript 三端工作台
├── eval/                        # 60 题离线回归集与本地真模型 A/B 评测
├── bench/                       # 并发抢单、竞态回调、租户隔离与恢复演练脚本
├── scripts/                     # CI 验收、首问验证与恢复复测脚本
└── docs/                        # 架构、运维与验收文档
```

---

## 5. 核心数据表

| 分域 | 主要表 | 关键约束 |
|---|---|---|
| 组织与多租户 | `sys_tenant`, `sys_user`, `sys_skill_group`, `sys_group_member` | 角色 `CUSTOMER`/`AGENT`/`SUPERVISOR`/`ADMIN`，在线状态与最大并发工单上限 |
| 工单与会话 | `tkt_ticket`, `tkt_message`, `tkt_event_log` | `status`、`priority`（P0–P3）、`owner_mode`、`assignment_epoch`、`version`、`msg_seq`、`visibility` |
| SLA 与路由 | `sla_policy`, `routing_rule` | 按租户与优先级定义 FRT/TTR，记录预警与违约标记 |
| 工具网关与审批 | `tool_approval_request`, `biz_mock_order`, `biz_mock_api_quota` | `thread_id`、`tool_name`、`args_json`、`risk_level`、`status`、`idempotency_key` 唯一索引 |
| 知识库 | `kb_document`, `kb_faq_draft`, `ai_kb_chunks` | `ai_kb_chunks` 含 `tenant_id`、`embedding`（HNSW）、`tsv`（GIN） |
| 事件与观测 | `outbox_event`, `ai_qa_audit`, `ai_trace_spans`, `ai_eval_runs`, `checkpoints` | 事务发件箱、质检评分、调用链路记录与 LangGraph Checkpoint |

---

## 6. 常用验证命令

```bash
# Java 单元测试与集成测试
cd server && mvn -B test

# Python 单元测试
cd ai-engine && uv run pytest -q

# 前端类型检查、单测与生产构建
cd web && npm run typecheck && npm test && npm run build

# 离线 60 题对比评测
cd ai-engine && uv run python ../eval/run_eval.py --mode compare --no-db
```
