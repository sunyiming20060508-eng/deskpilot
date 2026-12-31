import { useQueryClient } from '@tanstack/react-query';
import { LogOut, ShieldCheck, Headphones, BookOpen, Building2 } from 'lucide-react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useAuthStore } from '../store/authStore';

const ROLE_LABELS: Record<string, string> = {
  CUSTOMER: '客户',
  AGENT: '坐席',
  SUPERVISOR: '主管',
  ADMIN: '管理员',
};

export function AppShellHeader() {
  const { user, clearSession } = useAuthStore();
  const queryClient = useQueryClient();
  const location = useLocation();
  const navigate = useNavigate();

  if (!user) return null;

  const canSwitchAgentAdmin = user.role === 'SUPERVISOR' || user.role === 'ADMIN';

  const handleLogout = () => {
    queryClient.clear();
    clearSession();
    navigate('/login', { replace: true });
  };

  return (
    <header className="sticky top-0 z-30 border-b border-slate-200 bg-white/95 backdrop-blur">
      <div className="mx-auto flex h-14 max-w-[1440px] items-center justify-between px-4 sm:px-6">
        <div className="flex items-center gap-4">
          <div className="flex items-center gap-2">
            <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-slate-900 text-xs font-bold text-white">
              DP
            </div>
            <div>
              <div className="flex items-center gap-2">
                <span className="text-sm font-semibold tracking-tight text-slate-900">DeskPilot</span>
                <span className="inline-flex items-center gap-1 rounded-full bg-slate-100 px-2 py-0.5 text-xs font-medium text-slate-700">
                  <Building2 className="h-3 w-3" />
                  {user.tenantName}
                </span>
              </div>
            </div>
          </div>

          <nav className="ml-4 flex items-center gap-1">
            {user.role === 'CUSTOMER' && (
              <Link
                to="/portal"
                className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition ${
                  location.pathname.startsWith('/portal')
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                }`}
              >
                <BookOpen className="h-4 w-4" />
                帮助中心
              </Link>
            )}
            {(user.role === 'AGENT' || canSwitchAgentAdmin) && (
              <Link
                to="/agent"
                className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition ${
                  location.pathname.startsWith('/agent')
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                }`}
              >
                <Headphones className="h-4 w-4" />
                坐席工作台
              </Link>
            )}
            {canSwitchAgentAdmin && (
              <Link
                to="/admin"
                className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition ${
                  location.pathname.startsWith('/admin')
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                }`}
              >
                <ShieldCheck className="h-4 w-4" />
                运营治理后台
              </Link>
            )}
          </nav>
        </div>

        <div className="flex items-center gap-3">
          <div className="hidden text-right sm:block">
            <div className="text-sm font-medium text-slate-900">{user.displayName}</div>
            <div className="text-xs text-slate-500">
              {ROLE_LABELS[user.role] ?? user.role} · {user.tenantCode}
            </div>
          </div>
          <button
            type="button"
            onClick={handleLogout}
            className="inline-flex items-center gap-1.5 rounded-md border border-slate-200 px-2.5 py-1.5 text-xs font-medium text-slate-700 transition hover:bg-slate-100"
          >
            <LogOut className="h-3.5 w-3.5" />
            退出
          </button>
        </div>
      </div>
    </header>
  );
}
