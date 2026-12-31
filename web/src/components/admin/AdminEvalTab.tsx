import { useQuery } from '@tanstack/react-query';
import { fetchAdminEvalRuns } from '../../api/endpoints';
import type { EvalRunRecord } from '../../types/api';

function parseRun(run: EvalRunRecord) {
  try {
    const metrics: Record<string, unknown> = JSON.parse(run.metricsJson);
    const { batch_id: batch, dataset_version: version } = metrics;
    if (typeof batch !== 'string' || !batch || typeof version !== 'string' || !version) return [];
    if (run.scope !== 'GLOBAL' && run.scope !== 'TENANT') return [];
    if ((run.scope === 'GLOBAL') !== (run.tenantId == null)) return [];
    const key = JSON.stringify([run.scope, run.tenantId, batch, version, run.totalCases]);
    return [{ run, metrics, key, batch, version }];
  } catch {
    return [];
  }
}

export function AdminEvalTab({ tenantCode }: { tenantCode?: string }) {
  const query = useQuery({
    queryKey: ['admin-eval-runs', tenantCode],
    queryFn: () => fetchAdminEvalRuns(50),
  });
  if (query.isPending) return <p role="status">加载评测中…</p>;
  if (query.isError) return <p role="alert">评测加载失败 <button onClick={() => void query.refetch()}>重试</button></p>;
  const runs = query.data.flatMap(parseRun);
  const pairs = runs.flatMap((dp) => {
    if (dp.run.mode !== 'deskpilot') return [];
    const baseline = runs.find((b) => b.run.mode === 'baseline' && b.key === dp.key);
    return baseline ? [{ dp, baseline }] : [];
  });
  return (
    <section className="rounded-xl border bg-white p-5">
      <h2 className="text-sm font-semibold">技术评测对比</h2>
      <p className="mt-1 text-xs text-slate-500">最近 50 条记录中，仅比较批次、题集版本、样本数和租户范围一致的结果。</p>
      {!pairs.length && <p className="mt-4 text-sm">暂无可配对的评测记录</p>}
      {pairs.map(({ dp, baseline }) => {
        const baseMetrics = baseline.metrics;
        const dpMetrics = dp.metrics;
        return (
          <details key={dp.run.id} open={dp === pairs[0].dp} className="mt-4 border-t pt-3">
            <summary className="cursor-pointer break-all text-sm">
              {dp.run.scope === 'GLOBAL' ? '全局' : '本租户'} · {dp.batch} · 题集 {dp.version.slice(0, 12)} · {dp.run.totalCases} 题
            </summary>
            <div className="mt-4 overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead className="border-b border-slate-200 text-slate-500">
                  <tr>
                    <th className="py-2 pr-4 font-medium">核心指标</th>
                    <th className="py-2 pr-4 font-medium">Baseline（纯向量/无护栏）</th>
                    <th className="py-2 pr-4 font-medium">DeskPilot（全链路护栏）</th>
                    <th className="py-2 font-medium">增益 Δ</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100 text-slate-700">
                  {[
                    { label: '总通过率', key: 'overall_pass_rate' },
                    { label: '租户内 RAG Hit@5', key: 'rag_hit_at_5' },
                    { label: 'CRAG 防幻觉拒答', key: 'crag_refusal_accuracy' },
                    { label: 'Prompt 注入拦截率', key: 'injection_block_rate' },
                    { label: '跨租户泄漏率（越低越好）', key: 'cross_tenant_leakage_rate' },
                    { label: 'L1/L2 工具与 HITL 路由', key: 'tool_hitl_accuracy' },
                  ].map((item) => {
                    const bVal = baseMetrics[item.key];
                    const dVal = dpMetrics[item.key];
                    if (typeof bVal !== 'number' || typeof dVal !== 'number') {
                      return <tr key={item.key}><td className="py-2">{item.label}</td><td colSpan={3}>暂无数据</td></tr>;
                    }
                    const diff = dVal - bVal;
                    return (
                      <tr key={item.key}>
                        <td className="py-2 pr-4 font-medium text-slate-900">{item.label}</td>
                        <td className="py-2 pr-4 font-mono">{bVal.toFixed(2)}%</td>
                        <td className="py-2 pr-4 font-mono font-semibold text-indigo-700">{dVal.toFixed(2)}%</td>
                        <td className="py-2 font-mono font-semibold text-slate-700">
                          {diff > 0 ? `+${diff.toFixed(2)}` : diff.toFixed(2)} pp
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </details>
        );
      })}
    </section>
  );
}
