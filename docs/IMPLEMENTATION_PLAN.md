# DeskPilot — 企业级 AI-Native 智能工单与客户支持平台实施计划

## 目标概述（Goal Description）

构建一个**贴合真实企业 B2B SaaS 场景、完整闭环、非 Demo 化**的智能工单与客户支持平台（对标 Zendesk AI / Intercom Fin），与《邻里生活》C 端微服务项目形成**「C 端高并发微服务 + B 端多租户 AI-Native 企业工作台」**的简历项目矩阵。

### 设计铁律（彻底区别于个人 Demo）
1. **拿掉 AI 依然是完整企业软件**：具备多租户隔离、三端多角色（客户门户 / 坐席工作台 / 运营治理后台）、工单有限状态机、技能组负载均衡路由、SLA 倒计时与超时升级引擎、实时双向通信与效能统计看板；Python AI 引擎宕机时系统自动优雅降级至纯人工队列，核心工单业务 100% 可用。
2. **AI 深度嵌入 4 个真实业务节点，绝非外挂聊天框**：入站 L1 自治分流与 CRAG 拒答转人工 → 坐席三栏 Copilot 实时草拟与溯源 → 分级安全工具网关 + LangGraph `PostgresSaver` 断点可恢复 HITL 审批 → 结单异步 AI 质检与 FAQ 知识自生长闭环。
3. **先取证再交付的实测体系**：项目内置 60 条多维度黄金评测集（`eval/`）与高并发竞态/降级压测套件（`bench/`），每一条写入简历的技术难点均有可当场复现的量化数据。

---

## 需确认的关键设计决策

1. **数据库选型（PostgreSQL 16 + `pgvector`）**：同时承载业务主表、租户隔离混合检索（`tsvector` + HNSW）与 LangGraph Checkpoint 持久化，Docker 一键拉起，与 MySQL 8 + ES 形成技术栈互补。
2. **默认内置的双租户仿真业务场景**：
   - 主租户 **「云帆开放平台 SaaS」**：涵盖账号权限、账单/发票/退款、API 集成排障、订阅配额、安全合规 5 大工单域 + 60 篇企业帮助文档 + 模拟订单/API 配额工具接口。
   - 第二租户 **「星河跨境物流」**：专门用于多租户业务库 + 向量库零泄漏隔离验证。
3. **大模型对接策略**：Python AI 引擎统一走 OpenAI 兼容协议，通过 `.env` 无缝切换 DeepSeek / 阿里云 DashScope（通义千问 + `text-embedding-v3`）/ 本机 Ollama，并内置确定性 Mock LLM 模式用于 CI 单元测试零费用运行。
4. **范围边界（4~6 周防烂尾守则）**：聚焦核心企业链路，不做邮件 IMAP 收发、电话呼叫中心（CTI）与三方 IM 开放平台审核接入（保留标准 Webhook 扩展点）。

---

## 系统总体架构与职责边界

### 1. 架构全景图

