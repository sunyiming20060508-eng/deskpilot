# DeskPilot · 多租户 AI 工单系统

客户提交问题，AI 检索当前租户的知识库。坐席可以接管工单，主管处理退款等高风险操作的审批。系统区分客户可见的公开回复与坐席内部草稿。

```mermaid
flowchart LR
    UI["客户、坐席、主管工作台"] --> API["Spring Boot · 鉴权、工单、审批"]
    API --> PG[("PostgreSQL · 工单与审批")]
    API --> MQ["Redis Stream · 异步任务"]
    MQ --> AI["FastAPI / LangGraph"]
    AI --> KB[("PostgreSQL · 向量与全文检索")]
    AI -->|带归属版本和消息序号回调| API
```

**本地演示**　使用下文的隔离演示环境，用两个浏览器会话分别扮演同一租户的客户与坐席。客户提问后，坐席在 AI 回复前接管。检查客户窗口和坐席草稿区，确认接管后到达的旧回答只出现在内部。若回调先到，记录实际顺序，不能据此判定接管后分支通过。只使用虚构工单，分享前遮盖账号、访问凭证及客户信息。

![DeskPilot 坐席接管与迟到 AI 回调时序图](docs/diagrams/deskpilot-takeover-sequence.png)

**快速复核**　下方离线复算命令只读本地 JSON，无需启动服务或调用模型。回调的重复、乱序与降级分支见[集成测试](server/src/test/java/com/deskpilot/server/ai/Phase3InternalHmacAndDegradeIntegrationTest.java)。

## 核心文档与实测报告

- [功能冻结验收与复跑步骤](docs/FREEZE_CHECK.md)
- **本地真实模型评测与失败复盘（原 80 题已转回归，另有两组新题）**：[eval/LOCAL_AB_REPORT.md](eval/LOCAL_AB_REPORT.md)
- 正式试运行与运维手册（空库部署/升级/备份恢复）：[docs/PILOT_RUNBOOK.md](docs/PILOT_RUNBOOK.md)
- 完整架构与 6 周实施计划：[docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)
- [历史评测明细](eval/latest_compare.json) · [原始报告](eval/EVAL_REPORT.md)（两组命中判定不一致，比较方法见下方复算）
- 高并发 / 竞态 / 跨租户隔离 / 降级压测报告：[bench/BENCH_REPORT.md](bench/BENCH_REPORT.md)
- [工程资料索引](docs/INTERVIEW_EVIDENCE.md)（早期指标的适用范围见下文）

## 技术栈

| 层级 | 技术选型 |
|---|---|
| **前端三端工作台** (`web/`) | React 19 · TypeScript 5 · Vite · Tailwind CSS · TanStack Query · Zustand · Recharts · STOMP WebSocket |
| **Java 业务底座** (`server/`) | Java 17 · Spring Boot 3.4 · Spring Security (多租户 RBAC + HMAC) · MyBatis · Flyway (V1~V18，支持空库与历史库升级) · WebSocket (STOMP) · Micrometer Prometheus |
| **Python AI 引擎** (`ai-engine/`) | Python 3.12 · FastAPI · LangGraph (`PostgresSaver` 跨重启可恢复 HITL Checkpoint) · Pydantic v2 · `uv` |
| **数据与中间件** (`infra/`) | PostgreSQL 16 + `pgvector` (HNSW + `tsvector` 混合检索) · Redis 7 (Stream / SLA ZSet / 幂等锁) · Nginx · Docker Compose |

## 正式试点

