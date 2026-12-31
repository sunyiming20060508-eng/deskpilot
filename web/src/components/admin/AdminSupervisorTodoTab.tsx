import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { CheckCircle2, ClipboardCheck, ExternalLink, RefreshCw, XCircle } from 'lucide-react';
import { Link } from 'react-router-dom';
import {
  approveAgentApproval,
  fetchAdminUnauditedTickets,
  fetchAgentApprovalsPage,
  rejectAgentApproval,
  retryResumeAgentApproval,
  triggerAdminTicketQa,
} from '../../api/endpoints';

const PAGE_SIZE = 10;

function QueuePager({ label, page, total, onPage }: {
  label: string;
  page: number;
  total?: number;
  onPage: (page: number) => void;
}) {
  const pages = Math.max(1, Math.ceil((total ?? 0) / PAGE_SIZE));
  useEffect(() => {
    if (total !== undefined && page > pages) onPage(pages);
  }, [page, pages, total, onPage]);

  if (pages <= 1) return null;
  return (
    <nav aria-label={label + '分页'} className="mt-3 flex items-center justify-end gap-2 text-xs">
      <span>第 {page} / {pages} 页</span>
      <button type="button" aria-label={label + '上一页'} disabled={page <= 1}
        onClick={() => onPage(page - 1)} className="rounded border px-2 py-1 disabled:opacity-40">
        上一页
      </button>
      <button type="button" aria-label={label + '下一页'} disabled={page >= pages}
        onClick={() => onPage(page + 1)} className="rounded border px-2 py-1 disabled:opacity-40">
        下一页
      </button>
    </nav>
  );
}

interface AdminSupervisorTodoTabProps {
  tenantCode?: string;
}