```mermaid
flowchart TB
    subgraph Clients["React 19 + TypeScript + Tailwind + shadcn/ui 三端工作台"]
        Portal["客户门户 /portal<br/>自助知识库 · 提工单 · 实时对话 · CSAT评价"]
        Desk["坐席工作台 /agent<br/>三栏队列 · 公开/内部备注 · Copilot草拟 · HITL审批"]
        Admin["运营与AI治理台 /admin<br/>路由/SLA配置 · 知识库&FAQ审批 · 质检 · EvalOps看板"]
    end

    Nginx["Nginx 统一入口 (:8088)<br/>静态资源 · /api 反代 · WS/SSE 零缓冲转发"]

    subgraph JavaCore["Java 业务底座 deskpilot-server (Spring Boot 3.4, :8080)"]
        Auth["多租户 JWT + RBAC 拦截器<br/>TenantContext 强校验"]
        TicketFSM["工单状态机 + assignment_epoch 并发守卫<br/>技能组最小负载路由"]
        SLA["SLA 倒计时引擎<br/>Redis ZSet 延迟队列 + DB 补偿"]
        Realtime["WebSocket (STOMP) + SSE 推流枢纽"]
        ToolGW["分级安全工具网关 Tool Gateway<br/>HMAC验签 · 参数白名单 · 高危HITL审批单 · 幂等键"]
        Outbox["Transactional Outbox 本地消息表<br/>+ 定时中继至 Redis Stream"]
    end

    subgraph PythonAI["Python AI 编排引擎 deskpilot-ai (FastAPI + LangGraph, :8000)"]
        Guard["双侧安全护栏<br/>PII脱敏 · Prompt注入检测 · Schema强校验"]
        L1Graph["L1 入站自治分流图<br/>意图/情绪分类 · CRAG反思 · 引用核验 · HandoffBrief"]
        CopilotGraph["坐席 Copilot 图<br/>流式草拟 · 摘要 · 建议标签"]
        HitlGraph["可恢复 HITL 工具图<br/>PostgresSaver Checkpoint + interrupt() 挂起/恢复"]
        QaGraph["结单质检 & FAQ 知识挖掘图<br/>异步消费 · 去重草案生成"]
        EvalRunner["EvalOps 评测回归引擎<br/>60+ 黄金集 · A/B 对比指标"]
    end

    subgraph Infra["基础设施层 (Docker Compose)"]
        PG[("PostgreSQL 16 + pgvector<br/>业务表 + ai_kb_chunks(HNSW/tsvector) + Checkpoints")]
        Redis[("Redis 7<br/>Stream队列 · SLA ZSet · 分布式锁 · 在线负载")]
    end

    LLM["外部/本地模型 (OpenAI 兼容)<br/>DeepSeek / DashScope / Ollama"]

    Clients --> Nginx
    Nginx -->|REST / WS / SSE| JavaCore
    JavaCore --> PG
    JavaCore --> Redis
    Outbox -->|Redis Stream 异步事件| PythonAI
    JavaCore -->|Sync/SSE HTTP + HMAC| PythonAI
    PythonAI -->|回调业务API / Tool Gateway + HMAC| JavaCore
    PythonAI -->|仅读写 ai_* 表 & Checkpoints| PG
    PythonAI --> LLM
```

### 2. Java 与 Python 的严格契约边界（零双写脏数据）

| 职责维度 | Java (`server/`) | Python (`ai-engine/`) |
|---|---|---|
| **数据库权限** | 读写全部业务主表（`sys_*`、`tkt_*`、`sla_*`、`kb_document`、`biz_*`、`outbox_*`） | **仅读写 `ai_*` 专属表**（`ai_kb_chunks`、`checkpoints`、`ai_trace_spans`、`ai_eval_*`），绝不直写业务表 |
| **认证与多租户** | 唯一外部入口，校验 JWT 与 RBAC，签发内部头（`X-Tenant-Id`、`X-Actor-Id`、`X-Internal-Signature`） | 校验内部 HMAC 签名，强制把 `tenant_id` 注入向量/全文查询条件与 LangGraph State |
| **写操作执行** | Tool Gateway 校验权限、参数白名单、审批状态、`idempotency_key` 后落库执行 | 仅发起 Tool 请求；遇到高危写工具调用 LangGraph `interrupt()` 持久化挂起 |
| **高可用降级** | 独立运行全部工单、路由、SLA、人工对话与看板；调 Python 超时/熔断自动降级路由人工 | 无状态横向可扩展（状态全存 PG Checkpoint），重启不丢审批中任务 |

---

## 核心技术深水区设计（面试硬核亮点）

### 深水区 1：工单状态机与「AI 托管 ↔ 人工接管」`assignment_epoch` 并发防撞车

- **问题**：AI 托管推理耗时 2~5 秒，期间坐席抢先「人工接管」并回复客户；若无守卫，AI 完成推理后会把过时消息再次推给客户，造成冲突双回复事故。
- **解法**：`tkt_ticket` 表维护 `owner_mode`（`AI_AUTO` / `HUMAN`）与单调递增 `assignment_epoch BIGINT`（每次接管/转派原子 `+1`）。AI 推理携带 `expected_epoch`，回调 Java 写入回复时在事务中校验：
  ```sql
  UPDATE tkt_ticket
  SET last_message_at = NOW(), updated_at = NOW()
  WHERE id = :ticketId AND tenant_id = :tenantId
    AND owner_mode = 'AI_AUTO' AND assignment_epoch = :expectedEpoch;
  ```
  受影响行数为 `0` 则拒绝发送给客户，自动降级存为 `COPILOT_DRAFT` 仅供坐席参考并打点 `deskpilot_ai_race_dropped_total`。坐席并发抢单走 `WHERE assignee_id IS NULL AND version = :v` 乐观锁。

### 深水区 2：多租户零泄漏混合检索 + CRAG 证据核验防幻觉