在独立环境按[运维手册第 3 节](docs/PILOT_RUNBOOK.md#3-空库首次安装与历史库升级)配置密钥和首位管理员，合并基础与 prod 两份 Compose 文件启动。默认纯人工，空库不含演示数据。先核对企业、技能组和路由，再开放客户入口。升级保留原迁移路径，切换前按手册第 5 节演练 PostgreSQL 和 Redis 同点恢复。常见故障见第 6 节。

## 开发与演示快速启动

以下单文件命令会加载演示数据。已有正式环境时请勿在同一套容器和卷上执行。

### 方式 A：Docker Compose 全栈一键部署（推荐）

```bash
docker compose up -d --build
```

启动完成后自动拉起 5 个健康容器（`deskpilot-postgres`、`deskpilot-redis`、`deskpilot-server`、`deskpilot-ai-engine`、`deskpilot-web`）：
- **统一访问入口（Nginx 网关）**：`http://127.0.0.1:18088`
- **健康探活**：`GET http://127.0.0.1:18088/api/v1/health`

### 方式 B：本地开发调试模式

```bash
# 1. 启动 PostgreSQL 16 (15432) 与 Redis 7 (16379)
docker compose up -d postgres redis

# 2. 启动 Java 业务底座 (:8080)
cd server && mvn spring-boot:run

# 3. 启动 Python AI 引擎 (:8000，默认 LLM_MOCK_MODE=true 零 API 费用运行)
cd ai-engine && uv run uvicorn app.main:app --host 127.0.0.1 --port 8000

# 4. 启动 React 前端 (:5173，Vite 代理 /api 与 /ws 至 :8080)
cd web && npm install && npm run dev
```

## 双租户默认演示账号（统一开发密码：`DeskPilot@2026`）

| 租户 | 角色 | 用户名 | 说明 |
|---|---|---|---|
| **云帆开放平台 (`yunfan`)** | `CUSTOMER` | `customer_lin` | 极光数科客户 → `/portal` |
| **云帆开放平台 (`yunfan`)** | `AGENT` | `agent_chen` | 账号/账单坐席 → `/agent` |
| **云帆开放平台 (`yunfan`)** | `SUPERVISOR` | `supervisor_xu` | 安全二线主管（含 HITL 审批） → `/agent` & `/admin` |
| **云帆开放平台 (`yunfan`)** | `ADMIN` | `admin_yunfan` | 租户治理管理员 → `/admin` & `/agent` |
| **星河跨境物流 (`xinghe`)** | `CUSTOMER` | `customer_song` | 海韵外贸客户 → `/portal` |
| **星河跨境物流 (`xinghe`)** | `AGENT` | `agent_lu` | 清关处理坐席 → `/agent` |
| **星河跨境物流 (`xinghe`)** | `SUPERVISOR` | `supervisor_gao` | 理赔专家主管 → `/agent` & `/admin` |
| **星河跨境物流 (`xinghe`)** | `ADMIN` | `admin_xinghe` | 租户治理管理员 → `/admin` & `/agent` |

## 本地测试与复核方法

### 1. 检索命中和租户隔离

[历史明细](eval/latest_compare.json)使用模拟向量与模拟生成，检索运行在 PostgreSQL。60 道回归题中仅有 30 道检索题。下表按相同规则复算，命中表示前五条结果中包含任一目标文档，混入表示检索结果含其他租户文档。两项可以同时发生。

| 检索组 | 目标文档 Hit@5 | 混入其他租户文档的题数 |
|---|---|---|
| 基线组，未启用租户过滤 | 30/30 | 14/30 |
| 完整组，启用租户过滤 | 30/30 | 0/30 |

历史评测在基线组把混入其他租户文档也判成未命中，完整组则单独判定。[当前脚本](eval/run_eval.py)已统一 Hit@5 定义，混入仍判整题失败。两组同时改变过滤、检索与应答策略，无法据此判断混合检索的独立收益。离线耗时也不代表在线模型延迟。

在仓库根目录用 Python 3 运行以下代码，可分别得到组名、检索题数、命中题数和混入题数。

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

### 2. 并发、隔离与降级

[2026-12-09 本机记录](bench/BENCH_REPORT.md)来自 Docker Compose 演示环境。各项结果仅适用于当时的版本、数据和请求。

| 场景 | 规模 | 观测结果 |
|---|---|---|
| 坐席抢单 | 10 张工单，每张 20 并发 | 共 10 次成功、190 次冲突，无双分配 |
| 接管后旧回复回调 | 另测 10 轮 | 10 次均转为内部草稿 `COPILOT_DRAFT` |
| 租户隔离 | 15 次接口越权请求和 20 次检索探测 | 样本内未发现跨租户返回 |
| AI 停机 | 停止 AI 容器 | 从建单到关单及大盘检查，8 个步骤均通过 |

**隔离复测（2026-12-30）**　[抢单与回调脚本](bench/bench_race_and_claim.py)从接管前的真实待回复工单读取租户、归属版本和消息序号，携带 expectedEpoch 与 expectedMsgSeq 签名回调。隔离 Java 服务、PostgreSQL 和 Redis 环境下，200 次抢单中 10 次成功、190 次冲突，另外 10 次迟到回调全部降为草稿，无客户可见冲突回复。未启动 AI 消费者。脚本会写入和清理测试数据，仅在专用测试环境运行。

### 3. 本地真实模型 A/B 评测（2026-12-30）

> 下文是首轮基线。[第 4–5 轮检索与转人工复测](eval/LOCAL_AB_REPORT.md#round5)记录了新增样本中的误拦截。后续见[两轮新题与逐题核对](docs/FREEZE_CHECK.md)。

使用本机 Ollama `qwen3-embedding:4b` + `qwen2.5:7b` 与隔离内存 `PGlite`（精确余弦扫描 + `tsvector`），在 80 题独立题库（60 开发集 + 20 冻结留测集，全部强制租户与发布版本过滤，跨租户混入 0）上完成对照与失败修复，完整数据、口径边界与逐题复盘见 [eval/LOCAL_AB_REPORT.md](eval/LOCAL_AB_REPORT.md)：

- **检索对照**：混合检索 + 重排在开发集将 MRR 从 `0.9167` 提至 `0.9333`（但 2-gram OR FTS 噪声导致 `R05` 掉出 Top-5，Hit@5 `30/30 → 29/30`），在 20 题冻结留测集将 MRR 从 `0.9000` 提至 `1.0000`（Hit@1 `8/10 → 10/10`）。
- **缺陷修复与验证**：定位并修复 `guardrails.py` 中的中文改写注入绕过（`S03`，安全集 `10/11 → 11/11`，留测 `4/4`，正常题 0 误拦）以及引用核验的中文 2-gram 与数值闭区间误杀（`R02`/`R17` 修复通过，同时如实记录放宽后暴露的域内高分拒答后置判定与 `R40` 方向词反转边界）。

## 阶段里程碑（全 6 阶段收官）

- [x] Phase 0：工作区骨架与 `docs/IMPLEMENTATION_PLAN.md` 定稿
- [x] Phase 1：基础设施、多租户底座与双租户仿真数据
- [x] Phase 2：完整工单生命周期、SLA 引擎、Outbox 中继与三栏工作台闭环
- [x] Phase 3：租户隔离混合检索 RAG、CRAG 拒答转人工与 `assignment_epoch` 闭环
- [x] Phase 4：安全工具网关（L1/L2 + 幂等键）+ `PostgresSaver` 跨重启 HITL 审批 + Copilot SSE
- [x] Phase 5：关单异步 AI 质检、FAQ 知识自生长查重审批与 `/admin` 运营治理大盘
- [x] Phase 6：EvalOps 60 题黄金评测回归、工程压测取证与 5 容器 Docker Compose 一键部署
