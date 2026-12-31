import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Check, Loader2, RefreshCw, ShieldAlert, X } from 'lucide-react';
import {
  approveAgentApproval,
  fetchAgentApprovals,
  rejectAgentApproval,
  retryResumeAgentApproval,
} from '../api/endpoints';
import type { ToolApprovalRequest, UserRole } from '../types/api';

const STATUS_BADGE: Record<string, string> = {
  PENDING: 'bg-amber-100 text-amber-800 border-amber-200',
  APPROVED: 'bg-blue-100 text-blue-800 border-blue-200',
  EXECUTED: 'bg-emerald-100 text-emerald-800 border-emerald-200',
  REJECTED: 'bg-rose-100 text-rose-800 border-rose-200',
  FAILED: 'bg-red-100 text-red-800 border-red-200',
};

const TOOL_LABELS: Record<string, string> = {
  refund_order: '订单退款 (L2)',
  reset_api_key: '重置 API Key (L2)',
  upgrade_api_quota: '扩容 API 配额 (L2)',
};

interface HitlApprovalPanelProps {
  ticketId: number;
  tenantCode?: string;
  userRole?: UserRole;
  onUpdated?: () => void;
}

function parseJsonSafe(raw: string | null): Record<string, unknown> | null {
  if (!raw) return null;
  try {
    return JSON.parse(raw) as Record<string, unknown>;
  } catch {
    return null;
  }
}