1. **租户硬隔离混合检索（PG 16 + pgvector 0.8+）**：
   - `ai_kb_chunks` 同时建 `pgvector` HNSW 索引与 `tsvector` GIN 索引。
   - 查询时开启 `SET LOCAL hnsw.iterative_scan = relaxed_order;` 解决 `WHERE tenant_id = :tid AND status = 'PUBLISHED'` 过滤下的 HNSW 召回衰减问题。
   - 双路 Top-20 经 **RRF** 融合 + Rerank 精排取 Top-5。
2. **CRAG 证据充分性门控 + Citation Verifier**：
   - 精排最高分低于阈值或回答中 `[C1]` 引用无法被原文支撑时，**拒绝猜测编造**，直接生成含「已检索摘要 + 知识缺口」的 `HandoffBrief` 转人工。

### 深水区 3：基于 LangGraph `PostgresSaver` 的断点可恢复 HITL 工具审批

```mermaid
stateDiagram-v2
    [*] --> SecurityGuard: 收到入站事件(含 tenant_id, epoch)
    SecurityGuard --> HandoffNode: 检测到高情绪 / 显式转人工 / 注入攻击
    SecurityGuard --> IntentClassifier: 安全放行 + PII脱敏
    IntentClassifier --> HybridRAG: 业务咨询 / 排障问答
    IntentClassifier --> ToolPlanner: 需查询或变更业务状态
    HybridRAG --> CitationVerify: 混合检索 + Rerank
    CitationVerify --> ReplyCustomer: 证据充分且引用通过
    CitationVerify --> HandoffNode: 置信度不足 / 无答案(防幻觉)
    ToolPlanner --> ReadOnlyTool: L1 只读工具(查订单/查API日志)
    ReadOnlyTool --> ReplyCustomer: 整合真实数据回复
    ToolPlanner --> InterruptWait: L2 高危写工具(退款/发补偿券/重置密钥)
    state InterruptWait {
        [*] --> SaveCheckpoint: 序列化 State 写入 PG Checkpoint
        SaveCheckpoint --> CreateApproval: 回调 Java 创建审批单 + WS推送坐席
        CreateApproval --> Suspended: LangGraph interrupt() 挂起释放线程
    }
    Suspended --> ResumeToolExec: 主管批准 -> /resume 携带 approval_token
    Suspended --> RejectedReply: 主管驳回 -> 携带驳回理由恢复图
    ResumeToolExec --> ReplyCustomer: 凭幂等键调 Java 工具网关执行并通知客户
    RejectedReply --> ReplyCustomer: 生成合规解释或转人工
    HandoffNode --> [*]: 写入交接简报 + Java路由人工坐席
    ReplyCustomer --> [*]: 校验 epoch 后推流给客户
```

- **真机验证点**：审批挂起后重启 Python 容器，主管在前端点「批准」，系统从 PostgreSQL Checkpoint 恢复上下文，带审批凭证与 `idempotency_key` 调 Java 工具网关幂等执行恰好一次。

### 深水区 4：SLA 实时倒计时与 Outbox 可靠事件机制

- **SLA 引擎**：建单写入 `first_response_due_at` / `resolve_due_at` 并注册至 Redis ZSet（`sla:warn`、`sla:breach`）。剩余 20% 推黄牌预警，超时自动升级至二线技能组并记录审计；每分钟 DB 补偿扫表防止 Redis 重启漏判。
- **Transactional Outbox**：工单创建、新消息、关单事件在 Java 本地事务同库写入 `outbox_event`，中继线程推至 Redis Stream，Python 消费端按 `event_id` 幂等去重。

### 深水区 5：AI 结单质检与知识库自生长闭环

- 关单后 Outbox 异步驱动 `post_close_graph.py`：输出 4 维质检分与红牌预警；对高分解决且原知识库未命中的工单提炼脱敏 FAQ 草案，经 `pgvector` 相似度查重（> 0.90 过滤重复）后进入管理员审核流，审核发布即生效。

---

## 仓库目录结构

