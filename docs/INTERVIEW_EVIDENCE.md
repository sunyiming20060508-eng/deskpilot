# DeskPilot 核心机制与实测记录

> 历史实验与 2026-12-31 复测分开记录，优先参考 [FREEZE_CHECK.md](FREEZE_CHECK.md) 中的最新口径、样本数与运行环境。下列 `bench/` 历史脚本会写入测试数据，仅建议在专用隔离环境运行。

---

## 1. 多租户隔离与混合检索 RAG（HNSW + `tsvector` RRF）

- **问题背景**：多企业租户共用同一套服务与向量库时，需要同时避免跨租户数据泄漏、纯向量对短错误码/专有名词召回弱，以及 HNSW 过滤后的召回衰减问题。
- **实现方式**：
  1. `JwtAuthenticationFilter` + `TenantContext` 从 JWT 绑定 `tenant_id`，拒绝客户端透传租户 ID；MyBatis 查询与向量增删改均强制带 `tenant_id` 条件。
  2. 检索前设置 `SET LOCAL hnsw.iterative_scan = relaxed_order`，并行查询租户内 `pgvector` HNSW Top-20 与 PostgreSQL `tsvector` Top-20，经 RRF（`k=60`）与词法覆盖重排后，结合 CRAG 分数门控及引用/数值/极性核验拦截无依据回复。
- **相关代码**：
  - [retriever.py](../ai-engine/app/rag/retriever.py)（混合检索 + RRF + 重排）
  - [indexer.py](../ai-engine/app/rag/indexer.py)（租户隔离增量同步与归档同步）
  - [guardrails.py](../ai-engine/app/graphs/guardrails.py)（注入拦截、PII 脱敏与引用核验）
- **复现命令**：
  ```bash
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
  cd ai-engine && uv run python ../bench/bench_tenant_isolation.py
  ```
- **实测数据**：
  - 60 题模拟回归中 30 道检索题按统一口径复算，无过滤基线与完整组 Hit@5 均为 `30/30`，跨租户混入分别为 `14/30` 与 `0/30`（不能据此说明混合检索提高了命中率）。
  - 本机真模型（`qwen3-embedding:4b` + `qwen2.5:7b`）最终独立盲测 14 题：有答案题首位命中 `8/8`、直接回复 `6/8`（另 2 题因矛盾或多余拒答转人工），无答案题转人工 `6/6`。
  - 35 次双向跨租户越权探测（15 API + 20 检索）：`35/35` 拦截，`0` 泄漏。

---

## 2. 高并发抢单乐观锁与接管竞态控制（`assignment_epoch`）

- **问题背景**：多坐席同时抢同一张工单容易产生双分配；AI 异步生成期间若坐席已人工接管，迟到的 AI 回调若直接发出会造成客户看到冲突回复。
- **实现方式**：
  1. 抢单更新条件带 `WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND assignee_id IS NULL`，版本冲突返回 `409 Conflict`。
  2. 工单维护单调递增 `assignment_epoch`：人工接管原子递增 `epoch` 并切 `owner_mode='HUMAN'`；AI 回调携带 `expectedEpoch` 与 `expectedMsgSeq`，Java 在行锁事务中发现不匹配时自动降级存为仅坐席可见的 `COPILOT_DRAFT`，同时递增 `deskpilot_ai_race_dropped_total`。
- **相关代码**：
  - [TicketService.java](../server/src/main/java/com/deskpilot/server/ticket/service/TicketService.java)（乐观锁抢单与接管）
  - [TicketMessageService.java](../server/src/main/java/com/deskpilot/server/ticket/service/TicketMessageService.java)（`appendAiReplyWithEpochGuard` 降级与指标埋点）
- **复现命令**：
  ```bash
  cd ai-engine && uv run python ../bench/bench_race_and_claim.py
  ```
- **实测数据**：
  - 10 单 × 20 并发 = 200 次抢单：精确 `10` 次 `200` + `190` 次 `409`，`0` 双分配，P50 `31.35 ms` / P95 `46.67 ms`。
  - 12 月 30 日隔离复测从接管前待回复工单读取真实归属版本和消息序号，10/10 迟到回调均降为内部草稿，无客户可见冲突回复（该轮由脚本签名回调，未启动 AI 消费者）。

---

## 3. 分级工具网关与可恢复 HITL 审批（LangGraph `PostgresSaver`）

