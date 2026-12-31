# DeskPilot 面试深水区架构与量化取证总表（Interview Evidence）

> 历史实验与本轮复测分开记录。面试优先使用[冻结验收记录](FREEZE_CHECK.md)，注明样本数、模拟依赖和环境。下列历史脚本仅在专用隔离环境运行。

---

## 深水区 1：多租户数据硬隔离与混合检索 RAG（HNSW + `tsvector` RRF）

- **业务痛点**：B2B SaaS 平台承载多个企业租户（如云帆 SaaS 与星河物流），纯向量检索既存在短错误码/专有名词召回稀释问题，又存在 HNSW 后置过滤召回不足与跨租户文档泄漏风险。
- **架构解法**：
  1. 认证层 `JwtAuthenticationFilter` + `TenantContext` 强绑定 JWT `tenant_id`，拒绝前端透传租户 ID；所有 MyBatis SQL 与单篇向量删改强制带 `WHERE tenant_id = #{tenantId}`。
  2. 检索层开启 `SET LOCAL hnsw.iterative_scan = relaxed_order`，并行执行租户内 `pgvector` HNSW Top-20 与 PostgreSQL `tsvector` 全文 Top-20，通过 RRF (`k=60`) + 词法覆盖 Rerank 精排，并结合 CRAG 门控与引用核验阻断幻觉。
- **核心代码位置**：
  - [retriever.py](../ai-engine/app/rag/retriever.py)（混合检索 + RRF + Rerank）
  - [indexer.py](../ai-engine/app/rag/indexer.py)（租户隔离增量同步与归档状态同步）
  - [guardrails.py](../ai-engine/app/graphs/guardrails.py)（Prompt 注入拦截 + PII 脱敏 + 引用核验）
- **一键复现命令**：
  ```bash
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
  cd ai-engine && uv run python ../bench/bench_tenant_isolation.py
  ```
- **实测量化数据**：
  - 历史模拟回归共 60 题，其中 30 道检索题按同一规则复算，基线与完整组 Hit@5 均为 30/30，混入其他租户文档分别为 14/30 与 0/30。不能据此声称混合检索提高了命中率。
  - 本轮本地真模型最终独立样本共 14 题。有答案题目标文档首位命中 8/8，直接回复 6/8，另外两题出现矛盾或多余拒答，转人工。无答案题转人工 6/6。
  - 35 次双向跨租户渗透探测（15 API + 20 向量）：**100% 拦截，0 泄漏**。

---

## 深水区 2：高并发抢单乐观锁与 AI/人工竞态防撞车（`assignment_epoch`）

- **业务痛点**：多坐席同时抢同一队列工单易出现双分配；AI 异步推理期间若人工接管，延迟返回的 AI 回复会直接发给客户导致“AI 与人工自相矛盾双回复”。
- **架构解法**：
  1. 抢单采用数据库版本号乐观锁 `WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND assignee_id IS NULL`，冲突返回 `409 Conflict`。
  2. 工单维护单调递增 `assignment_epoch`：人工接管原子递增 `epoch` 并切 `owner_mode='HUMAN'`；AI 回调携带 `expectedEpoch` 与 `expectedMsgSeq`，Java 侧在事务行锁内校验不匹配时自动降级存为仅坐席可见的 `COPILOT_DRAFT`，同时递增 Micrometer 指标 `deskpilot_ai_race_dropped_total`。
- **核心代码位置**：
  - [TicketService.java](../server/src/main/java/com/deskpilot/server/ticket/service/TicketService.java)（乐观锁抢单与原子接管）
  - [TicketMessageService.java](../server/src/main/java/com/deskpilot/server/ticket/service/TicketMessageService.java)（`appendAiReplyWithEpochGuard` 降级与指标埋点）
- **一键复现命令**：
  ```bash
  cd ai-engine && uv run python ../bench/bench_race_and_claim.py
  ```
- **实测量化数据**：
  - 10 单 × 20 并发 = 200 次抢单：精确 `10` 次 `200` + `190` 次 `409`，**0 双分配**，P50 `31.35 ms` / P95 `46.67 ms`。
  - 12 月 30 日隔离复测从接管前工单读取真实归属版本和消息序号。10/10 迟到回调转为内部草稿，无客户可见冲突回复。该轮由脚本签名回调，未启动 AI 消费者。

---

## 深水区 3：L1/L2 安全工具网关与跨重启可恢复 HITL 审批（LangGraph `PostgresSaver`）