```text
deskpilot/
├── docker-compose.yml                 # PG16(pgvector) + Redis7 + Java + Python + Nginx
├── .env.example                       # 统一环境变量模板
├── README.md                          # 项目说明、启动指引与实测数据总表
├── docs/
│   └── IMPLEMENTATION_PLAN.md         # 本实施计划文档
├── infra/
│   └── nginx/                         # 统一入口配置（静态资源 /api 反代 / WS & SSE 零缓冲）
├── server/                            # [Java 17 + Spring Boot 3.4] 业务底座
├── ai-engine/                         # [Python 3.12+ + FastAPI + LangGraph] AI 编排引擎
├── web/                               # [React 19 + TypeScript + Tailwind + shadcn/ui] 三端前端
├── eval/                              # 60 条多维黄金评测集与 A/B 回归脚本
└── bench/                             # 并发抢单 / epoch 竞态 / 租户隔离 / SLA 降级压测套件
```

---

## 核心数据库建模（PostgreSQL 16 + pgvector）

| 分域 | 核心表 | 关键字段与并发/治理约束 |
|---|---|---|
| **组织与多租户** | `sys_tenant`, `sys_user`, `sys_skill_group`, `sys_group_member` | `role`（`CUSTOMER`/`AGENT`/`SUPERVISOR`/`ADMIN`）、坐席在线状态与最大并发工单上限 |
| **工单与会话** | `tkt_ticket`, `tkt_message`, `tkt_event_log` | `status`、`priority`（P0~P3）、`owner_mode`、`assignment_epoch`、`version`、`msg_seq`、`visibility` |
| **SLA 与路由** | `sla_policy`, `routing_rule` | 按租户+优先级配置 FRT/TTR；`first_response_due_at`、`resolve_due_at`、`sla_warned`、`sla_breached` |
| **安全工具与审批** | `tool_approval_request`, `biz_mock_order`, `biz_mock_api_quota` | `thread_id`、`tool_name`、`args_json`、`risk_level`、`status`、`idempotency_key`（唯一索引） |
| **知识库与自生长** | `kb_document`, `kb_faq_draft`, `ai_kb_chunks` | `ai_kb_chunks` 含 `tenant_id`、`embedding vector(1024)`（HNSW）、`tsv tsvector`（GIN） |
| **可靠事件与治理** | `outbox_event`, `ai_qa_audit`, `ai_trace_spans`, `ai_eval_runs`, `checkpoints` | 本地事务消息表、4 维质检、全链路 Span 与 LangGraph Checkpoint |

---

## 6 周分阶段实施路线图

- **Phase 1（Week 1）地基与多租户骨架**：Docker Compose（PG16+pgvector、Redis7）、Java Spring Boot 3.4 + Flyway `V1~V3` + 多租户 JWT/RBAC + 双租户仿真数据、React 19+TS 三端基础框架。
- **Phase 2（Week 2）完整人工工单闭环与 SLA 引擎**：工单 FSM、并发抢单乐观锁、最小负载路由、Redis ZSet SLA 预警/升级、WebSocket 实时会话与断线 `msg_seq` 补拉、Outbox 中继、客户门户与坐席三栏工作台。
- **Phase 3（Week 3）混合检索 RAG 与 L1 自治分流**：Python FastAPI + LangGraph 底座、租户隔离 HNSW+tsvector RRF 检索与 Rerank、CRAG 门控 + 引用核验 + 结构化转人工、`assignment_epoch` 防撞车闭环。
- **Phase 4（Week 4）安全工具网关 + 可恢复 HITL 审批 + 坐席 Copilot**：Java Tool Gateway（L1 只读 / L2 需审批写工具 + 幂等键）、LangGraph `PostgresSaver` Checkpoint `interrupt()` 挂起与重启恢复、右侧 Copilot SSE 草拟与 Trace 抽屉。
- **Phase 5（Week 5）异步质检、知识自生长与治理大盘**：关单触发 `post_close_graph` 质检打分与查重 FAQ 草案生成、`/admin` 知识审核与运营/质检看板。
- **Phase 6（Week 6）EvalOps 回归、工程压测与容器部署**：60 条黄金评测集对比报告、并发/竞态/隔离/降级压测取证、Nginx + Docker Compose 一键部署与面试复盘文档。

---

## 验收与取证命令规划

- **Java 单测与集成测试**：`cd server && mvn -B test`
- **Python 自动化测试**：`cd ai-engine && uv run pytest -q`
- **React 类型检查、单测与构建**：`cd web && npm run typecheck && npm run test && npm run build`
- **AI 质量与安全评测**：`python eval/run_eval.py --mode compare`
- **高并发竞态、租户隔离与故障降级压测**：`python bench/bench_race_and_claim.py` / `bench_tenant_isolation.py` / `bench_sla_and_degrade.py`
