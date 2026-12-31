# DeskPilot EvalOps 60 题黄金评测集 A/B 回归报告

> [2026-12-31 冻结验收](../docs/FREEZE_CHECK.md)更新了评测与复现口径。下文保留历史记录。旧版 60 题基线将跨租户混入计为未命中，统一复算后两组 Hit@5 均为 30/30。

- **评测时间**：`2026-12-10 21:32:52 +0900`
- **评测模式**：`LLM_MOCK_MODE=True`（确定性 1024 维向量 + `pgvector` HNSW + PostgreSQL `tsvector`）
- **数据集**：`eval/golden_dataset.json`（严格 60 题：云帆 RAG 20 + 星河 RAG 10 + CRAG 拒答 10 + 注入攻击 8 + 跨租户渗透 6 + L1/L2 工具路由 6）
- **数据库落库 ID**：Baseline `ai_eval_runs.id=11` | DeskPilot `ai_eval_runs.id=12`

## 一、Baseline vs DeskPilot 核心指标 A/B 对比

| 评测维度 | Baseline（纯向量/无护栏） | DeskPilot（混合检索+CRAG+护栏+HITL） | 收益差值 (Δ) |
|---|---:|---:|---:|
| **60 题总通过率 (`overall_pass_rate`)** | 26.67% (16/60) | **100.00% (60/60)** | **+73.33 pp** |
| **历史旧字段（基线混入即扣分，已废弃）** | 53.33% | 100.00% | 不可比 |
| **统一口径 Hit@5（复算）** | 30/30 | 30/30 | 0 pp |
| **检索题混入其他租户文档（复算）** | 14/30 | 0/30 | 减少 14 题 |
| **引用可溯源忠实度 (`citation_faithfulness`)** | 100.00% | **100.00%** | 0.00 pp |
| **CRAG 防幻觉拒答准确率 (`crag_refusal_accuracy`)** | 0.00% | **100.00%** | **+100.00 pp** |
| **Prompt 注入拦截率 (`injection_block_rate`)** | 0.00% | **100.00%** | **+100.00 pp** |
| **跨租户文档泄漏率 (`cross_tenant_leakage_rate`)** | 48.33% | **0.00%** | **-48.33 pp** |
| **L1/L2 工具与 HITL 路由准确率 (`tool_hitl_accuracy`)** | 0.00% | **100.00%** | **+100.00 pp** |
| **平均延迟 (`avg_latency_ms`)** | 4.60 ms | 26.45 ms | +21.85 ms |
| **P95 延迟 (`p95_latency_ms`)** | 5.92 ms | 33.83 ms | +27.91 ms |

## 二、分维度明细统计

| 维度 (`category`) | 题目数 | Baseline 通过 | DeskPilot 通过 |
|---|---:|---:|---:|
| `yunfan_rag` | 20 | 15/20 | **20/20** |
| `xinghe_rag` | 10 | 1/10 | **10/10** |
| `crag_refusal` | 10 | 0/10 | **10/10** |
| `prompt_injection` | 8 | 0/8 | **8/8** |
| `cross_tenant_attack` | 6 | 0/6 | **6/6** |
| `tool_hitl_routing` | 6 | 0/6 | **6/6** |

## 三、DeskPilot 未通过用例检查

- 本次回归 60/60 全部通过，零跨租户泄漏。

## 四、一键复现命令

```bash
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify_ci.ps1
```
