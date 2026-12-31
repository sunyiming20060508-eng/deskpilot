import { Suspense, lazy, useEffect } from 'react';
import { BrowserRouter, Navigate, Route, Routes, useNavigate } from 'react-router-dom';
import { QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { apiRequest, registerUnauthorizedHandler } from './api/client';
import type { UserProfile } from './types/api';
import { useTicketDraftStore } from './store/ticketDraftStore';
import { RoleGuard } from './components/RoleGuard';
const AdminPage = lazy(() => import('./pages/AdminPage').then((m) => ({ default: m.AdminPage })));
const AgentWorkspacePage = lazy(() =>
  import('./pages/AgentWorkspacePage').then((m) => ({ default: m.AgentWorkspacePage })),
);
const ActivatePage = lazy(() => import('./pages/ActivatePage').then((m) => ({ default: m.ActivatePage })));
const LoginPage = lazy(() => import('./pages/LoginPage').then((m) => ({ default: m.LoginPage })));
const PortalPage = lazy(() => import('./pages/PortalPage').then((m) => ({ default: m.PortalPage })));
import { getDefaultRouteForRole, useAuthStore } from './store/authStore';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: 1,
      refetchOnWindowFocus: false,
    },
  },
});

registerUnauthorizedHandler(() => {
  queryClient.clear();
});

function RootRedirect() {
  const { token, user } = useAuthStore();
  if (!token || !user) {
    return <Navigate to="/login" replace />;
  }
  return <Navigate to={getDefaultRouteForRole(user.role)} replace />;
}

export function AppRoutes() {
  return (
    <Suspense fallback={<div className="p-8 text-center text-sm text-slate-500">页面加载中...</div>}>
      <Routes>
        <Route path="/activate" element={<ActivatePage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route
          path="/portal"
          element={
            <RoleGuard target="/portal">
              <PortalPage />
            </RoleGuard>
          }
        />
        <Route
          path="/agent"
          element={
            <RoleGuard target="/agent">
              <AgentWorkspacePage />
            </RoleGuard>
          }
        />
        <Route
          path="/admin"
          element={
            <RoleGuard target="/admin">
              <AdminPage />
            </RoleGuard>
          }
        />
        <Route path="/" element={<RootRedirect />} />
        <Route path="*" element={<RootRedirect />} />
      </Routes>
    </Suspense>
  );
}

export function SessionRoutes() {
  const token = useAuthStore((s) => s.token);
  const role = useAuthStore((s) => s.user?.role);
  const navigate = useNavigate();
  const cache = useQueryClient();

  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    let pending = false;
    const refresh = async () => {
      if (pending || document.hidden) return;
      pending = true;
      try {
        const profile = await apiRequest<UserProfile>('/api/v1/auth/me', { signal: controller.signal });
        const session = useAuthStore.getState();
        if (controller.signal.aborted || session.token !== token || !session.user) return;
        if (profile.role !== session.user.role) {
          cache.clear();
          useTicketDraftStore.getState().clearAll();
          session.setSession(token, profile);
          navigate(getDefaultRouteForRole(profile.role), { replace: true });
        }
      } catch {
        // apiRequest handles 401. Retry transient failures on the next check.
      } finally {
        pending = false;
      }
    };
    let active = true;
    let timerId: number | undefined;
    const scheduleNext = () => {
      if (!active) return;
      if (timerId !== undefined) window.clearTimeout(timerId);
      const delay = 30000 + Math.floor(Math.random() * 5000);
      timerId = window.setTimeout(() => {
        if (!active) return;
        void refresh();
        scheduleNext();
      }, delay);
    };
    const triggerRefresh = () => {
      if (!active || document.hidden) return;
      void refresh();
      scheduleNext();
    };
    void refresh();
    scheduleNext();
    window.addEventListener('focus', triggerRefresh);
    document.addEventListener('visibilitychange', triggerRefresh);
    window.addEventListener('deskpilot:ws-disconnected', triggerRefresh);
    return () => {
      active = false;
      controller.abort();
      if (timerId !== undefined) window.clearTimeout(timerId);
      window.removeEventListener('focus', triggerRefresh);
      document.removeEventListener('visibilitychange', triggerRefresh);
      window.removeEventListener('deskpilot:ws-disconnected', triggerRefresh);
    };
  }, [token, navigate, cache]);

  return <AppRoutes key={role} />;
}

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <SessionRoutes />
      </BrowserRouter>
    </QueryClientProvider>
  );
}