export function HitlApprovalPanel({
  ticketId,
  tenantCode,
  userRole,
  onUpdated,
}: HitlApprovalPanelProps) {
  const queryClient = useQueryClient();
  const [comments, setComments] = useState<Record<number, string>>({});
  const [feedback, setFeedback] = useState<string | null>(null);

  const canReview = userRole === 'SUPERVISOR' || userRole === 'ADMIN';

  const { data: approvals = [], isLoading } = useQuery({
    queryKey: ['agent-approvals', tenantCode, ticketId],
    queryFn: () => fetchAgentApprovals({ ticketId }),
    retry: false,
  });

  const refreshAll = () => {
    void queryClient.invalidateQueries({ queryKey: ['agent-approvals', tenantCode, ticketId] });
    onUpdated?.();
  };

  const formatDecisionFeedback = (
    res: { resumeMessage?: string; decisionStatus?: string; workflowResumed?: boolean; customerMessageWritten?: boolean },
    fallback: string,
  ) => {
    const parts: string[] = [res.resumeMessage || fallback];
    if (res.customerMessageWritten !== undefined) {
      parts.push(res.customerMessageWritten ? '客户消息：已写入' : '客户消息：待补发');
    }
    if (res.workflowResumed === false) {
      parts.push('AI 流程：待恢复同步');
    }
    return parts.join(' · ');
  };

  const approveMutation = useMutation({
    mutationFn: ({ id, comment }: { id: number; comment: string }) => approveAgentApproval(id, comment),
    onSuccess: (res) => {
      setFeedback(formatDecisionFeedback(res, '审批已通过'));
      refreshAll();
    },
    onError: (err) => setFeedback(err instanceof Error ? err.message : '批准失败'),
  });

  const rejectMutation = useMutation({
    mutationFn: ({ id, comment }: { id: number; comment: string }) => rejectAgentApproval(id, comment),
    onSuccess: (res) => {
      setFeedback(formatDecisionFeedback(res, '已驳回申请'));
      refreshAll();
    },
    onError: (err) => setFeedback(err instanceof Error ? err.message : '驳回失败'),
  });

  const retryMutation = useMutation({
    mutationFn: (id: number) => retryResumeAgentApproval(id),
    onSuccess: (res) => {
      setFeedback(formatDecisionFeedback(res, '已重试恢复执行'));
      refreshAll();
    },
    onError: (err) => setFeedback(err instanceof Error ? err.message : '重试恢复失败'),
  });

  const busy = approveMutation.isPending || rejectMutation.isPending || retryMutation.isPending;

  return (
    <div className="rounded-xl border border-slate-200 bg-white p-4">
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-slate-600">
          <ShieldAlert className="h-3.5 w-3.5 text-amber-600" />
          HITL 高危工具审批
        </div>
        {approvals.length > 0 && (
          <span className="rounded-full bg-amber-100 px-2 py-0.5 text-[10px] font-semibold text-amber-800">
            {approvals.length}
          </span>
        )}
      </div>

      {feedback && (
        <div className="mt-2 rounded-lg border border-blue-200 bg-blue-50 px-2.5 py-1.5 text-[11px] text-blue-800">
          {feedback}
        </div>
      )}

      {isLoading ? (
        <div className="mt-3 flex items-center gap-1.5 text-xs text-slate-400">
          <Loader2 className="h-3.5 w-3.5 animate-spin" />
          加载审批单...
        </div>
      ) : approvals.length === 0 ? (
        <p className="mt-2.5 text-[11px] text-slate-400">当前工单暂无高危写工具审批单</p>
      ) : (
        <div className="mt-3 space-y-3">
          {approvals.map((item: ToolApprovalRequest) => {
            const args = parseJsonSafe(item.argsJson);
            const execRes = parseJsonSafe(item.executionResultJson);
            const badgeCls = STATUS_BADGE[item.status] ?? 'bg-slate-100 text-slate-700 border-slate-200';
            const commentVal = comments[item.id] ?? '';

            return (
              <div
                key={item.id}
                data-approval-id={item.id}
                className="rounded-lg border border-slate-200 bg-slate-50/80 p-3 text-xs"
              >
                <div className="flex items-center justify-between gap-1.5">
                  <span className="font-semibold text-slate-900">
                    {TOOL_LABELS[item.toolName] ?? item.toolName}
                  </span>
                  <span className={`rounded border px-1.5 py-0.5 font-mono text-[10px] font-semibold ${badgeCls}`}>
                    {item.status}
                  </span>
                </div>

                <div className="mt-1.5 flex flex-wrap gap-1.5 text-[10px] text-slate-500">
                  <span className="rounded bg-rose-50 px-1.5 py-0.5 font-mono text-rose-700">
                    {item.riskLevel}
                  </span>
                  <span className="truncate font-mono" title={item.idempotencyKey}>
                    idem: {item.idempotencyKey}
                  </span>
                </div>

                {args && (
                  <div className="mt-2 space-y-1.5">
                    {typeof args.reason === 'string' && args.reason.trim() && (
                      <div className="rounded border border-amber-200/80 bg-amber-50/60 p-2 text-[11px] text-amber-950">
                        <span className="font-semibold text-amber-800">客户原始诉求：</span>
                        <span className="break-words">{args.reason}</span>
                      </div>
                    )}
                    <dl className="space-y-1 rounded border border-slate-200/80 bg-white p-2 text-[11px]">
                      <div className="text-[10px] font-semibold uppercase tracking-wide text-slate-400">
                        解析参数核对
                      </div>
                      {Object.entries(args)
                        .filter(([k]) => k !== 'reason')
                        .map(([k, v]) => {
                          const displayValue =
                            k === 'amountCents' && typeof v === 'number'
                              ? `${(v / 100).toFixed(2)} 元 (${v} 分)`
                              : String(v);
                          return (
                            <div key={k} className="flex justify-between gap-2">
                              <dt className="font-mono text-slate-500">{k}</dt>
                              <dd className="break-all text-right font-medium text-slate-800">{displayValue}</dd>
                            </div>
                          );
                        })}
                    </dl>
                  </div>
                )}

                {item.reviewerName && (
                  <p className="mt-2 text-[11px] text-slate-600">
                    审批人：<span className="font-medium text-slate-800">{item.reviewerName}</span>
                    {item.reviewComment ? ` · 意见：${item.reviewComment}` : ''}
                  </p>
                )}

                {execRes && (
                  <div className="mt-2 rounded border border-emerald-200 bg-emerald-50/70 p-2 text-[11px] text-emerald-900">
                    <span className="font-semibold">执行结果：</span>
                    <span className="font-mono">{JSON.stringify(execRes)}</span>
                  </div>
                )}

                {item.status === 'PENDING' && (
                  <div className="mt-2.5 border-t border-slate-200 pt-2.5">
                    {canReview ? (
                      <div className="space-y-2">
                        <input
                          type="text"
                          value={commentVal}
                          onChange={(e) =>
                            setComments((prev) => ({ ...prev, [item.id]: e.target.value }))
                          }
                          placeholder="输入审批意见（可选）..."
                          className="w-full rounded-md border border-slate-300 bg-white px-2.5 py-1.5 text-xs outline-none focus:border-slate-900"
                        />
                        <div className="flex items-center gap-1.5">
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => approveMutation.mutate({ id: item.id, comment: commentVal })}
                            className="inline-flex flex-1 items-center justify-center gap-1 rounded-md bg-emerald-600 px-2.5 py-1.5 text-[11px] font-medium text-white hover:bg-emerald-700 disabled:opacity-50"
                          >
                            <Check className="h-3.5 w-3.5" />
                            批准并恢复执行
                          </button>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => rejectMutation.mutate({ id: item.id, comment: commentVal })}
                            className="inline-flex items-center justify-center gap-1 rounded-md border border-rose-300 bg-white px-2.5 py-1.5 text-[11px] font-medium text-rose-700 hover:bg-rose-50 disabled:opacity-50"
                          >
                            <X className="h-3.5 w-3.5" />
                            驳回
                          </button>
                        </div>
                      </div>
                    ) : (
                      <p className="rounded bg-amber-50 px-2 py-1 text-[11px] font-medium text-amber-800">
                        需主管/管理员审批（当前角色为只读权限）
                      </p>
                    )}
                  </div>
                )}

                {item.status === 'APPROVED' && canReview && (
                  <div className="mt-2.5 border-t border-slate-200 pt-2">
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => retryMutation.mutate(item.id)}
                      className="inline-flex w-full items-center justify-center gap-1 rounded-md bg-blue-600 px-2.5 py-1.5 text-[11px] font-medium text-white hover:bg-blue-700 disabled:opacity-50"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      重试恢复执行
                    </button>
                  </div>
                )}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