- **问题背景**：退款、重置 API Key、配额调整等高风险写操作不能由模型直接执行，且审批可能跨越服务重启，内存挂起容易丢状态或导致重复扣款。
- **实现方式**：
  1. 内部回调链路采用 `HMAC-SHA256`（含时间窗与租户头绑定）；工具划分为 `L1_READ`（只读直通）与 `L2_HIGH_WRITE`（强制主管审批 + 一次性 `approvalToken` + 全局 `idempotencyKey` 幂等校验）。
  2. LangGraph 使用 `PostgresSaver` 将 `interrupt()` 状态持久化到 PostgreSQL `checkpoints` 表，Python 进程重启后仍可按 `thread_id` 执行 `Command(resume=...)` 恢复流程。
- **相关代码**：
  - [ToolGatewayService.java](../server/src/main/java/com/deskpilot/server/tool/service/ToolGatewayService.java)、[ApprovalWorkflowService.java](../server/src/main/java/com/deskpilot/server/tool/service/ApprovalWorkflowService.java)
  - [hitl_tool_graph.py](../ai-engine/app/graphs/hitl_tool_graph.py)、[checkpointer.py](../ai-engine/app/db/checkpointer.py)
- **复现命令**：
  ```bash
  cd ai-engine && uv run pytest tests/test_phase4_hitl_and_copilot.py -v
  cd server && mvn -B -Dtest=Phase4ToolGatewayAndCopilotIntegrationTest test
  ```
- **实测数据**：
  - L1/L2 工具路由与审批分支 `6/6` 通过；跨 `PostgresSaver` 实例重启恢复通过；驳回分支 `0` 次误调用写工具；重复幂等键 `0` 次重复退款。

---

## 4. 关单异步质检与 FAQ 草案整理

- **问题背景**：人工解决的新故障信息容易沉淀在历史工单中难以复用，但直接入库又可能带入客户隐私或产生重复文档。
- **实现方式**：
  1. 关单事务内写入 Transactional Outbox，中继发布 `TICKET_CLOSED` 至 Redis Stream；Python Worker 幂等消费后运行 4 节点 `post_close_graph`：4 维质检与违规检查 → PII 与单号脱敏 → `pgvector` 租户内余弦相似度查重（`> 0.90` 标记 `DUPLICATE_SKIPPED`）→ HMAC 回调 Java 写入 `kb_faq_draft`。
  2. 管理员批准草案后在事务提交后触发单篇增量向量同步（`/internal/v1/kb/sync`），发布后即可被检索命中。
- **相关代码**：
  - [post_close_graph.py](../ai-engine/app/graphs/post_close_graph.py)
  - [AdminKbService.java](../server/src/main/java/com/deskpilot/server/kb/service/AdminKbService.java)
- **复现命令**：
  ```bash
  cd ai-engine && uv run pytest tests/test_phase5_post_close.py -v
  cd server && mvn -B -Dtest=Phase5QaFaqAndDashboardIntegrationTest test
  ```
- **实测数据**：
  - 端到端测试新故障码 `ERR_YUNFAN_MESH_9918`：关单后自动完成质检（`overall=90.15`）、脱敏手机号 `13899887766` 与订单号，审核发布 `YF-FAQ-001`（`vectorSynced=true`）后检索 Top-1 命中（`rerank_score=0.4948`），另一租户 `0` 命中。

---

## 5. SLA 超时升级与 AI 故障降级

- **问题背景**：工单系统需确保 SLA 超时能自动升级处理，且 AI 服务故障不能影响核心人工工单主流程。
- **实现方式**：
  1. `SlaEngineService` 基于 Redis ZSet（`deskpilot:sla:warn` / `deskpilot:sla:breach`）+ 5 秒定时扫描 + 60 秒数据库补偿，超时自动标记 `sla_breached` 并升级到 `escalation_group_id`。
  2. Java 通过 Outbox 异步发事件，对 AI 的同步调用均有超时捕获与降级路径，AI 不可用时人工工单链路正常可用。
- **相关代码**：
  - [SlaEngineService.java](../server/src/main/java/com/deskpilot/server/sla/SlaEngineService.java)
  - [AiDegradeWatchdogService.java](../server/src/main/java/com/deskpilot/server/ai/service/AiDegradeWatchdogService.java)
- **复现命令**：
  ```bash
  uv run --directory ai-engine --frozen python ../scripts/check_load_recovery.py
  ```
- **实测数据**：
  - 新脚本验证了 AI 进程离线降级、恢复与并发读稳定性，详见 [FREEZE_CHECK.md](FREEZE_CHECK.md)。
  - 旧环境历史记录：P1 工单超时 `1554.39 ms` 内触发预警/违约并升级至技能组 `204`；停止 `deskpilot-ai-engine` 容器期间，8 步人工闭环 `8/8` 通过，`0` 个 `HTTP 5xx`。
