import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { useAuthStore } from '../store/authStore';
import type { AiTraceSpan, Ticket, TicketMessage, UserProfile } from '../types/api';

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
  skillGroups: ['YF_API_TECH'],
};

const HANDOFF_TICKET: Ticket = {
  id: 6001,
  tenantId: 1,
  ticketNo: 'YF-TKT-20260420-6001',
  title: '火星量子节点同步排查',
  description: '请问如何配置火星量子节点同步',
  category: 'API_INTEGRATION',
  status: 'QUEUED',
  priority: 'P2',
  ownerMode: 'HUMAN',
  assignmentEpoch: 2,
  version: 1,
  customerId: 101,
  customerName: '林致远 (极光数科)',
  customerEmail: 'lin@acme-tech.cn',
  assigneeId: null,
  assigneeName: null,
  skillGroupId: 203,
  skillGroupName: 'API 集成与排障组',
  tagsJson: '[]',
  handoffBriefJson: JSON.stringify({
    reason: 'LOW_CONFIDENCE',
    intent: 'API_INTEGRATION',
    sentiment: 'NEUTRAL',
    retrievedSummary: 'YF-API-001(0.18)',
    knowledgeGap: '知识库缺少火星量子节点同步文档',
    suggestedSkillGroupCode: 'YF_API_TECH',
    traceId: 'tr-p3-demo',
  }),
  csatScore: null,
  csatComment: null,
  firstResponseDueAt: '2026-04-20T12:00:00Z',
  firstRespondedAt: null,
  resolveDueAt: '2026-04-20T18:00:00Z',
  resolvedAt: null,
  closedAt: null,
  slaWarned: false,
  slaBreached: false,
  slaEscalated: false,
  lastMessageAt: '2026-04-20T11:30:00Z',
  createdAt: '2026-04-20T11:00:00Z',
  updatedAt: '2026-04-20T11:30:00Z',
};

describe('Phase 3 Frontend Citations, HandoffBrief & AI Trace Drawer', () => {
  it('renders clickable [C1] citation chip in portal and expands snippet on click', async () => {
    const aiMsg: TicketMessage = {
      id: 701,
      tenantId: 1,
      ticketId: 6001,
      msgSeq: 2,
      senderType: 'AI',
      senderId: null,
      senderName: 'AI',
      visibility: 'PUBLIC',
      content: '请核对原始请求字节流 SHA-256 哈希 [C1]。',
      citationsJson: JSON.stringify([
        {
          label: 'C1',
          docCode: 'YF-API-001',
          docTitle: 'OpenAPI 请求签名算法（HMAC-SHA256）与 401 鉴权排障',
          snippet: '必须对实际发出的原始字节流计算 SHA-256。',
          score: 0.91,
        },
      ]),
      metadataJson: null,
      createdAt: '2026-04-20T11:05:00Z',
    };

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      if (url.includes('/api/v1/portal/tickets/6001/messages')) {
        return mockJsonResponse([aiMsg]);
      }
      if (url.includes('/api/v1/portal/tickets/6001')) {
        return mockJsonResponse(HANDOFF_TICKET);
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [HANDOFF_TICKET], total: 1, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    renderAppAt('/portal');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /我的工单/ }));

    const chip = await screen.findByRole('button', { name: /\[C1\]/ });
    expect(chip).toBeInTheDocument();
    await user.click(chip);

    expect(await screen.findByText(/必须对实际发出的原始字节流计算 SHA-256/)).toBeInTheDocument();
    expect(screen.getByText('相关性 91%')).toBeInTheDocument();
  });

  it('renders HandoffBrief card and opens AI Trace drawer in agent workspace', async () => {
    const traces: AiTraceSpan[] = [
      {
        id: 1,
        tenantId: 1,
        ticketId: 6001,
        traceId: 'tr-p3-demo',
        spanName: 'security_guard',
        graphName: 'l1_triage',
        status: 'OK',
        latencyMs: 3,
        inputTokens: 0,
        outputTokens: 0,
        metadataJson: '{"redactedPii":[]}',
        createdAt: '2026-04-20T11:01:00Z',
      },
      {
        id: 2,
        tenantId: 1,
        ticketId: 6001,
        traceId: 'tr-p3-demo',
        spanName: 'citation_verify',
        graphName: 'l1_triage',
        status: 'REJECTED',
        latencyMs: 12,
        inputTokens: 0,
        outputTokens: 0,
        metadataJson: '{"reason":"LOW_CONFIDENCE","topScore":0.18}',
        createdAt: '2026-04-20T11:01:01Z',
      },
    ];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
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
      if (url.includes('/api/v1/agent/tickets/6001/traces')) {
        return mockJsonResponse(traces);
      }
      if (url.includes('/api/v1/agent/tickets/6001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/6001')) {
        return mockJsonResponse({ ticket: HANDOFF_TICKET, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [HANDOFF_TICKET], total: 1, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    expect(await screen.findByText('AI 转人工交接简报')).toBeInTheDocument();
    expect(screen.getByText('LOW_CONFIDENCE')).toBeInTheDocument();
    expect(screen.getByText('知识库缺少火星量子节点同步文档')).toBeInTheDocument();

    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /查看 AI 执行链路/ }));

    expect(await screen.findByText('AI 执行链路（Trace Spans）')).toBeInTheDocument();
    expect(await screen.findByText('security_guard')).toBeInTheDocument();
    expect(screen.getByText('citation_verify')).toBeInTheDocument();
    expect(screen.getByText('REJECTED')).toBeInTheDocument();
  });
});
