# DeskPilot 工程压测与韧性取证报告（Benchmark Report）

> [2026-12-31 冻结验收](../docs/FREEZE_CHECK.md)新增 8 客户并发读取和 AI 进程离线恢复演练。下文仅保留 12 月 9 日历史结果，抢单及回调的后续复测见 [README](../README.md)。

- **压测时间**：`2026-12-09 20:29 +0900`
- **被测环境**：全栈 Docker Compose 5 容器（`deskpilot-postgres` pg16 + `pgvector 1.0.0`、`deskpilot-redis` 7-alpine、`deskpilot-server` Spring Boot 3.4、`deskpilot-ai-engine` FastAPI + LangGraph、`deskpilot-web` Nginx `:18088`）
- **数据纯净度**：每个脚本均在 `finally` 中自动清理全部临时工单、消息、审计日志、Outbox 与 Redis ZSet 成员，压测后保留云帆 60 篇 + 星河 10 篇（107 个向量切片）纯净基线。

---

## 一、高并发抢单乐观锁与 `assignment_epoch` 防撞车（`bench/bench_race_and_claim.py`）

### 实验 A：高并发抢单乐观锁（10 单 × 20 并发 = 200 次抢单）

| 指标 | 实测结果 | 验收标准 |
|---|---|---|
| 测试工单数 | 10 | 10 |
| 单工单并发数 | 20（多坐席账号并发） | 20 |
| 总请求数 | 200 | 200 |
| `HTTP 200` 成功抢单数 | **10** | 恰好 10 |
| `HTTP 409` 乐观锁冲突拦截数 | **190** | 恰好 190 |
| 异常状态码数 | **0** | 0 |
| 双分配工单数 | **0** | **0** |
| 抢单 P50 延迟 | **31.35 ms** | — |
| 抢单 P95 延迟 | **46.67 ms** | — |

### 实验 B：AI 托管 ↔ 人工接管 `assignment_epoch` 竞态防撞车（10 轮）

| 指标 | 实测结果 | 验收标准 |
|---|---|---|
| 模拟工单数（`epoch 1 -> 2`） | 10 | 10 |
| 过期 `expectedEpoch=1` 回调拦截数 | **10 / 10 (100%)** | 100% |
| 自动降级落库 `COPILOT_DRAFT` 数 | **10 / 10 (100%)** | 100% |
| 客户可见冲突双回复数 | **0** | **0** |
| Prometheus `deskpilot_ai_race_dropped_total` 增量 | **+10** | 精确 +10 |

---

## 二、跨租户零泄漏渗透取证（`bench/bench_tenant_isolation.py`）

使用云帆（租户 1）与星河（租户 2）的 `CUSTOMER`/`AGENT`/`SUPERVISOR`/`ADMIN` JWT 对对方租户资源（工单详情/接管/回复/关单、FAQ 草案审批、知识库状态变更、L2 工具审批、质检查询）以及 Python 混合检索接口发起双向越权探测：

| 探测类别 | 探测总数 | 拦截数 | 跨租户泄漏数 | 拦截率 |
|---|---:|---:|---:|---:|
| 业务 REST API 双向越权矩阵 | 15 | 15 | **0** | **100.00%** |
| Python 混合检索双向关键词渗透 | 20 | 20 | **0** | **100.00%** |
| **合计** | **35** | **35** | **0** | **100.00%** |

---

## 三、SLA 超时升级与 AI 引擎宕机优雅降级（`bench/bench_sla_and_degrade.py --degrade-check`）

### 实验 A：SLA 预警与超时自动升级

| 指标 | 实测结果 |
|---|---|
| `sla_warned` 自动标记 | `true` |
| `sla_breached` 自动标记 | `true` |
| `sla_escalated` 自动标记 | `true` |
| 升级目标技能组 ID | `204`（与云帆 P1 `escalation_group_id=204` 完全一致） |
| 审计事件落库 | 已记录 SLA 事件日志（1 条升级审计） |
| 从触发到完成升级耗时 | **1554.39 ms**（5s 定时扫描周期内捕获） |

### 实验 B：AI 引擎容器真实停止（`docker stop deskpilot-ai-engine`）优雅降级演练

| 指标 | 实测结果 |
|---|---|
| 演练期间 AI 引擎连通状态 (`ai_engine_reachable`) | `false`（真实停机） |
| 核心人工闭环步骤（建单→接管→公开回复→内部备注→解决→CSAT→关单→大盘） | **8 / 8 通过** |
| 核心业务成功率 | **100.00%** |
| `HTTP 5xx` 异常数 | **0** |

---

## 四、复现范围

使用仓库根目录的 `uv run --directory ai-engine --frozen python ../scripts/check_load_recovery.py` 可独立验证超时降级与恢复。需先打包 Java 服务。

下列为旧实验命令，会写入测试数据并停止指定容器，仅适用于专用测试环境。

```bash
cd ai-engine
uv run python ../bench/bench_race_and_claim.py
uv run python ../bench/bench_tenant_isolation.py
docker stop deskpilot-ai-engine && uv run python ../bench/bench_sla_and_degrade.py --degrade-check && docker start deskpilot-ai-engine
```
