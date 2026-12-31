import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes, SessionRoutes } from '../App';
import { useAuthStore } from '../store/authStore';
import type { UserProfile } from '../types/api';

function mockJsonResponse<T>(data: T, status = 200) {
  return new Response(
    JSON.stringify({
      code: status >= 400 ? 'ERROR' : 'OK',
      message: status >= 400 ? 'Error' : 'OK',
      data,
      timestamp: new Date().toISOString(),
    }),
    {
      status,
      headers: { 'Content-Type': 'application/json' },
    },
  );
}

function renderAppAt(initialPath: string) {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
    },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialPath]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const YUNFAN_CUSTOMER: UserProfile = {
  userId: 101,
  tenantId: 1,
  tenantCode: 'yunfan',
  tenantName: '云帆开放平台 SaaS',
  username: 'customer_lin',
  email: 'lin@acme-tech.cn',
  displayName: '林致远 (极光数科)',
  role: 'CUSTOMER',
  agentStatus: 'OFFLINE',
  skillGroups: [],
};

const YUNFAN_AGENT: UserProfile = {
  userId: 103,
  tenantId: 1,
  tenantCode: 'yunfan',
  tenantName: '云帆开放平台 SaaS',
  username: 'agent_chen',
  email: 'chen.agent@yunfan.io',
  displayName: '陈思源',
  role: 'AGENT',
  agentStatus: 'ONLINE',
  skillGroups: ['YF_ACCOUNT'],
};

const XINGHE_ADMIN: UserProfile = {
  userId: 204,
  tenantId: 2,
  tenantCode: 'xinghe',
  tenantName: '星河跨境物流',
  username: 'admin_xinghe',
  email: 'admin@xinghe-logistics.com',
  displayName: '顾怀安 (管理员)',
  role: 'ADMIN',
  agentStatus: 'OFFLINE',
  skillGroups: [],
};

function CurrentPath() {
  return <output>{useLocation().pathname}</output>;
}

describe('Account changes while signed in', () => {
  it('switches workspaces and discards previous role data without another login', async () => {
    const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    cache.setQueryData(['previous-role'], 'cached');
    useAuthStore.getState().setSession('employee', { ...YUNFAN_AGENT, role: 'SUPERVISOR' });
    let profile = YUNFAN_AGENT;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (path) =>
      String(path) === '/api/v1/auth/me' ? mockJsonResponse(profile) : mockJsonResponse(null, 503),
    );
    render(
      <QueryClientProvider client={cache}>
        <MemoryRouter initialEntries={['/admin']}>
          <SessionRoutes />
          <CurrentPath />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(await screen.findByText('/agent')).toBeInTheDocument();
    expect(cache.getQueryData(['previous-role'])).toBeUndefined();
    profile = { ...YUNFAN_AGENT, role: 'SUPERVISOR' };
    window.dispatchEvent(new Event('focus'));
    expect(await screen.findByText('/admin')).toBeInTheDocument();
    expect(useAuthStore.getState().token).toBe('employee');
    profile = YUNFAN_AGENT;
    window.dispatchEvent(new Event('deskpilot:ws-disconnected'));
    expect(await screen.findByText('/agent')).toBeInTheDocument();
  });
});

