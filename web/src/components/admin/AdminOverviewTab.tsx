import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  AlertTriangle,
  Bot,
  CheckCircle2,
  Flame,
  ShieldAlert,
  Sparkles,
  Star,
  Ticket,
} from 'lucide-react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { fetchAdminOperationsReport, type ReportMetric, type OperationsReportResponse } from '../../api/endpoints';
import type { AdminBootstrapResponse, DashboardAnalyticsResponse } from '../../types/api';

const PIE_COLORS = ['#0f172a', '#2563eb', '#10b981', '#f59e0b', '#e11d48', '#8b5cf6'];

interface AdminOverviewTabProps {
  onOpenPending: () => void;
  tenantCode?: string;
  bootstrap: AdminBootstrapResponse;
  analytics: DashboardAnalyticsResponse | undefined;
  isLoading: boolean;
}

function duration(seconds: number | null) {
  if (seconds == null) return '暂无数据';
  const total = Math.round(seconds);
  const days = Math.floor(total / 86400);
  const hours = Math.floor(total / 3600) % 24;
  const minutes = Math.floor(total / 60) % 60;
  return [days && days + ' 天', hours && hours + ' 小时', minutes && minutes + ' 分', (total % 60 || !total) && total % 60 + ' 秒']
    .filter(Boolean).join(' ');
}

function dateBoundary(day: string, nextDay = false) {
  if (!day) return undefined;
  const date = new Date(day + 'T00:00:00');
  if (nextDay) date.setDate(date.getDate() + 1);
  return date.toISOString();
}

function ReportDetails({ report, select }: {
  report: OperationsReportResponse;
  select: (metric?: ReportMetric, page?: number) => void;
}) {
  const metrics: Record<ReportMetric, [string, number]> = {
    created: ['新建', report.totalCreated],
    backlog: ['在途', report.backlogCount],
    pending: ['待回复', report.pendingReplyCount],
    firstResponse: ['首次响应', report.firstResponse.sampleCount],
    firstResolution: ['首次解决', report.firstResolution.sampleCount],
    finalResolution: ['最终解决', report.finalResolution.sampleCount],
    frtPending: ['首响未到期', report.frt.pendingCount],
    ttrPending: ['解决未到期', report.ttr.pendingCount],
    completed: ['完成及归类', report.completedCount],
    frt: ['首响考核', report.frt.eligibleCount],
    ttr: ['解决考核', report.ttr.eligibleCount],
    csat: ['评价', report.csat.sampleCount],
    resolved: ['期内解决', report.reopen.everResolvedCount],
    reopened: ['期内重开', report.reopen.reopenedCount],
  };
  const details = report.details;
  const pages = details ? Math.max(1, Math.ceil(metrics[details.metric][1] / details.size)) : 1;
  const time = (v: string | null) => v ? new Date(v).toLocaleString() : '—';
  const sla = (v: boolean | null) => v == null ? '—' : v ? '达成' : '未达成';
  return (
    <div className="mt-4 space-y-3 text-xs">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium">查看明细</span>
        {(Object.keys(metrics) as ReportMetric[]).map((key) => (
          <button type="button" key={key} aria-pressed={key === details?.metric}
            className="rounded-md border px-2 py-1 hover:bg-slate-100 aria-pressed:bg-slate-900 aria-pressed:text-white"
            onClick={() => select(key)}>{metrics[key][0]} · {metrics[key][1]}</button>
        ))}
        {details && <button type="button" onClick={() => select()}>收起明细</button>}
      </div>
      {details && (
        <div className="overflow-x-auto">
          <table className="w-full whitespace-nowrap text-left">
            <thead className="bg-slate-50 text-slate-600">
              <tr>{['工单 / 当前状态', '建单 / 等待起点', '首响 / 答复方', '首次解决 / 最终解决', '期内首次解决', '其后首次重开', '首响 / 解决 SLA', '归类 / 评分'].map((h) =>
                <th key={h} className="p-2 font-medium">{h}</th>)}</tr>
            </thead>
            <tbody>{details.items.map((item) => (
              <tr key={item.id} className="border-b border-slate-100">
                <td className="p-2">
                  <a className="text-blue-700 hover:underline" target="_blank" rel="noreferrer"
                    href={`/agent?ticketId=${item.id}`}>{item.ticketNo}</a> · {item.status}
                  <div className="max-w-60 truncate" title={item.title}>{item.title}</div>
                </td>
                <td className="p-2">{time(item.createdAt)}
                  {item.waitingSince && <div>从 {time(item.waitingSince)} 等待 {duration(item.waitSeconds)}</div>}
                </td>
                <td className="p-2">{time(item.firstResponseAt)}
                  {item.firstResponseAt && <div>{item.firstResponder === 'AGENT' ? '人工' : item.firstResponder ?? '未知'} · {duration(item.responseSeconds)}</div>}
                </td>
                <td className="p-2">
                  <div>{time(item.firstResolvedAt)} {item.firstResolutionSeconds != null && duration(item.firstResolutionSeconds)}</div>
                  <div>{time(item.finalResolvedAt)} {item.finalResolutionSeconds != null && duration(item.finalResolutionSeconds)}</div>
                </td>
                <td className="p-2">{time(item.resolvedAt)}</td>
                <td className="p-2">{time(item.reopenedAt)}</td>
                <td className="p-2">{sla(item.frtMet)} / {sla(item.ttrMet)}
                  <div className="text-slate-500">首响期限 {time(item.firstResponseDueAt)}</div>
                  <div className="text-slate-500">解决期限 {time(item.resolveDueAt)}</div>
                </td>
                <td className="p-2">{item.category ?? '—'} / {item.csatScore ?? '—'}</td>
              </tr>
            ))}</tbody>
          </table>
          {!details.items.length && <p className="py-3 text-center text-slate-500">暂无匹配工单</p>}
          {(pages > 1 || details.page > 1) && <div className="mt-2 flex justify-end gap-3">
            <button disabled={details.page <= 1} onClick={() => select(details.metric, details.page - 1)}>上一页</button>
            第 {details.page} / {pages} 页
            <button disabled={details.page >= pages} onClick={() => select(details.metric, details.page + 1)}>下一页</button>
          </div>}
        </div>
      )}
    </div>
  );
}