export function AdminSupervisorTodoTab({ tenantCode }: AdminSupervisorTodoTabProps) {
  const queryClient = useQueryClient();
  const [approvalStatus, setApprovalStatus] = useState('PENDING');
  const [approvalPage, setApprovalPage] = useState(1);
  const [unauditedPage, setUnauditedPage] = useState(1);
  const [triggerResults, setTriggerResults] = useState<Record<number, { triggered: boolean; message: string }>>({});
  const [actionNotice, setActionNotice] = useState<string | null>(null);

  const approvalsQuery = useQuery({
    queryKey: ['supervisor-approvals-page', tenantCode, approvalStatus, approvalPage],
    queryFn: () => fetchAgentApprovalsPage({ status: approvalStatus, page: approvalPage, size: PAGE_SIZE }),
  });

  const unauditedQuery = useQuery({
    queryKey: ['supervisor-unaudited-qa', tenantCode, unauditedPage],
    refetchInterval: (q) => q.state.data?.items.some((t) => t.qaStatus === 'RUNNING') ? 3000 : false,
    queryFn: () => fetchAdminUnauditedTickets({ page: unauditedPage, size: PAGE_SIZE }),
  });

  const decision = useMutation({
    mutationFn: ({ id, action }: { id: number; action: 'approve' | 'reject' | 'retry' }) => {
      if (action === 'retry') return retryResumeAgentApproval(id);
      return action === 'approve' ? approveAgentApproval(id, '主管待办通过') : rejectAgentApproval(id, '主管待办驳回');
    },
    onMutate: () => setActionNotice(null),
    onSuccess: (res, { id }) => setActionNotice(`审批 #${id} · ${res.resumeMessage}`),
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: ['supervisor-approvals-page', tenantCode] });
      void queryClient.invalidateQueries({ queryKey: ['admin-analytics', tenantCode] });
      void queryClient.invalidateQueries({ queryKey: ['agent-approvals', tenantCode] });
    },
  });

  const triggerQaMut = useMutation({
    mutationFn: (ticketId: number) => triggerAdminTicketQa(ticketId),
    onSuccess: (res, ticketId) => {
      setTriggerResults((prev) => ({ ...prev, [ticketId]: res }));
      if (res.triggered) {
        void queryClient.invalidateQueries({ queryKey: ['admin-qa-audits', tenantCode] });
        void queryClient.invalidateQueries({ queryKey: ['admin-analytics', tenantCode] });
      }
    },
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: ['supervisor-unaudited-qa', tenantCode] });
    },
    onError: (err, ticketId) => {
      setTriggerResults((prev) => ({
        ...prev,
        [ticketId]: { triggered: false, message: err instanceof Error ? err.message : '触发失败' },
      }));
    },
  });

  const approvals = approvalsQuery.data?.items ?? [];
  const unaudited = unauditedQuery.data?.items ?? [];

  return (
    <div className="space-y-6">
      {decision.isError && <p role="alert" className="text-sm text-rose-700">{decision.error.message}</p>}
      {actionNotice && (
        <div className="rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2 text-xs text-emerald-800">
          {actionNotice}
        </div>
      )}

      {/* 1. Supervisor Approval Queue (D06 / R06c) */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <ClipboardCheck className="h-4 w-4 text-amber-600" />
            <h2 className="text-sm font-semibold text-slate-900">
              主管审批待办队列（待批 {approvalsQuery.data?.pendingCount ?? 0}）
            </h2>
          </div>
          <div className="flex items-center gap-2">
            <select
              aria-label="审批状态筛选"
              value={approvalStatus}
              onChange={(e) => {
                setApprovalStatus(e.target.value);
                setApprovalPage(1);
              }}
              className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs"
            >
              <option value="PENDING">待审批（按等待最久排序）</option>
              <option value="APPROVED">等待执行</option>
              <option value="NOTIFY_PENDING">结果待通知</option>
              <option value="COMPLETED">已完成</option>
              <option value="REJECTED">已驳回</option>
            </select>
          </div>
        </div>

        <div className="mt-4 space-y-2">
          {approvalsQuery.isError ? <p role="alert">{approvalsQuery.error.message}</p>
            : approvalsQuery.isPending ? <p>加载审批中…</p> : approvals.length === 0 ? (
            <p className="py-6 text-center text-xs text-slate-400">当前筛选下暂无审批项</p>
          ) : (
            approvals.map((item) => (
              <div
                key={item.id}
                className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-slate-200 p-3 text-xs"
              >
                <div className="space-y-1">
                  <div className="flex items-center gap-2">
                    <span className="font-mono font-semibold text-slate-900">
                      #{item.id} · {item.toolName}
                    </span>
                    <span className="rounded bg-amber-50 px-1.5 py-0.5 text-[11px] font-medium text-amber-800">
                      {item.status}
                    </span>
                    <Link
                      to={`/agent?ticketId=${item.ticketId}`}
                      className="inline-flex items-center gap-0.5 text-blue-600 hover:underline"
                    >
                      工单 #{item.ticketId}
                      <ExternalLink className="h-3 w-3" />
                    </Link>
                  </div>
                  <div className="text-slate-500">{item.ticketTitle} · {new Date(item.createdAt).toLocaleString('zh-CN')}</div>
                  {approvalStatus === 'NOTIFY_PENDING' && <p className="text-amber-700">未找到对应通知记录，请先核对工单消息。</p>}
                  <div className="font-mono text-[11px] text-slate-500">参数：{item.argsJson}</div>
                </div>
                {item.status === 'APPROVED' && (
                  <button type="button" disabled={decision.isPending} className="text-blue-700 disabled:opacity-50"
                    onClick={() => decision.mutate({ id: item.id, action: 'retry' })}>重试执行</button>
                )}
                {item.status === 'PENDING' && (
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      disabled={decision.isPending}
                      onClick={() => decision.mutate({ id: item.id, action: 'approve' })}
                      className="inline-flex items-center gap-1 rounded-md bg-emerald-600 px-2.5 py-1 text-xs font-medium text-white hover:bg-emerald-700"
                    >
                      <CheckCircle2 className="h-3.5 w-3.5" />
                      通过
                    </button>
                    <button
                      type="button"
                      disabled={decision.isPending}
                      onClick={() => decision.mutate({ id: item.id, action: 'reject' })}
                      className="inline-flex items-center gap-1 rounded-md border border-rose-300 bg-rose-50 px-2.5 py-1 text-xs font-medium text-rose-700 hover:bg-rose-100"
                    >
                      <XCircle className="h-3.5 w-3.5" />
                      驳回
                    </button>
                  </div>
                )}
              </div>
            ))
          )}
        </div>
        <QueuePager label="审批" page={approvalPage} total={approvalsQuery.data?.total} onPage={setApprovalPage} />
      </section>

      {/* 2. Unaudited Closed Tickets QA Retrigger (D06 / R06c) */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold text-slate-900">
            未质检已关闭工单补跑（共 {unauditedQuery.data?.total ?? 0} 单）
          </h2>
          <button
            type="button"
            onClick={() => void unauditedQuery.refetch()}
            className="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1 text-xs text-slate-600 hover:bg-slate-50"
          >
            <RefreshCw className="h-3 w-3" />
            刷新列表
          </button>
        </div>

        <div className="mt-4 space-y-2">
          {triggerQaMut.data?.triggered && !unaudited.some((t) => t.ticketId === triggerQaMut.variables) && (
            <p role="status" className="text-xs text-emerald-700">
              工单 #{triggerQaMut.variables} 已触发质检：{triggerQaMut.data.message}
            </p>
          )}
          {unauditedQuery.isError ? <p role="alert">{unauditedQuery.error.message}</p>
            : unauditedQuery.isPending ? <p>加载质检中…</p> : unaudited.length === 0 ? (
            <p className="py-6 text-center text-xs text-slate-400">暂无未质检的已关闭工单</p>
          ) : (
            unaudited.map((t) => {
              const res = triggerResults[t.ticketId];
              return (
                <div
                  key={t.ticketId}
                  className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-slate-200 p-3 text-xs"
                >
                  <div>
                    <div className="font-medium text-slate-900">
                      <span className="font-mono text-slate-600">{t.ticketNo}</span> · {t.title}
                    </div>
                    <p className="mt-1 text-slate-500">
                      {t.qaStatus === 'RUNNING' ? '运行中' : t.qaStatus === 'FAILED' ? '上次失败' : '未运行'}
                      {t.attemptCount > 0 && ` · 共尝试 ${t.attemptCount} 次`}
                    </p>
                    {res && (
                      <div
                        className={`mt-1 text-[11px] ${
                          res.triggered ? 'text-emerald-700' : 'text-amber-700'
                        }`}
                      >
                        {res.triggered ? '已触发质检：' : '未触发质检：'}
                        {res.message}
                      </div>
                    )}
                  </div>
                  <div className="flex items-center gap-2">
                    <Link
                      to={`/agent?ticketId=${t.ticketId}`}
                      className="text-blue-600 hover:underline"
                    >
                      查看工单
                    </Link>
                    <button
                      type="button"
                      disabled={triggerQaMut.isPending || t.qaStatus === 'RUNNING'}
                      onClick={() => triggerQaMut.mutate(t.ticketId)}
                      className="rounded-md bg-slate-900 px-2.5 py-1 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
                    >
                      补跑质检
                    </button>
                  </div>
                </div>
              );
            })
          )}
        </div>
        <QueuePager label="质检" page={unauditedPage} total={unauditedQuery.data?.total} onPage={setUnauditedPage} />
      </section>
    </div>
  );
}
