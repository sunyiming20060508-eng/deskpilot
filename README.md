# DeskPilot

一个多租户 B2B 工单与客服辅助系统。Java（Spring Boot）负责工单状态流转、租户隔离、SLA 计时、工具审批网关和实时推送；Python（FastAPI + LangGraph）负责知识库混合检索、引用校验、工具编排以及关单后的质检与 FAQ 整理。

系统按两套链路解耦：AI 引擎不可用或响应超时时，工单自动转入人工队列，核心工单功能不受影响。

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

核心模块：
- **多租户与工单流转**：基于 JWT 绑定 `tenant_id`，支持客户门户、坐席工作台与管理后台；抢单使用数据库乐观锁，支持技能组路由、WebSocket（STOMP）实时消息与断线补拉。
- **并发防冲突（`assignment_epoch`）**：坐席在 AI 回复返回前接管工单时，工单归属版本原子递增；迟到的 AI 回调不再直接发给客户，自动降级为仅坐席可见的内部草稿（`COPILOT_DRAFT`）。
- **租户隔离检索与引用检查**：基于 PostgreSQL `pgvector`（HNSW）+ `tsvector` 做租户内混合检索与重排；回答前校验 `[Ck]` 引用、数值单位、方向词及显式拒答表述，不满足条件时转人工。
- **分级工具调用与人工审批（HITL）**：只读查询直接放行，退款/配额调整等高风险写操作通过 LangGraph `PostgresSaver` 持久化中断状态，待主管审批通过后凭一次性凭证与幂等键回调 Java 执行，重启 Python 进程后可继续恢复。
- **SLA 计时与关单整理**：基于 Redis ZSet + 数据库补偿实现 SLA 预警与超时升级；关单后通过 Outbox 异步触发质检评分与脱敏 FAQ 草案生成，经查重和管理员审核后增量同步到向量索引。

![坐席接管与迟到 AI 回调时序图](docs/diagrams/deskpilot-takeover-sequence.png)

> 上图展示坐席接管与迟到 AI 回调的竞态处理路径。相关重复、乱序与降级边界用例见 [Phase3InternalHmacAndDegradeIntegrationTest.java](server/src/test/java/com/deskpilot/server/ai/Phase3InternalHmacAndDegradeIntegrationTest.java)。

## 技术栈与目录结构

| 模块 | 目录 | 主要技术 |
|---|---|---|
| 前端 | `web/` | React 19, TypeScript 5, Vite, Tailwind CSS, TanStack Query, Zustand, Recharts, STOMP |
| Java 后端 | `server/` | Java 17, Spring Boot 3.4, Spring Security (JWT + HMAC), MyBatis, Flyway (`V1~V18`), WebSocket, Micrometer |
| Python AI 服务 | `ai-engine/` | Python 3.12, FastAPI, LangGraph (`PostgresSaver`), Pydantic v2, `uv` |
| 基础设施 | `infra/` | PostgreSQL 16 + `pgvector`, Redis 7, Nginx, Docker Compose |
| 评测与压测 | `eval/`, `bench/`, `scripts/` | 离线回归集、本地 Ollama + PGlite A/B 脚本、并发/隔离/恢复演练脚本 |

## 快速启动

默认 `docker-compose.yml` 会加载两套演示租户数据，适合本地体验与调试；正式空库部署请合并 `docker-compose.prod.yml` 并参考 [docs/PILOT_RUNBOOK.md](docs/PILOT_RUNBOOK.md#3-空库首次安装与历史库升级)。

### 方式一：Docker Compose 启动全栈

```bash
docker compose up -d --build
```

启动后包含 `deskpilot-postgres`、`deskpilot-redis`、`deskpilot-server`、`deskpilot-ai-engine`、`deskpilot-web` 五个容器：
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

## 测试与评测记录

### 1. 本地全量回归

在仓库根目录执行（需 Docker、JDK 17、Maven、`uv`、Node.js）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
```

脚本会起一次性 PostgreSQL 与 Redis 容器，依次跑完空库迁移与首问验证、Java 集成测试（66 项）、Python 测试（89 项）、前端类型检查/单测（40 项）/构建产物检查、60 题离线模拟评测以及 Compose 配置检查。

### 2. 60 题离线模拟对比（租户过滤与防幻觉）

[eval/latest_compare.json](eval/latest_compare.json) 记录了 `LLM_MOCK_MODE=true` 下的 60 题回归结果，其中 30 题为检索题。统一按“Top-5 包含任一目标文档”统计 Hit@5，跨租户混入单独统计（混入即判整题失败）：

| 组别 | 目标文档 Hit@5 | 混入其他租户文档 |
|---|---:|---:|
| 无租户过滤基线 | 30/30 | 14/30 |
| 完整策略（租户过滤 + 护栏） | 30/30 | 0/30 |

> 注：该离线回归同时改变了过滤、检索与拒答策略，且使用模拟向量，因此不能用来说明混合检索的单独收益或线上延迟。

可在根目录直接复算：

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

在隔离内存 `PGlite`（精确余弦扫描 + `tsvector`）上对 80 题题库（60 开发集 + 20 留测集）及后续 2 组新题完成对照，详细数据与失败样例见 [eval/LOCAL_AB_REPORT.md](eval/LOCAL_AB_REPORT.md) 与 [docs/FREEZE_CHECK.md](docs/FREEZE_CHECK.md)：

- **检索对照**：混合检索 + 重排在开发集将 MRR 从 `0.9167` 提到 `0.9333`（同时暴露 2-gram OR 全文噪声导致 `R05` 掉出 Top-5，Hit@5 `30/30 → 29/30`）；在 20 题留测集上 MRR 从 `0.9000` 提到 `1.0000`（Hit@1 `8/10 → 10/10`）。
- **规则核验边界**：修复了中文改写注入绕过、数值闭区间匹配、半拒答矛盾回复和正反政策冲突等问题；最终独立盲测 14 题中，有答案题首位命中 `8/8`、直接回复 `6/8`（其余 2 题因模型输出冗余/矛盾被拦转人工），无答案题转人工 `6/6`，整体按预期动作 `12/14`。

### 4. 并发、隔离与降级演练

| 场景 | 规模 | 结果 |
|---|---|---|
| 坐席抢单乐观锁 | 10 张工单 × 20 并发 | 10 成功、190 次 `409` 冲突，0 双分配 |
| 接管后迟到 AI 回调 | 10 轮签名回调 | 10/10 转为内部草稿 `COPILOT_DRAFT`，0 客户可见冲突回复 |
| 跨租户越权探测 | 15 接口 + 20 检索 | 35/35 拦截，0 跨租户泄漏 |
| AI 进程离线与恢复 | 8 客户离线建单 + 恢复新单 + 120s 读取 | 14.63s 全部降级进人工队列；恢复后 0.52s 返回带引用回复；9,208 次读请求 0 错误（详见 [docs/FREEZE_CHECK.md](docs/FREEZE_CHECK.md)） |

## 相关文档

- [系统设计与架构说明](docs/IMPLEMENTATION_PLAN.md)
- [核心机制与实测记录](docs/INTERVIEW_EVIDENCE.md)
- [本地验证与冻结验收记录](docs/FREEZE_CHECK.md)
- [部署与运维手册（空库安装 / 升级 / 备份恢复）](docs/PILOT_RUNBOOK.md)
- [本地真实模型 A/B 评测与失败复盘](eval/LOCAL_AB_REPORT.md)
- [离线 60 题评测报告](eval/EVAL_REPORT.md)
- [并发、隔离与降级测试报告](bench/BENCH_REPORT.md)
