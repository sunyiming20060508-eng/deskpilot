import { lazy, Suspense, useEffect, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Building2, KeyRound, Loader2, Shield } from 'lucide-react';
import { fetchActiveTenants, loginWithPassword } from '../api/endpoints';
import { getDefaultRouteForRole, useAuthStore } from '../store/authStore';

const IS_DEMO_BUILD = import.meta.env.VITE_DEMO_MODE === 'true';
const LazyDemoLoginPanel = IS_DEMO_BUILD
  ? lazy(() => import('../components/DemoLoginPanel').then((m) => ({ default: m.DemoLoginPanel })))
  : null;

export function LoginPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const setSession = useAuthStore((s) => s.setSession);

  const [selectedTenant, setSelectedTenant] = useState<string>('');
  const [identifier, setIdentifier] = useState<string>('');
  const [password, setPassword] = useState<string>('');
  const [submitting, setSubmitting] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const {
    data: tenants,
    isLoading: tenantsLoading,
    isError: tenantsError,
    refetch: refetchTenants,
  } = useQuery({
    queryKey: ['public-tenants'],
    queryFn: fetchActiveTenants,
  });

  useEffect(() => {
    if (!tenants) return;
    if (tenants.length === 0) {
      setSelectedTenant('');
      return;
    }
    if (!selectedTenant || !tenants.some((t) => t.tenantCode === selectedTenant)) {
      setSelectedTenant(tenants[0].tenantCode);
    }
  }, [tenants, selectedTenant]);

  const handleSelectTenant = (tenantCode: string) => {
    setSelectedTenant(tenantCode);
    setErrorMsg(null);
  };

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (!selectedTenant) {
      setErrorMsg('请先选择所属企业租户');
      return;
    }
    setErrorMsg(null);
    setSubmitting(true);
    try {
      const res = await loginWithPassword({
        tenantCode: selectedTenant,
        identifier: identifier.trim(),
        password,
      });
      queryClient.clear();
      setSession(res.accessToken, res.user);
      navigate(getDefaultRouteForRole(res.user.role), { replace: true });
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : '登录失败，请检查账号密码与租户选择');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="flex min-h-screen bg-slate-50">
      {/* Left Brand Panel */}
      <div className="hidden w-5/12 flex-col justify-between bg-slate-900 p-10 text-white lg:flex">
        <div>
          <h1 className="text-3xl font-bold tracking-tight">DeskPilot</h1>
          <p className="mt-3 text-sm leading-6 text-slate-300">
            企业客户支持与工单协同工作台，为不同企业团队提供独立的数据隔离空间、工单流转与知识库服务。
          </p>
        </div>

        <div className="space-y-2 rounded-xl border border-slate-800 bg-slate-800/40 p-5 text-xs text-slate-300">
          <div className="flex items-center gap-2 font-semibold text-white">
            <Shield className="h-4 w-4 text-emerald-400" />
            企业空间安全提示
          </div>
          <p className="leading-5">
            请使用管理员分配的企业账号登录。不同企业租户的工单、知识库与权限配置相互独立。
          </p>
        </div>
      </div>

      {/* Right Login Card */}
      <div className="flex flex-1 items-center justify-center p-6 sm:p-10">
        <div className="w-full max-w-md space-y-6 rounded-2xl border border-slate-200 bg-white p-7 shadow-sm">
          <div>
            <h2 className="text-xl font-semibold text-slate-900">登录 DeskPilot 工作台</h2>
            <p className="mt-1 text-sm text-slate-500">选择所属企业空间并输入您的账号与密码</p>
          </div>

          {/* Tenant Selector */}
          <div className="space-y-2">
            <label className="text-xs font-medium uppercase tracking-wider text-slate-500">选择企业租户</label>
            {tenantsLoading ? (
              <div className="flex items-center gap-2 rounded-lg border border-slate-200 p-3 text-sm text-slate-500">
                <Loader2 className="h-4 w-4 animate-spin" />
                正在加载企业列表...
              </div>
            ) : tenantsError ? (
              <div className="flex items-center justify-between rounded-lg border border-red-200 bg-red-50 p-3 text-xs text-red-700">
                <span>无法加载企业列表，请检查网络或服务状态</span>
                <button
                  type="button"
                  onClick={() => void refetchTenants()}
                  className="font-medium underline"
                >
                  重试
                </button>
              </div>
            ) : !tenants || tenants.length === 0 ? (
              <div className="space-y-2 rounded-lg border border-amber-200 bg-amber-50 p-3 text-xs text-amber-900">
                <p>当前尚未初始化任何企业租户，请联系运维管理员执行首次初始化命令创建企业与管理员账号。</p>
                <button
                  type="button"
                  onClick={() => void refetchTenants()}
                  className="font-medium underline"
                >
                  刷新列表
                </button>
              </div>
            ) : (
              <div className="grid grid-cols-2 gap-2.5" role="radiogroup" aria-label="租户切换">
                {tenants.map((tenant) => {
                  const active = tenant.tenantCode === selectedTenant;
                  return (
                    <button
                      key={tenant.tenantCode}
                      type="button"
                      data-testid={`tenant-option-${tenant.tenantCode}`}
                      aria-pressed={active}
                      onClick={() => handleSelectTenant(tenant.tenantCode)}
                      className={`rounded-xl border p-3 text-left transition ${
                        active
                          ? 'border-slate-900 bg-slate-900 text-white shadow-sm'
                          : 'border-slate-200 bg-white text-slate-800 hover:border-slate-300 hover:bg-slate-50'
                      }`}
                    >
                      <div className="flex items-center gap-1.5 text-sm font-semibold">
                        <Building2 className="h-4 w-4 shrink-0" />
                        <span className="truncate">{tenant.name}</span>
                      </div>
                      <div className={`mt-1 truncate text-xs ${active ? 'text-slate-300' : 'text-slate-500'}`}>
                        {tenant.industry}
                      </div>
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          {LazyDemoLoginPanel && (
            <Suspense fallback={null}>
              <LazyDemoLoginPanel
                selectedTenant={selectedTenant}
                identifier={identifier}
                onFill={(nextId, nextPwd) => {
                  setIdentifier(nextId);
                  setPassword(nextPwd);
                  setErrorMsg(null);
                }}
              />
            </Suspense>
          )}

          {/* Login Form */}
          <form onSubmit={handleSubmit} className="space-y-4">
            <div>
              <label htmlFor="identifier" className="block text-xs font-medium text-slate-700">
                用户名或企业邮箱
              </label>
              <input
                id="identifier"
                type="text"
                required
                value={identifier}
                onChange={(e) => setIdentifier(e.target.value)}
                placeholder="请输入用户名或企业邮箱"
                className="mt-1.5 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm text-slate-900 outline-none transition focus:border-slate-900 focus:ring-2 focus:ring-slate-900/10"
              />
            </div>

            <div>
              <label htmlFor="password" className="block text-xs font-medium text-slate-700">
                密码
              </label>
              <div className="relative mt-1.5">
                <input
                  id="password"
                  type="password"
                  required
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="请输入登录密码"
                  className="w-full rounded-lg border border-slate-300 px-3 py-2 pr-9 text-sm text-slate-900 outline-none transition focus:border-slate-900 focus:ring-2 focus:ring-slate-900/10"
                />
                <KeyRound className="pointer-events-none absolute right-3 top-2.5 h-4 w-4 text-slate-400" />
              </div>
            </div>

            {errorMsg && (
              <div className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700" role="alert">
                {errorMsg}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting || !selectedTenant}
              className="flex w-full items-center justify-center gap-2 rounded-lg bg-slate-900 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {submitting && <Loader2 className="h-4 w-4 animate-spin" />}
              {submitting ? '正在验证身份...' : '登录工作台'}
            </button>
          </form>
        </div>
      </div>
    </div>
  );
}
