# DeskPilot

一个多租户 B2B 智能工单与客服辅助系统。

在 B2B 客服里引入 AI，最怕出三类事故：不同租户的知识库互相串数据、坐席已经接管工单但 AI 迟到的回复把人工顶掉、模型越权执行退款这类写操作。DeskPilot 围绕这三条边界拆成两套解耦链路——Java（Spring Boot）守住租户隔离、工单状态机、SLA 计时与审批网关，Python（FastAPI + LangGraph）负责混合检索、引用核验与可中断恢复的工具编排；AI 引擎随时停机或超时，工单照常进入人工队列，不卡主流程。

> **快速导航**：[系统概览](#系统概览) · [关键工程设计](#关键工程设计) · [技术栈与目录](#技术栈与目录) · [快速启动](#快速启动) · [评测与演练记录](#评测与演练记录) · [相关文档](#相关文档)

---

## 系统概览

```mermaid
flowchart LR
    UI["客户 / 坐席 / 管理员前端"] --> API["Spring Boot · 鉴权 / 工单 / 审批"]
    API --> PG[("PostgreSQL · 业务表与审批记录")]
    API --> MQ["Redis Stream · 异步事件"]
    MQ --> AI["FastAPI + LangGraph"]
    AI --> KB[("PostgreSQL · pgvector + tsvector")]
    AI -->|携带 epoch 与 msgSeq 回调| API
```

---

## 关键工程设计

### 1. 坐席接管了，迟到的 AI 回复怎么不覆盖人工？

- 坐席抢单使用数据库乐观锁防双分配；接管工单时原子递增工单归属版本 `assignment_epoch`。
- AI 回调 Java 写回消息时必须同时携带 `expectedEpoch` 与 `expectedMsgSeq`，服务层在事务内做条件校验（[TicketMessageService.java](server/src/main/java/com/deskpilot/server/ticket/service/TicketMessageService.java)）；校验不通过的迟到回调不会发给客户，而是降级为仅坐席可见的内部草稿 `COPILOT_DRAFT`。

![坐席接管与迟到 AI 回调时序图](docs/diagrams/deskpilot-takeover-sequence.png)

> 重复、乱序、缺字段与接管降级边界用例见 [Phase3InternalHmacAndDegradeIntegrationTest.java](server/src/test/java/com/deskpilot/server/ai/Phase3InternalHmacAndDegradeIntegrationTest.java)。

### 2. 多租户检索怎么防串库、怎么尽量少胡说？

- 基于 PostgreSQL `pgvector`（HNSW）与 `tsvector` 做混合检索，两路召回都在 SQL 过滤阶段强绑定 `tenant_id` 与已发布版本后再做 RRF 融合和重排（[retriever.py](ai-engine/app/rag/retriever.py)）。
- 生成结果发出前过一遍规则与引用护栏（[guardrails.py](ai-engine/app/graphs/guardrails.py)）：核对 `[Ck]` 引用编号、数值闭区间与单位、方向词以及半拒答矛盾表述，不满足条件时直接转人工而不是硬答。

### 3. 退款这类高风险写操作怎么让主管把关、重启进程后还能续上？

- 工具调用按风险分级：只读查询直接放行；退款、配额调整等写操作在 LangGraph 侧通过 `PostgresSaver` 持久化检查点并中断等待（[hitl_tool_graph.py](ai-engine/app/graphs/hitl_tool_graph.py)）。
- 主管在工作台审批通过后，凭一次性凭证与幂等键回调 Java 网关执行，即使 Python 进程中途重启也能从检查点恢复，并发批准/驳回只允许一条决定生效。

### 4. AI 进程挂了怎么办，关单后怎么沉淀知识？

- **独立降级**：Java 侧超时看门狗（[AiDegradeWatchdogService.java](server/src/main/java/com/deskpilot/server/ai/service/AiDegradeWatchdogService.java)）自动把无响应的工单切进人工队列，客户门户、坐席工作台与 WebSocket（STOMP）实时会话全程不受 AI 进程影响。
- **SLA 与关单质检**：SLA 预警与超时升级采用 Redis ZSet 加数据库补偿；关单后经 Outbox 异步触发质检评分与脱敏 FAQ 草案生成（[post_close_graph.py](ai-engine/app/graphs/post_close_graph.py)），查重并经管理员审核后再增量写回向量索引。

---

## 技术栈与目录

| 模块 | 目录 | 主要技术 |
|---|---|---|
| 前端 | `web/` | React 19、TypeScript 5、Vite、Tailwind CSS、TanStack Query、Zustand、Recharts、STOMP |
| Java 后端 | `server/` | Java 17、Spring Boot 3.4、Spring Security（JWT + HMAC）、MyBatis、Flyway（`V1~V18`）、WebSocket、Micrometer |
| Python AI 服务 | `ai-engine/` | Python 3.12、FastAPI、LangGraph（`PostgresSaver`）、Pydantic v2、`uv` |
| 基础设施 | `infra/` | PostgreSQL 16 + `pgvector`、Redis 7、Nginx、Docker Compose |
| 评测与压测 | `eval/`、`bench/`、`scripts/` | 离线回归集、本地 Ollama + PGlite A/B 脚本、并发/隔离/降级演练脚本 |

---

## 快速启动

默认 `docker-compose.yml` 会加载两套演示租户数据，方便本地直接体验；正式空库部署请合并 `docker-compose.prod.yml` 并参考 [docs/PILOT_RUNBOOK.md](docs/PILOT_RUNBOOK.md#3-空库首次安装与历史库升级)。

### 方式一：Docker Compose 一键启动全栈

```bash
docker compose up -d --build
```

启动 `deskpilot-postgres`、`deskpilot-redis`、`deskpilot-server`、`deskpilot-ai-engine`、`deskpilot-web` 五个容器：
- 访问入口：`http://127.0.0.1:18088`
- 健康检查：`GET http://127.0.0.1:18088/api/v1/health`

### 方式二：本地分进程调试

```bash
# 1. 启动 PostgreSQL (15432) 与 Redis (16379)
docker compose up -d postgres redis

# 2. 启动 Java 服务 (:8080)
cd server && mvn spring-boot:run

# 3. 启动 Python AI 服务 (:8000，默认 LLM_MOCK_MODE=true，无需外部模型 Key)
cd ai-engine && uv run uvicorn app.main:app --host 127.0.0.1 --port 8000

# 4. 启动前端 (:5173，Vite 代理 /api 与 /ws 到 :8080)
cd web && npm install && npm run dev
```

### 默认演示账号（密码均为 `DeskPilot@2026`）

| 租户 | 角色 | 用户名 | 入口 |
|---|---|---|---|
| 云帆开放平台 (`yunfan`) | `CUSTOMER` | `customer_lin` | `/portal` |
| 云帆开放平台 (`yunfan`) | `AGENT` | `agent_chen` | `/agent` |
| 云帆开放平台 (`yunfan`) | `SUPERVISOR` | `supervisor_xu` | `/agent`, `/admin` |
| 云帆开放平台 (`yunfan`) | `ADMIN` | `admin_yunfan` | `/admin`, `/agent` |
| 星河跨境物流 (`xinghe`) | `CUSTOMER` | `customer_song` | `/portal` |
| 星河跨境物流 (`xinghe`) | `AGENT` | `agent_lu` | `/agent` |
| 星河跨境物流 (`xinghe`) | `SUPERVISOR` | `supervisor_gao` | `/agent`, `/admin` |
| 星河跨境物流 (`xinghe`) | `ADMIN` | `admin_xinghe` | `/admin`, `/agent` |

---

## 评测与演练记录

### 1. 一键本地回归

在仓库根目录执行（需 Docker、JDK 17、Maven、`uv`、Node.js）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
```

脚本会启动一次性 PostgreSQL 与 Redis 容器，依次跑完空库迁移与首问验证、Java 集成测试（66 项）、Python 测试（89 项）、前端类型检查/单测（40 项）/构建校验、60 题离线模拟评测以及 Compose 配置检查。

### 2. 60 题离线模拟对比（租户隔离回归）

[eval/latest_compare.json](eval/latest_compare.json) 记录了 `LLM_MOCK_MODE=true` 下的 60 题回归明细，其中 30 题为检索题。统一按“Top-5 包含任一目标文档”统计 Hit@5，跨租户混入单独计数：

| 组别 | 目标文档 Hit@5 | 混入其他租户文档 |
|---|---:|---:|
| 无租户过滤基线 | 30/30 | 14/30 |
| 完整策略（租户过滤 + 护栏） | 30/30 | 0/30 |

> 该回归集同时改变了过滤、检索与拒答策略且使用模拟向量，仅用于验证租户隔离回归，不拿来推算混合检索收益或线上延迟。

在根目录可直接复算：

```python
import json
from pathlib import Path

data = json.loads(Path("eval/latest_compare.json").read_text(encoding="utf-8"))
for group in ("baseline", "deskpilot"):
    rows = [x for x in data[group]["details"] if x["category"].endswith("_rag")]
    hits = sum(bool(set(x["expected_doc_codes"]) & set(x["retrieved_doc_codes"][:5])) for x in rows)
    mixed = sum(bool(x["leaked_docs"]) for x in rows)
    print(group, len(rows), hits, mixed)
```

### 3. 本地真实模型评测（Ollama `qwen3-embedding:4b` + `qwen2.5:7b`）

在隔离内存 `PGlite`（精确余弦扫描 + `tsvector`）上对 80 题题库（60 开发集 + 20 留测集）及后续 2 组新题完成对照，逐题结果与踩坑复盘见 [eval/LOCAL_AB_REPORT.md](eval/LOCAL_AB_REPORT.md) 与 [docs/FREEZE_CHECK.md](docs/FREEZE_CHECK.md)：

- **检索对照**：固定租户与发布版本过滤（异租户/草稿/旧版混入均为 0）。开发集上混合检索 + 重排把 MRR 从 `0.9167` 提到 `0.9333`，同时暴露出 2-gram OR 全文噪声导致 `R05` 掉出 Top-5（Hit@5 `30/30 → 29/30`）；20 题留测集上 MRR 从 `0.9000` 提到 `1.0000`（Hit@1 `8/10 → 10/10`）。
- **护栏迭代与盲测**：通过失败样例修复了中文改写注入绕过、数值闭区间匹配、半拒答矛盾回复与正反政策冲突，并补齐单测；最终独立盲测 14 题中，有答案题首位命中 `8/8`、直接回复 `6/8`（另 2 题因模型输出冗余/矛盾被护栏转人工），无答案题转人工 `6/6`，整体符合预期动作 `12/14`。

### 4. 并发、隔离与降级演练

| 场景 | 规模 | 实测结果 |
|---|---|---|
| 坐席抢单乐观锁 | 10 张工单 × 20 并发 | 10 成功、190 次 `409` 冲突，0 双分配 |
| 接管后迟到 AI 回调 | 10 轮签名回调 | 10/10 转为内部草稿 `COPILOT_DRAFT`，0 客户可见冲突回复 |
| 跨租户越权探测 | 15 接口 + 20 检索 | 35/35 拦截，0 跨租户返回 |
| AI 进程离线与恢复 | 8 客户离线建单 + 恢复新单 + 120 s 读取 | 14.63 s 内全部降级进人工队列；恢复后 0.52 s 返回带引用回复；9,208 次读请求 0 错误（详见 [docs/FREEZE_CHECK.md](docs/FREEZE_CHECK.md)） |

---

## 相关文档

- [系统设计与架构说明](docs/IMPLEMENTATION_PLAN.md)
- [核心机制与实测索引](docs/INTERVIEW_EVIDENCE.md)
- [本地验证与冻结验收记录](docs/FREEZE_CHECK.md)
- [部署与运维手册（空库安装 / 升级 / 备份恢复）](docs/PILOT_RUNBOOK.md)
- [本地真实模型 A/B 评测与失败复盘](eval/LOCAL_AB_REPORT.md)
- [离线 60 题评测报告](eval/EVAL_REPORT.md)
- [并发、隔离与降级测试报告](bench/BENCH_REPORT.md)