- **业务痛点**：退款、重置 API Key、配额扩容等高危写操作不能由 LLM 直接执行，且人工审批可能跨越数小时甚至服务重启，内存态挂起会丢失上下文或造成重复扣款。
- **架构解法**：
  1. 内部回调全链路使用 `HMAC-SHA256`（含时间窗与租户头绑定）；工具分级为 `L1_READ`（直通只读）与 `L2_HIGH_WRITE`（强制主管审批 + 一次性 `approvalToken` + 全局 `idempotencyKey` 防重放）。
  2. LangGraph 编排层采用 `PostgresSaver` 将 `interrupt()` 状态持久化至 PostgreSQL `checkpoints` 表，支持 Python 进程重启后按 `thread_id` 无损 `Command(resume=...)` 续跑。
- **核心代码位置**：
  - [ToolGatewayService.java](../server/src/main/java/com/deskpilot/server/tool/service/ToolGatewayService.java)、[ApprovalWorkflowService.java](../server/src/main/java/com/deskpilot/server/tool/service/ApprovalWorkflowService.java)
  - [hitl_tool_graph.py](../ai-engine/app/graphs/hitl_tool_graph.py)、[checkpointer.py](../ai-engine/app/db/checkpointer.py)
- **一键复现命令**：
  ```bash
  cd ai-engine && uv run pytest tests/test_phase4_hitl_and_copilot.py -v
  cd server && mvn -B -Dtest=Phase4ToolGatewayAndCopilotIntegrationTest test
  ```
- **实测量化数据**：
  - L1/L2 工具与 HITL 审批路由准确率 **`100.00%`**（6/6），跨 `PostgresSaver` 实例重启恢复执行 100% 通过，驳回分支 0 次误调用写工具，相同幂等键重复提交 0 次重复退款。

---

## 深水区 4：关单异步 AI 质检与 FAQ 知识自生长数据飞轮

- **业务痛点**：人工解决的新故障码长期沉淀在工单里，知识库更新滞后；直接把工单入库又会带入客户隐私并产生大量重复文档。
- **架构解法**：
  1. Java 关单事务内写 Transactional Outbox，中继发布 `TICKET_CLOSED` 至 Redis Stream；Python Worker 幂等消费后驱动 4 节点 `post_close_graph`：4 维质检评分+红牌规则 → PII 与单号强脱敏提炼 → `pgvector` 租户内余弦相似度查重（`>0.90` 自动 `DUPLICATE_SKIPPED`）→ HMAC 回调 Java 写 `kb_faq_draft`。
  2. 管理员批准草案在数据库事务提交后立即触发单篇增量向量同步（`/internal/v1/kb/sync`），实现「审批发布即秒级命中 RAG」。
- **核心代码位置**：
  - [post_close_graph.py](../ai-engine/app/graphs/post_close_graph.py)
  - [AdminKbService.java](../server/src/main/java/com/deskpilot/server/kb/service/AdminKbService.java)
- **一键复现命令**：
  ```bash
  cd ai-engine && uv run pytest tests/test_phase5_post_close.py -v
  cd server && mvn -B -Dtest=Phase5QaFaqAndDashboardIntegrationTest test
  ```
- **实测量化数据**：
  - 端到端真机实测新故障码 `ERR_YUNFAN_MESH_9918`：关单后自动完成质检（`overall=90.15`）、100% 脱敏手机号 `13899887766` 与订单号、审核发布 `YF-FAQ-001`（`vectorSynced=true`）后立即检索 **Top-1 命中（`rerank_score=0.4948`）**，星河租户 0 命中。

---

## 深水区 5：SLA 定时升级引擎与 AI 引擎故障优雅降级

- **业务痛点**：企业级工单系统必须保证 SLA 超时自动升级且 AI 侧故障绝不能拖垮核心工单主链路。
- **架构解法**：
  1. `SlaEngineService` 基于 Redis ZSet（`deskpilot:sla:warn` / `deskpilot:sla:breach`）+ 5s 定时扫描 + 60s DB 补偿，超时自动标记 `sla_breached` 并升级至 `escalation_group_id`。
  2. 异构解耦架构：Java 业务底座通过 Outbox 异步发事件，对 AI 同步调用均有超时捕获与降级返回，AI 引擎宕机时人工工单全链路零阻塞。
- **核心代码位置**：
  - [SlaEngineService.java](../server/src/main/java/com/deskpilot/server/sla/SlaEngineService.java)
  - [AiDegradeWatchdogService.java](../server/src/main/java/com/deskpilot/server/ai/service/AiDegradeWatchdogService.java)
- **一键复现命令**：
  ```bash
  uv run --directory ai-engine --frozen python ../scripts/check_load_recovery.py
  ```
- **实测量化数据**：
  - 上述新脚本验证 AI 离线、转人工、恢复及并发读取，结果见[本轮记录](FREEZE_CHECK.md)。以下两项为旧环境历史结果。
  - P1 工单超时 **`1554.39 ms`** 内自动标记预警/违约并升级至二线技能组 `204`；
  - `deskpilot-ai-engine` 真实停机期间，8 步核心人工闭环 **8/8 (100.00%)** 成功，**`0` 个 `HTTP 5xx`**。