describe('Phase 1 Frontend Guard, Tenant Switch & Isolation', () => {
  it('redirects unauthenticated users to /login in production mode without demo presets and preserves typed input across tenant switches', async () => {
    const loginPayloads: unknown[] = [];
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/api/v1/auth/tenants')) {
        return mockJsonResponse([
          {
            tenantCode: 'acme_med',
            name: '安康医疗科技',
            industry: 'Healthcare',
            description: '医疗设备售后支持',
          },
          {
            tenantCode: 'nova_fin',
            name: '星辰金融服务',
            industry: 'FinTech',
            description: '金融企业支持',
          },
        ]);
      }
      if (url.includes('/api/v1/auth/login') && init?.method === 'POST') {
        loginPayloads.push(JSON.parse(String(init.body)));
        return mockJsonResponse({
          accessToken: 'token-acme-customer',
          user: {
            ...YUNFAN_CUSTOMER,
            tenantId: 99,
            tenantCode: 'acme_med',
            tenantName: '安康医疗科技',
            username: 'alice_med',
          },
        });
      }
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      return mockJsonResponse(null, 404);
    });

    renderAppAt('/admin');

    expect(await screen.findByText('登录 DeskPilot 工作台')).toBeInTheDocument();
    const acmeBtn = await screen.findByTestId('tenant-option-acme_med');
    const novaBtn = await screen.findByTestId('tenant-option-nova_fin');
    const identifierInput = screen.getByLabelText('用户名或企业邮箱') as HTMLInputElement;
    const passwordInput = screen.getByLabelText('密码') as HTMLInputElement;

    // Production mode: empty inputs and NO demo presets
    expect(identifierInput.value).toBe('');
    expect(passwordInput.value).toBe('');
    expect(screen.queryByTestId('demo-quick-accounts')).not.toBeInTheDocument();

    const user = userEvent.setup();
    await user.type(identifierInput, 'alice_med');
    await user.type(passwordInput, 'MyProdPass!2026');

    // Switching tenant must NOT overwrite typed input
    await user.click(novaBtn);
    expect(identifierInput.value).toBe('alice_med');
    expect(passwordInput.value).toBe('MyProdPass!2026');

    await user.click(acmeBtn);
    await user.click(screen.getByRole('button', { name: '登录工作台' }));

    await waitFor(() => expect(loginPayloads).toHaveLength(1));
    expect(loginPayloads[0]).toEqual({
      tenantCode: 'acme_med',
      identifier: 'alice_med',
      password: 'MyProdPass!2026',
    });
    expect(fetchSpy).toHaveBeenCalled();
  });

  it('shows clear onboarding message when no tenants exist', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).includes('/api/v1/auth/tenants')) {
        return mockJsonResponse([]);
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().clearSession();
    renderAppAt('/login');

    expect(await screen.findByText(/当前尚未初始化任何企业租户/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '登录工作台' })).toBeDisabled();
  });

  it('enforces RBAC route guard: CUSTOMER cannot enter /admin and AGENT cannot enter /admin', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({
          items: [
            {
              id: 1,
              tenantId: 1,
              docCode: 'YF-API-001',
              title: 'OpenAPI 请求签名算法（HMAC-SHA256）与 401 鉴权排障',
              category: 'API_INTEGRATION',
              summary: '签名排障说明',
              content: '详细内容',
              tagsJson: '["HMAC","401"]',
              status: 'PUBLISHED',
              version: 1,
              sourceType: 'MANUAL',
              updatedAt: '2026-04-20T00:00:00Z',
            },
          ],
          total: 1,
          page: 1,
          size: 12,
          categories: ['API_INTEGRATION'],
        });
      }
      if (url.includes('/api/v1/agent/workspace/bootstrap')) {
        return mockJsonResponse({
          tenantCode: 'yunfan',
          tenantName: '云帆开放平台 SaaS',
          currentAgentStatus: 'ONLINE',
          maxConcurrentTickets: 6,
          mySkillGroups: [],
          allSkillGroups: [],
          ticketQueuePreview: [],
        });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({
          items: [],
          total: 0,
          page: 1,
          size: 50,
        });
      }
      return mockJsonResponse(null, 404);
    });

    // CUSTOMER attempting /admin -> redirected to /portal
    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    const { unmount } = renderAppAt('/admin');
    expect(await screen.findByText(/客户自助支持门户/)).toBeInTheDocument();
    expect(await screen.findByText('YF-API-001')).toBeInTheDocument();
    expect(screen.queryByText(/XH-/)).not.toBeInTheDocument();
    unmount();

    // AGENT attempting /admin -> redirected to /agent
    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/admin');
    expect(await screen.findByText('本租户工单队列')).toBeInTheDocument();
  });

  it('renders tenant-isolated Admin dashboard for Xinghe without leaking Yunfan data', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/admin/bootstrap')) {
        return mockJsonResponse({
          overview: {
            tenantId: 2,
            tenantCode: 'xinghe',
            tenantName: '星河跨境物流',
            industry: 'Cross-Border Logistics',
            userCount: 4,
            skillGroupCount: 2,
            slaPolicyCount: 4,
            publishedKbCount: 10,
            ticketCount: 2,
            kbCategoryStats: [
              { category: 'CUSTOMS_CLEARANCE', docCount: 5 },
              { category: 'WAYBILL_CLAIMS', docCount: 5 },
            ],
          },
          skillGroups: [
            {
              id: 301,
              tenantId: 2,
              groupCode: 'XH_CUSTOMS',
              name: '跨境清关异常处理组',
              description: '欧美清关查验',
              tier: 1,
              escalationGroupId: 302,
            },
          ],
          slaPolicies: [
            {
              id: 5,
              tenantId: 2,
              priority: 'P0',
              name: 'P0 港口扣货/加急清关',
              firstResponseMinutes: 15,
              resolveMinutes: 90,
              warnRatio: 0.8,
              escalationGroupId: 302,
              active: true,
            },
          ],
          routingRules: [
            {
              id: 6,
              tenantId: 2,
              name: '跨境清关异常路由',
              category: 'CUSTOMS_CLEARANCE',
              keywordsJson: '["清关","扣货"]',
              targetSkillGroupId: 301,
              targetSkillGroupName: '跨境清关异常处理组',
              defaultPriority: 'P1',
              autoAiEnabled: true,
              ruleOrder: 10,
              active: true,
            },
          ],
          staffMembers: [
            {
              id: 202,
              username: 'agent_lu',
              email: 'lu.agent@xinghe-logistics.com',
              displayName: '陆文博',
              role: 'AGENT',
              agentStatus: 'ONLINE',
              maxConcurrentTickets: 5,
              active: true,
            },
          ],
        });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-xinghe-admin', XINGHE_ADMIN);
    renderAppAt('/admin');

    await waitFor(() => {
      expect(screen.getByText('星河跨境物流 · 运营与治理后台')).toBeInTheDocument();
    });
    expect(screen.getAllByText('CUSTOMS_CLEARANCE').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('P0 港口扣货/加急清关')).toBeInTheDocument();
    expect(screen.getByText('陆文博')).toBeInTheDocument();
    expect(screen.queryByText(/云帆开放平台/)).not.toBeInTheDocument();
    expect(screen.queryByText(/ACCOUNT_AUTH/)).not.toBeInTheDocument();
  });

  it('clears React Query cache on logout so switching tenants never flashes previous tenant data', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/auth/tenants')) {
        return mockJsonResponse([
          { tenantCode: 'yunfan', name: '云帆开放平台 SaaS', industry: 'B2B Cloud', description: '' },
          { tenantCode: 'xinghe', name: '星河跨境物流', industry: 'Logistics', description: '' },
        ]);
      }
      if (url.includes('/api/v1/admin/bootstrap')) {
        return mockJsonResponse({
          overview: {
            tenantId: 2,
            tenantCode: 'xinghe',
            tenantName: '星河跨境物流',
            industry: 'Cross-Border Logistics',
            userCount: 4,
            skillGroupCount: 2,
            slaPolicyCount: 4,
            publishedKbCount: 10,
            ticketCount: 2,
            kbCategoryStats: [],
          },
          skillGroups: [],
          slaPolicies: [],
          routingRules: [],
          staffMembers: [],
          ticketStatusStats: [],
          slaWarnedCount: 0,
          slaBreachedCount: 0,
        });
      }
      return mockJsonResponse(null, 404);
    });

    const sharedQueryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    useAuthStore.getState().setSession('token-xinghe-admin', XINGHE_ADMIN);
    render(
      <QueryClientProvider client={sharedQueryClient}>
        <MemoryRouter initialEntries={['/admin']}>
          <AppRoutes />
        </MemoryRouter>
      </QueryClientProvider>,
    );

    expect(await screen.findByText('星河跨境物流 · 运营与治理后台')).toBeInTheDocument();
    expect(sharedQueryClient.getQueryCache().getAll().length).toBeGreaterThan(0);

    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /退出/ }));

    expect(await screen.findByText('登录 DeskPilot 工作台')).toBeInTheDocument();
    expect(sharedQueryClient.getQueryData(['admin-bootstrap', 'xinghe'])).toBeUndefined();
    expect(useAuthStore.getState().token).toBeNull();
  });
});
