import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AlertOctagon, CheckCircle2, ChevronLeft, ChevronRight, Loader2, RefreshCw, ShieldAlert } from 'lucide-react';
import { fetchAdminQaAudits, triggerAdminTicketQa } from '../../api/endpoints';

interface AdminQaAuditTabProps {
  tenantCode?: string;
}

function parseSuggestions(json: string): string[] {
  try {
    const parsed = JSON.parse(json);
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

function DimensionBar({ label, score }: { label: string; score: number }) {
  const barColor =
    score >= 85 ? 'bg-emerald-500' : score >= 65 ? 'bg-amber-500' : 'bg-rose-500';
  return (
    <div>
      <div className="flex items-center justify-between text-[11px] text-slate-600">
        <span>{label}</span>
        <span className="font-mono font-semibold text-slate-900">{score}</span>
      </div>
      <div className="mt-1 h-1.5 w-full overflow-hidden rounded-full bg-slate-100">
        <div className={`h-full rounded-full ${barColor}`} style={{ width: `${Math.min(100, Math.max(0, score))}%` }} />
      </div>
    </div>
  );
}

export function AdminQaAuditTab({ tenantCode }: AdminQaAuditTabProps) {
  const queryClient = useQueryClient();
  const [redFlagOnly, setRedFlagOnly] = useState(false);
  const [page, setPage] = useState(1);
  const [notice, setNotice] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const pageSize = 20;

  const auditsQuery = useQuery({
    queryKey: ['admin-qa-audits', tenantCode, redFlagOnly, page],
    queryFn: () => fetchAdminQaAudits({ redFlagOnly, page, size: pageSize }),
  });

  const retriggerMutation = useMutation({
    mutationFn: (ticketId: number) => triggerAdminTicketQa(ticketId),
    onSuccess: (res) => {
      setErrorMsg(res.triggered ? null : res.message || '未触发质检，请稍后重试');
      setNotice(res.triggered ? res.message || '已重新触发 AI 质检' : null);
      void queryClient.invalidateQueries({ queryKey: ['admin-analytics', tenantCode] });
      void queryClient.invalidateQueries({ queryKey: ['admin-qa-audits', tenantCode] });
    },
    onError: (err) => {
      setNotice(null);
      setErrorMsg(err instanceof Error ? err.message : '重新触发 AI 质检失败');
    },
  });

  const summary = auditsQuery.data?.summary;
  const totalPages = Math.max(1, Math.ceil((auditsQuery.data?.total ?? 0) / pageSize));

  return (
    <div className="space-y-6">
      {/* Summary Strip + Filter Toggle */}
      {notice && (
        <div className="rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2 text-xs text-emerald-800">
          {notice}
        </div>
      )}
      {errorMsg && (
        <div className="rounded-lg border border-rose-200 bg-rose-50 px-4 py-2 text-xs text-rose-800" role="alert">
          {errorMsg}
        </div>
      )}
      <section className="flex flex-wrap items-center justify-between gap-4 rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
        <div className="flex flex-wrap items-center gap-6">
          <div>
            <div className="text-xs text-slate-500">已质检工单</div>
            <div className="mt-0.5 text-xl font-bold text-slate-900">{summary?.totalAudited ?? 0}</div>
          </div>
          <div>
            <div className="text-xs text-slate-500">质检综合均分</div>
            <div className="mt-0.5 text-xl font-bold text-blue-600">
              {summary ? summary.avgScore.toFixed(2) : '0.00'}
            </div>
          </div>
          <div>
            <div className="text-xs text-slate-500">红牌预警数</div>
            <div className="mt-0.5 text-xl font-bold text-rose-600">{summary?.redFlagCount ?? 0}</div>
          </div>
        </div>

        <label className="inline-flex cursor-pointer items-center gap-2 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800">
          <input
            type="checkbox"
            checked={redFlagOnly}
            onChange={(e) => {
              setRedFlagOnly(e.target.checked);
              setPage(1);
            }}
            className="h-3.5 w-3.5 rounded border-rose-300 text-rose-600"
          />
          <ShieldAlert className="h-3.5 w-3.5" />
          仅看红牌工单
        </label>
      </section>

      {/* Audit Records */}
      <section className="space-y-3">
        {auditsQuery.isLoading ? (
          <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-12 text-xs text-slate-400">
            <Loader2 className="mr-2 h-4 w-4 animate-spin" />
            正在加载 AI 质检记录...
          </div>
        ) : (auditsQuery.data?.items.length ?? 0) === 0 ? (
          <div className="rounded-xl border border-dashed border-slate-200 bg-white py-12 text-center text-xs text-slate-400">
            {redFlagOnly ? '当前暂无红牌预警工单' : '暂无已质检工单记录（工单关闭后将自动异步触发 AI 质检）'}
          </div>
        ) : (
          auditsQuery.data!.items.map((audit) => {
            const suggestions = parseSuggestions(audit.suggestionsJson);
            return (
              <div
                key={audit.id}
                className={`rounded-xl border bg-white p-5 shadow-sm ${
                  audit.redFlag ? 'border-rose-300 ring-1 ring-rose-100' : 'border-slate-200'
                }`}
              >
                <div className="flex flex-wrap items-start justify-between gap-3">
                  <div>
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-xs font-semibold text-slate-900">{audit.ticketNo}</span>
                      <span className="text-sm font-semibold text-slate-900">{audit.ticketTitle}</span>
                      {audit.redFlag ? (
                        <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2.5 py-0.5 text-[11px] font-semibold text-rose-700">
                          <AlertOctagon className="h-3 w-3" />
                          红牌预警
                        </span>
                      ) : (
                        <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2.5 py-0.5 text-[11px] font-medium text-emerald-700">
                          <CheckCircle2 className="h-3 w-3" />
                          合规通过
                        </span>
                      )}
                    </div>
                    <div className="mt-1 flex flex-wrap gap-3 text-[11px] text-slate-500">
                      <span>分类：{audit.ticketCategory}</span>
                      <span>处理坐席：{audit.assigneeName || 'AI 自动闭环'}</span>
                      <span>CSAT：{audit.csatScore ? `${audit.csatScore} ★` : '未评价'}</span>
                      <span>SLA：{audit.slaBreached ? '已违约' : '达标'}</span>
                    </div>
                  </div>
                  <div className="flex items-center gap-3 text-right">
                    <button
                      type="button"
                      disabled={retriggerMutation.isPending}
                      onClick={() => retriggerMutation.mutate(audit.ticketId)}
                      className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-[11px] font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                    >
                      <RefreshCw className="h-3 w-3" />
                      重新质检
                    </button>
                    <div>
                      <div className="text-[11px] text-slate-400">综合得分</div>
                      <div
                        className={`text-2xl font-bold ${
                          audit.redFlag ? 'text-rose-600' : Number(audit.overallScore) >= 85 ? 'text-emerald-600' : 'text-amber-600'
                        }`}
                      >
                        {Number(audit.overallScore).toFixed(1)}
                      </div>
                    </div>
                  </div>
                </div>

                {audit.redFlag && audit.redFlagReason && (
                  <div className="mt-3 rounded-lg border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs text-rose-800">
                    <strong>红牌告警原因：</strong>
                    {audit.redFlagReason}
                  </div>
                )}

                <div className="mt-4 grid grid-cols-2 gap-4 sm:grid-cols-4">
                  <DimensionBar label="准确性 (35%)" score={audit.accuracyScore} />
                  <DimensionBar label="礼貌度 (20%)" score={audit.politenessScore} />
                  <DimensionBar label="合规性 (25%)" score={audit.complianceScore} />
                  <DimensionBar label="解决度 (20%)" score={audit.resolutionScore} />
                </div>

                {suggestions.length > 0 && (
                  <div className="mt-4 rounded-lg bg-slate-50 p-3 text-xs text-slate-700">
                    <div className="font-medium text-slate-500">AI 改进建议</div>
                    <ul className="mt-1 list-disc space-y-1 pl-4">
                      {suggestions.map((s, i) => (
                        <li key={i}>{s}</li>
                      ))}
                    </ul>
                  </div>
                )}
              </div>
            );
          })
        )}
      </section>

      {totalPages > 1 && (
        <div className="flex items-center justify-between rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-xs text-slate-600">
          <span>
            第 {page} / {totalPages} 页（共 {auditsQuery.data?.total ?? 0} 条）
          </span>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={page <= 1}
              onClick={() => setPage((p) => Math.max(1, p - 1))}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1 hover:bg-slate-50 disabled:opacity-40"
            >
              <ChevronLeft className="h-3.5 w-3.5" />
              上一页
            </button>
            <button
              type="button"
              disabled={page >= totalPages}
              onClick={() => setPage((p) => Math.min(totalPages, p + 1))}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1 hover:bg-slate-50 disabled:opacity-40"
            >
              下一页
              <ChevronRight className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
