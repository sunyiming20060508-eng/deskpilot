import { useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import {
  BarChart3,
  FlaskConical,
  BookOpen,
  ClipboardCheck,
  Loader2,
  Settings2,
  ShieldAlert,
  ShieldCheck,
  Users,
} from 'lucide-react';
import { fetchAdminAnalyticsDashboard, fetchAdminBootstrap } from '../api/endpoints';
import { AppShellHeader } from '../components/AppShellHeader';
import { AdminKbGrowthTab } from '../components/admin/AdminKbGrowthTab';
import { AdminOrgAndCatalogTab } from '../components/admin/AdminOrgAndCatalogTab';
import { AdminEvalTab } from '../components/admin/AdminEvalTab';
import { AdminOverviewTab } from '../components/admin/AdminOverviewTab';
import { AdminPolicyTab } from '../components/admin/AdminPolicyTab';
import { AdminQaAuditTab } from '../components/admin/AdminQaAuditTab';
import { AdminSupervisorTodoTab } from '../components/admin/AdminSupervisorTodoTab';
import { useAuthStore } from '../store/authStore';

type AdminTab = 'overview' | 'org' | 'todo' | 'kb' | 'qa' | 'policy' | 'eval';

export function AdminPage() {
  const user = useAuthStore((s) => s.user);
  const location = useLocation();
  const [activeTab, setActiveTab] = useState<AdminTab>(location.state?.tab === 'org' ? 'org' : 'overview');

  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ['admin-bootstrap', user?.tenantCode],
    queryFn: fetchAdminBootstrap,
  });

  const analyticsQuery = useQuery({
    queryKey: ['admin-analytics', user?.tenantCode],
    queryFn: fetchAdminAnalyticsDashboard,
    enabled: Boolean(data),
  });

  const pendingFaqCount = analyticsQuery.data?.kpis.pendingFaqDraftCount ?? 0;
  const redFlagCount = analyticsQuery.data?.kpis.redFlagCount ?? 0;

  return (
    <div className="min-h-screen bg-slate-50">
      <AppShellHeader />

      <main className="mx-auto max-w-[1440px] space-y-6 px-4 py-6 sm:px-6">
        {isLoading ? (
          <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-20 text-sm text-slate-500">
            <Loader2 className="mr-2 h-4 w-4 animate-spin" />
            正在加载运营治理后台数据...
          </div>
        ) : isError || !data ? (
          <div className="rounded-xl border border-red-200 bg-red-50 p-8 text-center text-sm text-red-700">
            <p>加载治理后台失败：{error instanceof Error ? error.message : '未知错误'}</p>
            <button
              type="button"
              onClick={() => void refetch()}
              className="mt-3 rounded-md bg-red-700 px-3 py-1.5 text-xs font-medium text-white"
            >
              重试
            </button>
          </div>
        ) : (
          <>
            {/* Header */}
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h1 className="text-xl font-semibold text-slate-900">
                  {data.overview.tenantName} · 运营与治理后台
                </h1>
                <p className="mt-1 text-sm text-slate-500">
                  租户编码{' '}
                  <code className="rounded bg-slate-200/70 px-1.5 py-0.5 font-mono text-xs text-slate-800">
                    {data.overview.tenantCode}
                  </code>{' '}
                  · 行业域：{data.overview.industry}
                </p>
              </div>
              <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-3 py-1 text-xs font-medium text-emerald-700">
                <ShieldCheck className="h-3.5 w-3.5" />
                租户隔离上下文已激活
              </span>
            </div>

            {/* Navigation Tabs */}
            <div className="flex flex-wrap gap-2 border-b border-slate-200 pb-3">
              {[
                { key: 'overview' as AdminTab, label: '运营总览与报表', icon: BarChart3, badge: 0 },
                { key: 'org' as AdminTab, label: '团队与目录配置', icon: Users, badge: 0 },
                { key: 'todo' as AdminTab, label: '主管待办', icon: ClipboardCheck, badge: 0 },
                { key: 'kb' as AdminTab, label: '知识库与 FAQ 审批', icon: BookOpen, badge: pendingFaqCount },
                { key: 'qa' as AdminTab, label: 'AI 质检与红牌预警', icon: ShieldAlert, badge: redFlagCount },
                { key: 'eval' as AdminTab, label: '技术评测', icon: FlaskConical, badge: 0 },
                { key: 'policy' as AdminTab, label: 'SLA 与路由配置', icon: Settings2, badge: 0 },
              ].map((tab) => {
                const Icon = tab.icon;
                const active = activeTab === tab.key;
                return (
                  <button
                    key={tab.key}
                    type="button"
                    onClick={() => setActiveTab(tab.key)}
                    className={`inline-flex items-center gap-2 rounded-lg px-4 py-2 text-xs font-medium transition ${
                      active
                        ? 'bg-slate-900 text-white shadow-sm'
                        : 'bg-white text-slate-600 ring-1 ring-slate-200 hover:bg-slate-100'
                    }`}
                  >
                    <Icon className="h-3.5 w-3.5" />
                    <span>{tab.label}</span>
                    {tab.badge > 0 && (
                      <span
                        className={`rounded-full px-1.5 py-0.5 text-[10px] font-bold ${
                          tab.key === 'qa'
                            ? 'bg-rose-500 text-white'
                            : active
                              ? 'bg-amber-400 text-slate-900'
                              : 'bg-amber-100 text-amber-800'
                        }`}
                      >
                        {tab.badge}
                      </span>
                    )}
                  </button>
                );
              })}
            </div>

            {/* Active Tab Body */}
            {activeTab === 'overview' && (
              <AdminOverviewTab
                onOpenPending={() => setActiveTab('todo')}
                tenantCode={user?.tenantCode}
                bootstrap={data}
                analytics={analyticsQuery.data}
                isLoading={analyticsQuery.isLoading}
              />
            )}
            {activeTab === 'eval' && <AdminEvalTab tenantCode={user?.tenantCode} />}
            {activeTab === 'org' && <AdminOrgAndCatalogTab tenantCode={user?.tenantCode} bootstrap={data} />}
            {activeTab === 'todo' && <AdminSupervisorTodoTab tenantCode={user?.tenantCode} />}
            {activeTab === 'kb' && <AdminKbGrowthTab tenantCode={user?.tenantCode} />}
            {activeTab === 'qa' && <AdminQaAuditTab tenantCode={user?.tenantCode} />}
            {activeTab === 'policy' && <AdminPolicyTab tenantCode={user?.tenantCode} bootstrap={data} />}
          </>
        )}
      </main>
    </div>
  );
}