export function AdminOverviewTab({ onOpenPending, tenantCode, bootstrap, analytics, isLoading }: AdminOverviewTabProps) {
  const [reportGroupId, setReportGroupId] = useState<string>('');
  const [reportAssigneeId, setReportAssigneeId] = useState<string>('');

  const [start, setStart] = useState('');
  const [end, setEnd] = useState('');
  const [detail, setDetail] = useState<ReportMetric>();
  const [page, setPage] = useState(1);
  const invalid = !!start && !!end && start > end;
  function select(metric?: ReportMetric, nextPage = 1) {
    setDetail(metric);
    setPage(nextPage);
  }
  const filters = {
    from: dateBoundary(start),
    to: dateBoundary(end, true),
    skillGroupId: reportGroupId ? Number(reportGroupId) : undefined,
    assigneeId: reportAssigneeId ? Number(reportAssigneeId) : undefined,
    detail, page,
  };
  const reportQuery = useQuery({
    queryKey: ['admin-operations-report', tenantCode, filters],
    queryFn: () => fetchAdminOperationsReport(filters),
    enabled: !invalid,
    retry: false,
  });

  const kpis = analytics?.kpis;
  const qaDimData = analytics
    ? [
        { name: '准确性', score: analytics.qaDimensionAverages.accuracy },
        { name: '礼貌度', score: analytics.qaDimensionAverages.politeness },
        { name: '合规性', score: analytics.qaDimensionAverages.compliance },
        { name: '解决度', score: analytics.qaDimensionAverages.resolution },
        { name: '综合均分', score: analytics.qaDimensionAverages.overall },
      ]
    : [];

  return (
    <div className="space-y-6">
      {/* R07: Verifiable Operations Report */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-sm font-semibold text-slate-900">运营报表</h2>
            <p className="mt-0.5 text-[11px] text-slate-500">
              数据截至 {reportQuery.data?.asOf ? new Date(reportQuery.data.asOf).toLocaleString() : '—'}
              {reportQuery.data?.reopen?.definition ? ` · 重开口径 ${reportQuery.data.reopen.definition}` : ''}
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2 text-xs">
            <select
              aria-label="报表技能组筛选"
              value={reportGroupId}
              onChange={(e) => { setReportGroupId(e.target.value); select(); }}
              className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs"
            >
              <option value="">全部技能组</option>
              {bootstrap.skillGroups.map((g) => (
                <option key={g.id} value={g.id}>
                  {g.name}
                </option>
              ))}
            </select>
            <select
              aria-label="报表处理人筛选"
              value={reportAssigneeId}
              onChange={(e) => { setReportAssigneeId(e.target.value); select(); }}
              className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs"
            >
              <option value="">全部处理人</option>
              {bootstrap.staffMembers.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.displayName} ({s.role})
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="mt-3 flex flex-wrap items-center gap-3 text-xs">
          <label>开始日期 <input type="date" className="rounded-lg border p-1" value={start}
            onChange={(e) => { setStart(e.target.value); select(); }} /></label>
          <label>结束日期 <input type="date" className="rounded-lg border p-1" value={end}
            onChange={(e) => { setEnd(e.target.value); select(); }} /></label>
          <button className="text-blue-700" onClick={() => {
            setStart(''); setEnd(''); setReportGroupId(''); setReportAssigneeId(''); select();
          }}>重置报表筛选</button>
        </div>
        <p className="mt-2 text-xs leading-5 text-slate-500">
          本报表按本地时间（{Intl.DateTimeFormat().resolvedOptions().timeZone}）包含首尾两日，事件截止到结束日末或查询时刻，以较早者为准。
          除重开率外，均展示期内建单的当前情况。技能组和处理人按当前归属筛选。
        </p>
        {invalid && <p role="alert">开始日期不能晚于结束日期</p>}
        {reportQuery.isLoading && <p role="status">正在加载报表…</p>}
        {reportQuery.isError && <p role="alert">报表加载失败，请重试。<button onClick={() => void reportQuery.refetch()}>重试</button></p>}
        {reportQuery.data?.frt && !reportQuery.data.firstResolution && (
          <p role="alert">报表服务版本较旧，请更新服务后刷新页面。</p>
        )}
        {reportQuery.data?.firstResolution && reportQuery.data?.frt && reportQuery.data?.ttr && reportQuery.data?.reopen && reportQuery.data?.csat && (
          <>
            <div className="mt-4 grid grid-cols-2 gap-3 lg:grid-cols-6">
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">新建 / 在途 / 已完成</div>
                <div className="mt-1 text-base font-bold text-slate-900">
                  {reportQuery.data.totalCreated} / {reportQuery.data.backlogCount} / {reportQuery.data.completedCount}
                </div>
              </div>
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">首响达标率 (FRT)</div>
                <div className="mt-1 text-base font-bold text-emerald-700">
                  {reportQuery.data.frt.rate !== null ? `${reportQuery.data.frt.rate.toFixed(2)}%` : '暂无数据'}
                </div>
                <div className="text-[11px] text-slate-500">
                  {reportQuery.data.frt.metCount} / {reportQuery.data.frt.eligibleCount}
                </div>
              </div>
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">解决达标率 (TTR)</div>
                <div className="mt-1 text-base font-bold text-blue-700">
                  {reportQuery.data.ttr.rate !== null ? `${reportQuery.data.ttr.rate.toFixed(2)}%` : '暂无数据'}
                </div>
                <div className="text-[11px] text-slate-500">
                  {reportQuery.data.ttr.metCount} / {reportQuery.data.ttr.eligibleCount}
                </div>
              </div>
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">工单重开率</div>
                <div className="mt-1 text-base font-bold text-amber-700">
                  {reportQuery.data.reopen.rate !== null ? `${reportQuery.data.reopen.rate.toFixed(2)}%` : '暂无数据'}
                </div>
                <div className="text-[11px] text-slate-500">
                  {reportQuery.data.reopen.reopenedCount} / {reportQuery.data.reopen.everResolvedCount}（曾解决）
                </div>
              </div>
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">解决归类（纯AI/辅助/人工）</div>
                <div className="mt-1 text-sm font-semibold text-slate-800">
                  {reportQuery.data.resolutionBreakdown.pureAiCount} / {reportQuery.data.resolutionBreakdown.aiAssistedCount} /{' '}
                  {reportQuery.data.resolutionBreakdown.pureHumanCount}
                </div>
                <div className="text-[11px] text-slate-500">
                  未知 {reportQuery.data.resolutionBreakdown.unknownCount}
                </div>
              </div>
              <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                <div className="text-[11px] text-slate-500">满意度均值 (CSAT)</div>
                <div className="mt-1 text-base font-bold text-indigo-700">
                  {reportQuery.data.csat.averageScore !== null ? reportQuery.data.csat.averageScore.toFixed(2) : '暂无数据'}
                </div>
                <div className="text-[11px] text-slate-500">样本 {reportQuery.data.csat.sampleCount} 单</div>
              </div>
            </div>
            <div className="mt-3 grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
              <div className="rounded-lg border p-3">
                <p className="text-xs text-slate-500">待回复 · {reportQuery.data.pendingReplyCount} 单</p>
                <p className="my-1 text-base font-bold">{reportQuery.data.longestWaitSeconds == null ? '暂无等待' : `最长等待 ${duration(reportQuery.data.longestWaitSeconds)}`}</p>
                <p className="text-xs text-slate-500">从连续追问的第一条算起，含未分配</p>
              </div>
              {([
                ['平均首次响应', reportQuery.data.firstResponse,
                  `人工 ${reportQuery.data.humanFirstCount} · AI ${reportQuery.data.aiFirstCount} · 未知 ${reportQuery.data.firstResponse.sampleCount - reportQuery.data.humanFirstCount - reportQuery.data.aiFirstCount}`],
                ['平均首次解决', reportQuery.data.firstResolution, '按首次解决事件，含已重开'],
                ['平均最终解决', reportQuery.data.finalResolution, '仅当前完成单，含重开耗时'],
              ] as const).map(([label, stat, note]) => (
                <div key={label} className="rounded-lg border p-3">
                  <p className="text-xs text-slate-500">{label} · {stat.sampleCount} 单</p>
                  <p className="my-1 text-base font-bold">{duration(stat.averageSeconds)}</p>
                  <p className="text-xs text-slate-500">{note}</p>
                </div>
              ))}
            </div>
            <p className="mt-3 text-xs leading-5 text-slate-500">
              时长从建单算起，缺少时间的工单不参与平均。首响仅计公开答复。SLA 统计已响应、已解决或已到期的对应目标。
              纯 AI 需有 AI 公开答复和解决事件，出现人工接管或人工处理则计入辅助。历史证据不足归为未知。
            </p>
            <ReportDetails report={reportQuery.data} select={select} />
          </>
        )}
      </section>

      <h2 className="text-sm font-semibold text-slate-900">
        本租户概览 <span className="text-xs font-normal text-slate-500">以下数据不受上方报表筛选影响</span>
      </h2>
      {/* KPI Cards */}
      <section className="grid grid-cols-2 gap-4 sm:grid-cols-3 lg:grid-cols-6">
        {[
          {
            label: '工单总量 / 在途',
            value: kpis ? `${kpis.totalTickets} / ${kpis.openTickets}` : String(bootstrap.overview.ticketCount),
            icon: Ticket,
            accent: 'text-slate-900',
          },
          {
            label: 'AI 自治解决率',
            value: kpis?.aiAutoResolutionRate != null ? `${kpis.aiAutoResolutionRate.toFixed(1)}%` : '暂无数据',
            sub: kpis ? `AI 闭环 ${kpis.aiAutoResolvedCount} 单` : undefined,
            icon: Bot,
            accent: 'text-indigo-600',
          },
          {
            label: 'SLA 目标达成率',
            value: kpis?.slaComplianceRate != null ? `${kpis.slaComplianceRate.toFixed(1)}%` : '暂无数据',
            sub: kpis ? `首响与解决 ${kpis.slaMetCount} / ${kpis.slaEligibleCount} 项` : undefined,
            icon: CheckCircle2,
            accent: 'text-emerald-600',
          },
          {
            label: 'AI 质检均分',
            value: kpis?.qaAuditedCount ? `${kpis.avgQaScore.toFixed(1)}` : '暂无数据',
            sub: kpis ? `已质检 ${kpis.qaAuditedCount} 单` : undefined,
            icon: Star,
            accent: 'text-amber-600',
          },
          {
            label: '质检红牌预警',
            value: kpis ? String(kpis.redFlagCount) : '0',
            sub: kpis ? (
              <button type="button" onClick={onOpenPending} className="text-blue-700 hover:underline">
                待审批工具 {kpis.pendingApprovalCount}
              </button>
            ) : undefined,
            icon: ShieldAlert,
            accent: (kpis?.redFlagCount ?? 0) > 0 ? 'text-rose-600' : 'text-slate-900',
          },
          {
            label: '待审 FAQ / 自生长',
            value: kpis ? `${kpis.pendingFaqDraftCount} / ${kpis.minedKbDocCount}` : '0 / 0',
            sub: `知识库已发 ${bootstrap.overview.publishedKbCount} 篇`,
            icon: Sparkles,
            accent: 'text-blue-600',
          },
        ].map((card) => {
          const Icon = card.icon;
          return (
            <div key={card.label} className="rounded-xl border border-slate-200 bg-white p-4 shadow-sm">
              <div className="flex items-center justify-between text-xs text-slate-500">
                <span>{card.label}</span>
                <Icon className="h-4 w-4 text-slate-400" />
              </div>
              <div className={`mt-2 text-2xl font-bold ${card.accent}`}>{card.value}</div>
              {card.sub && <div className="mt-1 text-[11px] text-slate-400">{card.sub}</div>}
            </div>
          );
        })}
      </section>

      {isLoading || !analytics ? (
        <div className="rounded-xl border border-slate-200 bg-white p-8 text-center text-sm text-slate-500">
          正在聚合本租户实时运营指标...
        </div>
      ) : (
        <>
          {/* Charts Row */}
          <section className="grid gap-6 lg:grid-cols-3">
            {/* Tickets by Category */}
            <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-semibold text-slate-900">工单分类分布</h2>
                <span className="text-xs text-slate-400">按业务域</span>
              </div>
              <div className="mt-4 h-60 w-full">
                <ResponsiveContainer width="100%" height="100%" minWidth={220} minHeight={200}>
                  <BarChart data={analytics.ticketsByCategory} margin={{ top: 8, right: 12, left: -18, bottom: 8 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                    <XAxis dataKey="category" tick={{ fontSize: 10 }} interval={0} angle={-15} textAnchor="end" height={48} />
                    <YAxis allowDecimals={false} tick={{ fontSize: 11 }} />
                    <Tooltip />
                    <Bar dataKey="count" name="工单数" fill="#0f172a" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>

            {/* Tickets by Status */}
            <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-semibold text-slate-900">工单状态分布</h2>
                <span className="text-xs text-slate-400">实时占比</span>
              </div>
              <div className="mt-4 h-60 w-full">
                <ResponsiveContainer width="100%" height="100%" minWidth={220} minHeight={200}>
                  <PieChart>
                    <Pie
                      data={analytics.ticketsByStatus}
                      dataKey="count"
                      nameKey="status"
                      cx="50%"
                      cy="50%"
                      innerRadius={45}
                      outerRadius={78}
                      paddingAngle={3}
                    >
                      {analytics.ticketsByStatus.map((entry, idx) => (
                        <Cell key={entry.status} fill={PIE_COLORS[idx % PIE_COLORS.length]} />
                      ))}
                    </Pie>
                    <Tooltip />
                  </PieChart>
                </ResponsiveContainer>
              </div>
              <div className="mt-2 flex flex-wrap gap-2">
                {analytics.ticketsByStatus.map((item, idx) => (
                  <span
                    key={item.status}
                    className="inline-flex items-center gap-1.5 rounded bg-slate-50 px-2 py-0.5 text-[11px] text-slate-700"
                  >
                    <span
                      className="h-2 w-2 rounded-full"
                      style={{ backgroundColor: PIE_COLORS[idx % PIE_COLORS.length] }}
                    />
                    <span className="font-mono">{item.status}</span>: <strong>{item.count}</strong>
                  </span>
                ))}
              </div>
            </div>

            {/* QA 4-Dimension Score Comparison */}
            <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-semibold text-slate-900">AI 质检 4 维得分对比</h2>
                <span className="text-xs text-slate-400">0 ~ 100 分</span>
              </div>
              <div className="mt-4 h-60 w-full">
                <ResponsiveContainer width="100%" height="100%" minWidth={220} minHeight={200}>
                  <BarChart data={qaDimData} margin={{ top: 8, right: 12, left: -18, bottom: 8 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                    <XAxis dataKey="name" tick={{ fontSize: 11 }} />
                    <YAxis domain={[0, 100]} tick={{ fontSize: 11 }} />
                    <Tooltip />
                    <Bar dataKey="score" name="平均得分" fill="#2563eb" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          </section>

          {/* Agent Leaderboard & KB Sources */}
          <section className="grid gap-6 lg:grid-cols-3">
            <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm lg:col-span-2">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-semibold text-slate-900">坐席效能与质检排行榜</h2>
                <span className="text-xs text-slate-400">按已解决工单排序</span>
              </div>
              <div className="mt-4 overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead className="border-b border-slate-200 text-slate-500">
                    <tr>
                      <th className="py-2 pr-4 font-medium">坐席姓名</th>
                      <th className="py-2 pr-4 font-medium">角色</th>
                      <th className="py-2 pr-4 font-medium">受理总量</th>
                      <th className="py-2 pr-4 font-medium">已解决/关单</th>
                      <th className="py-2 pr-4 font-medium">平均 CSAT</th>
                      <th className="py-2 font-medium">AI 质检均分</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100 text-slate-700">
                    {analytics.agentLeaderboard.map((row) => (
                      <tr key={row.userId}>
                        <td className="py-2.5 pr-4 font-medium text-slate-900">{row.displayName}</td>
                        <td className="py-2.5 pr-4 font-mono">{row.role}</td>
                        <td className="py-2.5 pr-4">{row.handledCount}</td>
                        <td className="py-2.5 pr-4 font-semibold text-emerald-700">{row.resolvedCount}</td>
                        <td className="py-2.5 pr-4">{row.avgCsat > 0 ? `${row.avgCsat.toFixed(2)} ★` : '--'}</td>
                        <td className="py-2.5">{row.avgQaScore > 0 ? row.avgQaScore.toFixed(1) : '--'}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
              <h2 className="text-sm font-semibold text-slate-900">知识库来源构成</h2>
              <div className="mt-4 space-y-3">
                {analytics.kbSourceStats.length === 0 ? (
                  <p className="text-xs text-slate-400">暂无已发布知识文档</p>
                ) : (
                  analytics.kbSourceStats.map((stat) => (
                    <div
                      key={stat.sourceType}
                      className="flex items-center justify-between rounded-lg border border-slate-100 bg-slate-50 px-3 py-2.5 text-xs"
                    >
                      <span className="inline-flex items-center gap-1.5 font-medium text-slate-700">
                        {stat.sourceType === 'FAQ_MINED' ? (
                          <Sparkles className="h-3.5 w-3.5 text-indigo-600" />
                        ) : (
                          <AlertTriangle className="h-3.5 w-3.5 text-slate-400" />
                        )}
                        {stat.sourceType === 'FAQ_MINED' ? 'AI 自生长 FAQ (FAQ_MINED)' : '人工维护 (MANUAL)'}
                      </span>
                      <span className="rounded-full bg-slate-900 px-2.5 py-0.5 font-semibold text-white">
                        {stat.count}
                      </span>
                    </div>
                  ))
                )}
              </div>
              <div className="mt-5 border-t border-slate-100 pt-4">
                <div className="flex items-center gap-1.5 text-xs text-slate-500">
                  <Flame className="h-3.5 w-3.5 text-amber-500" />
                  客户平均满意度 (CSAT)：
                  <strong className="text-slate-900">
                    {analytics.kpis.avgCsat > 0 ? `${analytics.kpis.avgCsat.toFixed(2)} / 5.0` : '暂无评价'}
                  </strong>
                </div>
              </div>
            </div>
          </section>
        </>
      )}

      {/* Tenant Baseline Snapshot: KB Categories, SLA Policies & Staff */}
      <section className="grid gap-6 lg:grid-cols-3">
        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          <h2 className="text-sm font-semibold text-slate-900">知识库分类分布</h2>
          <div className="mt-3 space-y-2">
            {bootstrap.overview.kbCategoryStats.length === 0 ? (
              <p className="text-xs text-slate-400">暂无已发布知识库分类</p>
            ) : (
              bootstrap.overview.kbCategoryStats.map((stat) => (
                <div key={stat.category} className="flex items-center justify-between text-xs">
                  <span className="font-mono text-slate-700">{stat.category}</span>
                  <span className="font-semibold text-slate-900">{stat.docCount} 篇</span>
                </div>
              ))
            )}
          </div>
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          <h2 className="text-sm font-semibold text-slate-900">SLA 策略摘要</h2>
          <div className="mt-3 space-y-2">
            {bootstrap.slaPolicies.map((sla) => (
              <div key={sla.id} className="flex items-center justify-between text-xs">
                <span className="text-slate-700">
                  <strong className="mr-1.5 font-mono text-slate-900">{sla.priority}</strong>
                  {sla.name}
                </span>
                <span className="font-mono text-slate-500">
                  {sla.firstResponseMinutes}m / {sla.resolveMinutes}m
                </span>
              </div>
            ))}
          </div>
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          <h2 className="text-sm font-semibold text-slate-900">本租户在线团队</h2>
          <div className="mt-3 space-y-2">
            {bootstrap.staffMembers.map((m) => (
              <div key={m.id} className="flex items-center justify-between text-xs">
                <span className="font-medium text-slate-900">{m.displayName}</span>
                <span className="font-mono text-slate-500">
                  {m.role} · {m.agentStatus}
                </span>
              </div>
            ))}
          </div>
        </div>
      </section>
    </div>
  );
}
