import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { useAuthStore } from '../store/authStore';
import type {
  AdminBootstrapResponse,
  DashboardAnalyticsResponse,
  KbFaqDraft,
  QaAuditPageResponse,
  UserProfile,
} from '../types/api';

function mockJsonResponse<T>(data: T, status = 200) {
  return new Response(
    JSON.stringify({
      code: status >= 400 ? 'ERROR' : 'OK',
      message: status >= 400 ? 'Error' : 'OK',
      data,
      timestamp: new Date().toISOString(),
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

function renderAppAt(initialPath: string) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialPath]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const YUNFAN_ADMIN: UserProfile = {
  userId: 107,
  tenantId: 1,
  tenantCode: 'yunfan',
  tenantName: '云帆开放平台 SaaS',
  username: 'admin_yunfan',
  email: 'admin@yunfan.io',
  displayName: '周明远 (管理员)',
  role: 'ADMIN',
  agentStatus: 'ONLINE',
  skillGroups: [],
};

const BOOTSTRAP_DATA: AdminBootstrapResponse = {
  overview: {
    tenantId: 1,
    tenantCode: 'yunfan',
    tenantName: '云帆开放平台 SaaS',
    industry: 'SaaS / API',
    userCount: 12,
    skillGroupCount: 4,
    slaPolicyCount: 4,
    publishedKbCount: 60,
    ticketCount: 24,
    kbCategoryStats: [{ category: 'API_INTEGRATION', docCount: 20 }],
  },
  skillGroups: [
    { id: 201, tenantId: 1, groupCode: 'YF_API_TECH', name: 'API 技术支持组', description: '接口排查', tier: 1, escalationGroupId: null },
  ],
  slaPolicies: [
    { id: 1, tenantId: 1, priority: 'P1', name: '高优SLA', firstResponseMinutes: 15, resolveMinutes: 120, warnRatio: 0.8, escalationGroupId: null, active: true },
  ],
  routingRules: [
    { id: 1, tenantId: 1, name: 'API 路由', category: 'API_INTEGRATION', keywordsJson: '["429","502"]', targetSkillGroupId: 201, targetSkillGroupName: 'API 技术支持组', defaultPriority: 'P2', autoAiEnabled: true, ruleOrder: 10, active: true },
  ],
  staffMembers: [
    { id: 103, username: 'agent_chen', email: 'chen@yunfan.io', displayName: '陈思源', role: 'AGENT', agentStatus: 'ONLINE', maxConcurrentTickets: 5, active: true },
  ],
  ticketStatusStats: [{ status: 'CLOSED', count: 10 }],
  slaWarnedCount: 1,
  slaBreachedCount: 0,
};

const ANALYTICS_DATA: DashboardAnalyticsResponse = {
  kpis: {
    totalTickets: 24,
    openTickets: 6,
    closedTickets: 18,
    aiAutoResolvedCount: 12,
    aiAutoResolutionRate: 66.67,
    slaComplianceRate: 95.83,
    slaMetCount: 23,
    slaEligibleCount: 24,
    avgCsat: 4.72,
    qaAuditedCount: 10,
    avgQaScore: 91.5,
    redFlagCount: 1,
    pendingFaqDraftCount: 1,
    pendingApprovalCount: 2,
    minedKbDocCount: 3,
  },
  ticketsByCategory: [{ category: 'API_INTEGRATION', count: 14 }],
  ticketsByStatus: [{ status: 'CLOSED', count: 18 }, { status: 'IN_PROGRESS', count: 6 }],
  ticketsByPriority: [{ priority: 'P2', count: 18 }],
  qaDimensionAverages: { accuracy: 92, politeness: 94, compliance: 91, resolution: 89, overall: 91.5 },
  agentLeaderboard: [
    { userId: 103, displayName: '陈思源', role: 'AGENT', handledCount: 12, resolvedCount: 11, avgCsat: 4.85, avgQaScore: 93.2 },
  ],
  kbSourceStats: [{ sourceType: 'MANUAL', count: 57 }, { sourceType: 'FAQ_MINED', count: 3 }],
};

const QA_AUDITS_ALL: QaAuditPageResponse = {
  items: [
    {
      id: 1,
      tenantId: 1,
      ticketId: 1001,
      ticketNo: 'YF-TKT-001',
      ticketTitle: '正常已关单工单',
      ticketCategory: 'API_INTEGRATION',
      assigneeName: '陈思源',
      csatScore: 5,
      slaBreached: false,
      accuracyScore: 92,
      politenessScore: 94,
      complianceScore: 96,
      resolutionScore: 92,
      overallScore: 93.4,
      redFlag: false,
      redFlagReason: null,
      summary: '质检通过',
      suggestionsJson: '["保持高标准"]',
      createdAt: '2026-04-20T10:00:00Z',
    },
    {
      id: 2,
      tenantId: 1,
      ticketId: 1002,
      ticketNo: 'YF-TKT-RED-002',
      ticketTitle: '合规告警工单',
      ticketCategory: 'BILLING_REFUND',
      assigneeName: '陈思源',
      csatScore: 1,
      slaBreached: true,
      accuracyScore: 60,
      politenessScore: 25,
      complianceScore: 20,
      resolutionScore: 40,
      overallScore: 39.0,
      redFlag: true,
      redFlagReason: '坐席/AI 公开回复包含不礼貌禁语：自己看文档',
      summary: '触发红牌预警',
      suggestionsJson: '["严禁推诿用语"]',
      createdAt: '2026-04-20T11:00:00Z',
    },
  ],
  total: 2,
  page: 1,
  size: 30,
  summary: { totalAudited: 2, avgScore: 66.2, redFlagCount: 1 },
};

const QA_AUDITS_RED_ONLY: QaAuditPageResponse = {
  items: [QA_AUDITS_ALL.items[1]],
  total: 1,
  page: 1,
  size: 30,
  summary: { totalAudited: 2, avgScore: 66.2, redFlagCount: 1 },
};

describe('Phase 5 Admin Governance Dashboard, QA Red-Flag Filter & FAQ Self-Growth Approval', () => {
  it('D01: generates a private staff invitation without an initial password', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();
    const token = 'a'.repeat(64);
    let request;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const path = new URL(String(input), 'http://localhost').pathname;
      if (path.endsWith('/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
      if (path.endsWith('/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
      if (path.endsWith('/users')) return mockJsonResponse({ items: [], total: 0 });
      if (path.endsWith('/invitations')) {
        request = JSON.parse(String(init?.body));
        return mockJsonResponse({ id: 42, username: 'invite_staff', token, expiresAt: '2026-12-15T00:00:00Z' });
      }
      return mockJsonResponse([]);
    });
    renderAppAt('/admin');
    // The first admin visit also loads the lazy route on a cold test worker.
    await user.click(await screen.findByRole('button', { name: /团队与目录配置/ }, { timeout: 3000 }));
    await user.click(screen.getByLabelText('邀请员工自行设置密码'));
    expect(screen.queryByLabelText('新用户密码')).not.toBeInTheDocument();
    await user.type(screen.getByLabelText('新用户名'), 'invite_staff');
    await user.type(screen.getByLabelText('新用户邮箱'), 'invite@example.org');
    await user.click(screen.getByRole('button', { name: '生成邀请' }));
    expect(await screen.findByLabelText('员工激活链接')).toHaveValue(window.location.origin + '/activate#' + token);
    expect(request).not.toHaveProperty('password');
  });

  it('D01: validates confirmation and lands on the invited supervisor workspace', async () => {
    useAuthStore.getState().clearSession();
    const user = userEvent.setup();
    const token = 'b'.repeat(64);
    const requests: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const path = new URL(String(input), 'http://localhost').pathname;
      if (path.endsWith('/auth/activate')) {
        requests.push(JSON.parse(String(init?.body)));
        return mockJsonResponse({ accessToken: 'test-session', user: { ...YUNFAN_ADMIN, role: 'SUPERVISOR' } });
      }
      if (path.endsWith('/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
      if (path.endsWith('/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
      return mockJsonResponse([]);
    });
    renderAppAt('/activate#' + token);
    await user.type(await screen.findByLabelText('设置密码'), 'Example123');
    await user.type(screen.getByLabelText('确认密码'), 'Example12');
    await user.click(screen.getByRole('button', { name: '激活并进入工作台' }));
    expect(screen.getByRole('alert')).toHaveTextContent('两次输入的密码不一致');
    expect(requests).toHaveLength(0);
    await user.type(screen.getByLabelText('确认密码'), '3');
    await user.click(screen.getByRole('button', { name: '激活并进入工作台' }));
    expect(await screen.findByRole('button', { name: /团队与目录配置/ })).toBeInTheDocument();
    expect(requests).toEqual([{ token, password: 'Example123' }]);
  });

  it('renders /admin overview dashboard KPIs and supports QA red-flag filtering', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();

    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.includes('/api/v1/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
        if (url.includes('/api/v1/admin/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
        if (url.includes('/api/v1/admin/qa/audits?redFlagOnly=true')) return mockJsonResponse(QA_AUDITS_RED_ONLY);
        if (url.includes('/api/v1/admin/qa/audits')) return mockJsonResponse(QA_AUDITS_ALL);
        return mockJsonResponse({});
      }),
    );

    renderAppAt('/admin');

    expect(await screen.findByText('云帆开放平台 SaaS · 运营与治理后台')).toBeInTheDocument();
    expect(await screen.findByText('66.7%')).toBeInTheDocument();
    expect(await screen.findByText('95.8%')).toBeInTheDocument();
    expect(await screen.findByText('坐席效能与质检排行榜')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /AI 质检与红牌预警/ }));
    expect(await screen.findByText('YF-TKT-001')).toBeInTheDocument();
    expect(await screen.findByText('YF-TKT-RED-002')).toBeInTheDocument();
    expect(screen.getByText(/坐席\/AI 公开回复包含不礼貌禁语/)).toBeInTheDocument();

    // Toggle "仅看红牌工单"
    await user.click(screen.getByLabelText(/仅看红牌工单/));
    expect(await screen.findByText('YF-TKT-RED-002')).toBeInTheDocument();
    expect(screen.queryByText('YF-TKT-001')).not.toBeInTheDocument();
  });

  it('displays FAQ self-growth drafts with similarity badges and publishes via approve modal', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();

    let draftsState: KbFaqDraft[] = [
      {
        id: 301,
        tenantId: 1,
        sourceTicketId: 9001,
        sourceTicketNo: 'YF-TKT-9001',
        title: 'ERR_YUNFAN_MESH_9918 网关排查指南',
        category: 'API_INTEGRATION',
        question: '网关返回 ERR_YUNFAN_MESH_9918 怎么办？联系 [已脱敏手机号]',
        answer: '请升级边缘网关至 2.4.1 并开启 TLS 会话复用。',
        similarityScore: 0.412,
        status: 'PENDING_REVIEW',
        reviewerId: null,
        reviewerName: null,
        publishedDocId: null,
        publishedDocCode: null,
        createdAt: '2026-04-20T12:00:00Z',
        updatedAt: '2026-04-20T12:00:00Z',
      },
      {
        id: 302,
        tenantId: 1,
        sourceTicketId: 9002,
        sourceTicketNo: 'YF-TKT-9002',
        title: '429 限流重复问题',
        category: 'API_INTEGRATION',
        question: 'API 返回 429',
        answer: '参考现有文档 YF-API-001',
        similarityScore: 0.945,
        status: 'DUPLICATE_SKIPPED',
        reviewerId: null,
        reviewerName: null,
        publishedDocId: null,
        publishedDocCode: null,
        createdAt: '2026-04-20T12:05:00Z',
        updatedAt: '2026-04-20T12:05:00Z',
      },
    ];

    let approveCalled = false;

    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = (init?.method ?? 'GET').toUpperCase();
        if (url.includes('/api/v1/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
        if (url.includes('/api/v1/admin/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
        if (url.includes('/api/v1/admin/kb/faq-drafts/301/approve') && method === 'POST') {
          approveCalled = true;
          draftsState = draftsState.map((d) =>
            d.id === 301
              ? { ...d, status: 'APPROVED', publishedDocId: 880, publishedDocCode: 'YF-FAQ-001' }
              : d,
          );
          return mockJsonResponse({
            draft: draftsState[0],
            publishedDoc: {
              id: 880,
              tenantId: 1,
              docCode: 'YF-FAQ-001',
              title: 'ERR_YUNFAN_MESH_9918 网关排查指南',
              category: 'API_INTEGRATION',
              summary: '网关返回 ERR_YUNFAN_MESH_9918',
              content: '请升级边缘网关至 2.4.1 并开启 TLS 会话复用。',
              tagsJson: '["FAQ_MINED"]',
              status: 'PUBLISHED',
              version: 1,
              sourceType: 'FAQ_MINED',
              updatedAt: '2026-04-20T12:10:00Z',
            },
            vectorSynced: true,
            syncMessage: '向量索引同步成功',
          });
        }
        if (url.includes('/api/v1/admin/kb/faq-drafts')) return mockJsonResponse(draftsState);
        if (url.includes('/api/v1/admin/kb/documents')) {
          return mockJsonResponse({ items: [], total: 0, page: 1, size: 50, categories: [] });
        }
        return mockJsonResponse({});
      }),
    );

    renderAppAt('/admin');
    await screen.findByText('云帆开放平台 SaaS · 运营与治理后台');

    await user.click(screen.getByRole('button', { name: /知识库与 FAQ 审批/ }));
    expect(await screen.findByText('ERR_YUNFAN_MESH_9918 网关排查指南')).toBeInTheDocument();
    expect(screen.getByText('语义相似度 41.2%')).toBeInTheDocument();
    expect(screen.getByText('语义相似度 94.5%')).toBeInTheDocument();
    expect(screen.getByText('语义重复拦截')).toBeInTheDocument();

    // Open modal & click approve
    await user.click(screen.getByRole('button', { name: '审核编辑并发布' }));
    await user.click(screen.getByRole('button', { name: '批准发布并同步向量' }));

    expect(approveCalled).toBe(true);
    expect(await screen.findByText(/已发布知识库文档 YF-FAQ-001/)).toBeInTheDocument();
    expect(await screen.findByText('已发布：YF-FAQ-001')).toBeInTheDocument();
  });

  it('R06a: searches beyond 50 accounts, edits capacity and role and saves membership weights', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();
    const users = Array.from({ length: 61 }, (_, i) => ({
      id: i + 1, username: 'staff_' + (i + 1), displayName: '员工' + (i + 1),
      active: true, role: 'AGENT', activeTickets: 2, maxConcurrentTickets: 3,
    }));
    const weights: number[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const { pathname, searchParams: q } = new URL(String(input), 'http://localhost');
      if (pathname.endsWith('/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
      if (pathname.endsWith('/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
      if (pathname.endsWith('/users/61') && init?.method === 'PATCH') {
        Object.assign(users[60], JSON.parse(String(init.body)));
        return mockJsonResponse({ ...users[60], pendingHandoverTickets: 2 });
      }
      if (pathname.endsWith('/users')) {
        const size = Number(q.get('size'));
        const page = Number(q.get('page'));
        const rows = users.filter((u) => (!q.has('role') || q.get('role') === u.role)
          && (!q.has('active') || q.get('active') === String(u.active))
          && u.username.includes(q.get('keyword') ?? ''));
        return mockJsonResponse({ items: rows.slice((page - 1) * size, page * size), total: rows.length, page, size });
      }
      if (pathname.endsWith('/skill-groups/5/members/61') && init?.method === 'PUT') {
        weights.push(JSON.parse(String(init.body)).priorityWeight);
        return mockJsonResponse(null);
      }
      if (pathname.endsWith('/skill-groups/5/retirement')) {
        if (init?.method === 'POST') {
          expect(JSON.parse(String(init.body))).toEqual({ replacementGroupId: 6, revision: 'check' });
          return mockJsonResponse({ updatedRules: 1, movedTickets: 1 });
        }
        return mockJsonResponse({ defaultGroup: true, rules: [{ id: 8, name: '旧路由', active: true }],
          tickets: [{ id: 10, ticketNo: 'DP-10', title: '待迁移工单' }], policies: [], escalations: [], revision: 'check' });
      }
      if (pathname.endsWith('/skill-groups')) {
        const members = weights.length ? [{ ...users[60], userId: 61, priorityWeight: weights.at(-1) }] : [];
        return mockJsonResponse([{ id: 5, name: '技术组', groupCode: 'TECH', members }, { id: 6, name: '接收组', groupCode: 'NEW', members: [] }]);
      }
      return mockJsonResponse([]);
    });
    renderAppAt('/admin');
    await user.click(await screen.findByRole('button', { name: /团队与目录配置/ }));
    await user.selectOptions(await screen.findByLabelText('筛选角色'), 'AGENT');
    await user.click(screen.getByText('查询账号'));
    for (let page = 2; page <= 4; page++) {
      await user.click(await screen.findByText('下一页'));
      await screen.findByText(new RegExp(`第 ${page} / 4 页`));
    }
    expect(screen.getByText('下一页')).toBeDisabled();
    await user.selectOptions(screen.getByLabelText('选择目标技能组'), '5');
    await user.selectOptions(screen.getByLabelText('选择加入坐席'), '61');
    const changeNumber = async (label: string, value: string) => {
      const input = await screen.findByLabelText(label);
      await user.clear(input);
      await user.type(input, value);
    };
    await changeNumber('权重', '17');
    await user.click(screen.getByText('加入组员'));
    await changeNumber('技术组 员工61 权重', '85');
    await user.click(screen.getByText('保存权重'));
    expect(weights).toEqual([17, 85]);
    await user.click(screen.getByLabelText('编辑 staff_61'));
    await user.selectOptions(screen.getByLabelText('修改角色'), 'SUPERVISOR');
    await changeNumber('修改接待容量', '1');
    expect(screen.getByText(/降容后保留现有工单/)).toBeVisible();
    await user.click(screen.getByText('保存'));
    await screen.findByText(/第 3 \/ 3 页/);
    await user.type(screen.getByLabelText('搜索账号'), 'staff_61');
    await user.selectOptions(screen.getByLabelText('筛选角色'), 'SUPERVISOR');
    await user.click(screen.getByText('查询账号'));
    expect(await screen.findByText('2 / 1')).toBeVisible();
    await user.selectOptions(screen.getByLabelText('筛选状态'), 'false');
    await user.click(screen.getByText('查询账号'));
    expect(await screen.findByText('没有符合条件的账号')).toBeVisible();
    await user.click(screen.getByText('重置筛选'));
    expect(await screen.findByText(/共 61 人 · 第 1/)).toBeVisible();
    await user.click(screen.getByLabelText('停用技能组 技术组'));
    expect(await screen.findByText('旧路由')).toBeVisible();
    expect(screen.getByText(/DP-10 · 待迁移工单/)).toBeVisible();
    expect(screen.getByText('确认停用并迁移')).toBeDisabled();
    await user.selectOptions(screen.getByLabelText('替代技能组'), '6');
    await user.click(screen.getByText('确认停用并迁移'));
    expect(await screen.findByText(/已停用技术组.*已移至接收组/)).toBeVisible();
  });

  it('R06c: opens a closed ticket outside the supervisor queue from the unaudited list', async () => {
    useAuthStore.getState().setSession('supervisor-token', { ...YUNFAN_ADMIN, role: 'SUPERVISOR' });
    const user = userEvent.setup();
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const path = new URL(String(input), 'http://localhost').pathname;
      if (path.endsWith('/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
      if (path.endsWith('/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
      if (path.endsWith('/qa/unaudited')) {
        return mockJsonResponse({ items: [{ ticketId: 3, ticketNo: 'YF-3', title: '待质检' }], total: 1 });
      }
      if (path.endsWith('/workspace/bootstrap')) {
        return mockJsonResponse({ mySkillGroups: [], allSkillGroups: [], ticketQueuePreview: [] });
      }
      if (path.endsWith('/agent/tickets/3')) {
        return mockJsonResponse({
          ticket: { id: 3, ticketNo: 'YF-3', status: 'CLOSED', title: '工单三详情', priority: 'P2' },
          events: [],
        });
      }
      if (path.endsWith('/messages') || path.endsWith('/approvals')) return mockJsonResponse([]);
      return mockJsonResponse({ items: [], total: 0 });
    }));
    renderAppAt('/admin');
    await user.click(await screen.findByRole('button', { name: /主管待办/ }));
    await user.click(await screen.findByRole('link', { name: '查看工单' }));
    expect(await screen.findByRole('heading', { name: '工单三详情' })).toBeInTheDocument();
  });

  it('D07: only compares matching technical runs outside the operations overview', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();
    const row = (id: number, mode: string, batch: string, version: string, tenantId: number | null) => ({
      id, mode, tenantId, scope: tenantId == null ? 'GLOBAL' : 'TENANT', totalCases: 60,
      metricsJson: JSON.stringify({ batch_id: batch, dataset_version: version, overall_pass_rate: id }),
    });
    const evalFetch = vi.fn(() => mockJsonResponse([
      row(99, 'baseline', 'a', 'v1', null),
      row(98, 'baseline', 'a', 'v2', 1),
      row(97, 'baseline', 'b', 'v1', 1),
      row(96, 'deskpilot', 'a', 'v1', 1),
      row(70, 'baseline', 'a', 'v1', 1),
    ]));
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/eval/runs')) return evalFetch();
      if (url.includes('/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
      if (url.includes('/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
      return mockJsonResponse({});
    }));
    renderAppAt('/admin');
    const tab = await screen.findByRole('button', { name: '技术评测' });
    expect(evalFetch).not.toHaveBeenCalled();
    await user.click(tab);
    expect(await screen.findByText('+26.00 pp')).toBeInTheDocument();
    expect(screen.getByText('70.00%')).toBeInTheDocument();
    expect(screen.queryByText('99.00%')).not.toBeInTheDocument();
    expect(screen.queryByText('0.00%')).not.toBeInTheDocument();
  });

  it('R06a/R06c/R07: supports org onboarding, routing dry-run, supervisor todos, and verifiable operations report in /admin', async () => {
    useAuthStore.getState().setSession('admin-token', YUNFAN_ADMIN);
    const user = userEvent.setup();

    let users = [
      {
        id: 201,
        tenantId: 1,
        username: 'agent_a',
        email: 'a@yunfan.io',
        displayName: '坐席甲',
        role: 'AGENT',
        agentStatus: 'ONLINE',
        maxConcurrentTickets: 2,
        active: true,
        activeTickets: 2,
      },
    ];
    let categories = [
      { id: 1, tenantId: 1, categoryCode: 'REPAIR', name: '设备报修', description: '', sortOrder: 10, active: true },
    ];
    const targets: string[] = [];

    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = (init?.method ?? 'GET').toUpperCase();
        if (url.includes('/api/v1/admin/bootstrap')) return mockJsonResponse(BOOTSTRAP_DATA);
        if (url.includes('/api/v1/admin/analytics/dashboard')) return mockJsonResponse(ANALYTICS_DATA);
        if (url.includes('/api/v1/admin/analytics/report')) {
          const params = new URL(url, 'http://localhost').searchParams;
          const correctWindow = params.get('from') === new Date('2025-02-01T00:00:00').toISOString()
            && params.get('to') === new Date('2025-03-01T00:00:00').toISOString();
          return mockJsonResponse({
            details: correctWindow && params.get('detail') === 'reopened' ? {
              metric: 'reopened', page: 1, size: 20,
              items: [{ id: 901, ticketNo: 'R07-901', title: '跨期工单', createdAt: '2025-01-10T00:00:00Z',
                resolvedAt: '2025-02-10T00:00:00Z', reopenedAt: '2025-02-11T00:00:00Z' }],
            } : undefined,
            asOf: '2026-12-13T10:00:00Z',
            filters: { from: null, to: null, skillGroupId: null, assigneeId: null },
            totalCreated: 3,
            backlogCount: 2,
            completedCount: 1,
            pendingReplyCount: 1, longestWaitSeconds: 3661, humanFirstCount: 1, aiFirstCount: 1,
            firstResponse: { sampleCount: 2, averageSeconds: 240 },
            firstResolution: { sampleCount: 2, averageSeconds: 900 },
            finalResolution: { sampleCount: 1, averageSeconds: 1800 },
            frt: { metCount: 0, eligibleCount: 0, pendingCount: 2, rate: null },
            ttr: { metCount: 1, eligibleCount: 2, pendingCount: 1, rate: 50.0 },
            resolutionBreakdown: { pureAiCount: 0, aiAssistedCount: 1, pureHumanCount: 0, unknownCount: 0 },
            reopen: {
              reopenedCount: 2,
              everResolvedCount: 3,
              completedCount: 1,
              rate: 66.67,
              definition: '窗口内曾解决的去重工单中，截至统计时间发生至少一次重开的占比',
            },
            csat: { averageScore: null, sampleCount: 0 },
          });
        }
        if (url.includes('/api/v1/admin/users/201') && method === 'PATCH') {
          users = users.map((u) => (u.id === 201 ? { ...u, active: false } : u));
          return mockJsonResponse({ id: 201, role: 'AGENT', active: false, maxConcurrentTickets: 2, pendingHandoverTickets: 2 });
        }
        if (url.includes('/api/v1/admin/users') && method === 'POST') {
          const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
          const created = {
            id: 202,
            tenantId: 1,
            username: String(body.username),
            email: String(body.email),
            displayName: String(body.displayName ?? body.username),
            role: String(body.role),
            agentStatus: 'OFFLINE',
            maxConcurrentTickets: Number(body.maxConcurrentTickets ?? 0),
            active: true,
            activeTickets: 0,
          };
          users = [...users, created];
          return mockJsonResponse(created);
        }
        if (url.includes('/api/v1/admin/users')) {
          return mockJsonResponse({ items: users, total: users.length, page: 1, size: 50 });
        }
        if (url.includes('/api/v1/admin/skill-groups')) {
          return mockJsonResponse([
            {
              id: 10,
              tenantId: 1,
              groupCode: 'DEFAULT_GRP',
              name: '默认人工接待组',
              description: '',
              tier: 1,
              escalationGroupId: null,
              activeTicketCount: 2,
              members: [],
            },
          ]);
        }
        if (url.includes('/api/v1/admin/service-categories') && method === 'PUT') {
          const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
          const next = {
            id: 2,
            tenantId: 1,
            categoryCode: String(body.categoryCode),
            name: String(body.name),
            description: '',
            sortOrder: Number(body.sortOrder ?? 20),
            active: Boolean(body.active ?? true),
          };
          categories = [...categories, next];
          return mockJsonResponse(next);
        }
        if (url.includes('/api/v1/admin/service-categories')) return mockJsonResponse(categories);
        if (url.includes('/api/v1/admin/routing-rules/dry-run') && method === 'POST') {
          return mockJsonResponse({
            matched: true,
            matchReason: 'DEFAULT_GROUP_FALLBACK',
            targetSkillGroupId: 10,
            targetSkillGroupName: '默认人工接待组',
            defaultPriority: 'P2',
            autoAiEnabled: false,
          });
        }
        if (url.includes('/api/v1/agent/approvals/page')) {
          const page = Number(new URL(url, 'http://localhost').searchParams.get('page'));
          const items = Array.from({ length: 11 }, (_, i) => ({
            id: 501 + i, tenantId: 1, ticketId: 901, threadId: 'th-' + i, toolName: 'issue_refund',
            argsJson: '{"amount":100}', riskLevel: 'HIGH', status: 'PENDING', requestedBy: 'AI',
            createdAt: '2026-12-13T09:00:00Z',
          }));
          return mockJsonResponse({ items: items.slice((page - 1) * 10, page * 10), total: 11, pendingCount: 11, page, size: 10 });
        }
        if (url.includes('/api/v1/admin/qa/unaudited')) {
          const items = [2, 3].filter((ticketId) => ticketId !== 3 || targets.length < 2).map((ticketId) => ({
            qaStatus: ticketId === 2 && targets.length ? 'FAILED' : 'NOT_RUN',
            attemptCount: ticketId === 2 && targets.length ? 1 : 0,
            ticketId, ticketNo: 'YF-TKT-' + ticketId, title: '待补跑质检单', category: 'REPAIR',
            priority: 'P2', closedAt: '2026-12-13T09:30:00Z', assigneeName: '坐席甲',
          }));
          return mockJsonResponse({ items, total: items.length, page: 1, size: 10 });
        }
        if (url.includes('/api/v1/admin/qa/tickets/') && method === 'POST') {
          targets.push(new URL(url, 'http://localhost').pathname);
          return mockJsonResponse(targets.length === 1
            ? { triggered: false, message: 'AI 引擎离线，未触发' }
            : { triggered: true, message: 'AI 结单质检与知识挖掘执行成功' });
        }
        if (url.includes('/api/v1/admin/eval/runs')) return mockJsonResponse([]);
        return mockJsonResponse({});
      }),
    );

    renderAppAt('/admin');
    // R07: Overview shows verifiable report with 66.67% reopen rate (2/3) and 暂无数据 for empty denominators
    expect(await screen.findByText('66.67%')).toBeInTheDocument();
    expect(screen.getByText(/2 \/ 3（曾解决）/)).toBeInTheDocument();
    expect(screen.getByText('最长等待 1 小时 1 分 1 秒')).toBeInTheDocument();
    expect(screen.getByText('15 分')).toBeInTheDocument();
    expect(screen.getByText('30 分')).toBeInTheDocument();
    expect(screen.getByText('人工 1 · AI 1 · 未知 0')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '解决未到期 · 1' })).toBeInTheDocument();
    expect(screen.getAllByText('暂无数据').length).toBeGreaterThanOrEqual(2);

    fireEvent.change(screen.getByLabelText('开始日期'), { target: { value: '2025-02-01' } });
    fireEvent.change(screen.getByLabelText('结束日期'), { target: { value: '2025-01-31' } });
    expect(screen.getByText('开始日期不能晚于结束日期')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('结束日期'), { target: { value: '2025-02-28' } });
    await user.click(await screen.findByRole('button', { name: '期内重开 · 2' }));
    expect(await screen.findByRole('link', { name: 'R07-901' })).toHaveAttribute('href', '/agent?ticketId=901');
    await user.click(screen.getByRole('button', { name: '重置报表筛选' }));
    expect(screen.queryByText('跨期工单')).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '待审批工具 2' }));
    expect(await screen.findByLabelText('审批状态筛选')).toHaveValue('PENDING');
    expect(screen.getByRole('option', { name: '结果待通知' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: '已完成' })).toBeInTheDocument();

    // R06a: Team & Catalog tab
    await user.click(screen.getByRole('button', { name: /团队与目录配置/ }));
    expect(await screen.findByText(/人员与客户账号管理/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '停用' }));
    expect(await screen.findByText(/当前待交接工单：2 单/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '立即交接' })).toHaveAttribute('href', '/agent?handoverFrom=201');
    expect(await screen.findByRole('link', { name: '交接 2 单' })).toHaveAttribute('href', '/agent?handoverFrom=201');

    await user.type(screen.getByLabelText('试算分类'), 'NEWREQUEST');
    await user.click(screen.getByRole('button', { name: /执行路由试算/ }));
    expect(await screen.findByText(/DEFAULT_GROUP_FALLBACK/)).toBeInTheDocument();

    // R06c: Supervisor Todo tab (approvals + unaudited QA trigger distinguishing false vs true)
    await user.click(screen.getByRole('button', { name: /主管待办/ }));
    expect(await screen.findByText(/#501 · issue_refund/)).toBeInTheDocument();
    const links = await screen.findAllByRole('link', { name: '查看工单' });
    expect(links.map((link) => link.getAttribute('href'))).toEqual(['/agent?ticketId=2', '/agent?ticketId=3']);
    await user.click(screen.getAllByRole('button', { name: '补跑质检' })[0]);
    expect(await screen.findByText(/未触发质检：AI 引擎离线，未触发/)).toBeInTheDocument();
    expect(await screen.findByText(/上次失败 · 共尝试 1 次/)).toBeInTheDocument();
    expect(targets).toEqual(['/api/v1/admin/qa/tickets/2/trigger']);
    await user.click(screen.getAllByRole('button', { name: '补跑质检' })[1]);
    expect(await screen.findByText(/未质检已关闭工单补跑（共 1 单）/)).toBeInTheDocument();
    expect(targets).toEqual(['/api/v1/admin/qa/tickets/2/trigger', '/api/v1/admin/qa/tickets/3/trigger']);
    expect(screen.getByText(/未触发质检：AI 引擎离线/)).toBeInTheDocument();
    expect(screen.getByText(/工单 #3 已触发质检：AI 结单质检/)).toBeInTheDocument();
    expect(screen.queryByText('YF-TKT-3')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '审批下一页' }));
    expect(await screen.findByText(/#511 · issue_refund/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '审批下一页' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: '审批上一页' }));
    expect(await screen.findByText(/#501 · issue_refund/)).toBeInTheDocument();
  });
});
