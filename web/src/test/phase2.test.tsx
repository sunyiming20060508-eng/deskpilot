import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { Client, type IFrame, type IMessage } from '@stomp/stompjs';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useEffect } from 'react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { SlaBadge } from '../components/SlaBadge';
import { useAuthStore } from '../store/authStore';
import { useTicketDraftStore } from '../store/ticketDraftStore';
import type { Ticket, TicketMessage, UserProfile } from '../types/api';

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
  skillGroups: ['YF_ACCOUNT'],
};

const BASE_TICKET: Ticket = {
  id: 3001,
  tenantId: 1,
  ticketNo: 'YF-TKT-20260420-3001',
  title: 'Webhook 回调验签失败',
  description: 'SDK 2.4.0 回调签名不匹配',
  category: 'API_INTEGRATION',
  status: 'RESOLVED',
  priority: 'P1',
  ownerMode: 'HUMAN',
  assignmentEpoch: 1,
  version: 2,
  customerId: 101,
  customerName: '林致远 (极光数科)',
  customerEmail: 'lin@acme-tech.cn',
  assigneeId: 103,
  assigneeName: '陈思源',
  skillGroupId: 203,
  skillGroupName: 'API 集成与排障组',
  tagsJson: '[]',
  handoffBriefJson: null,
  csatScore: null,
  csatComment: null,
  firstResponseDueAt: '2026-04-20T12:00:00Z',
  firstRespondedAt: '2026-04-20T11:30:00Z',
  resolveDueAt: '2026-04-20T16:00:00Z',
  resolvedAt: '2026-04-20T12:10:00Z',
  closedAt: null,
  slaWarned: false,
  slaBreached: false,
  slaEscalated: false,
  lastMessageAt: '2026-04-20T12:10:00Z',
  createdAt: '2026-04-20T11:00:00Z',
  updatedAt: '2026-04-20T12:10:00Z',
};

describe('Phase 2 Ticket Lifecycle, Agent Workspace & SLA/Visibility Rendering', () => {
  afterEach(() => {
    useTicketDraftStore.getState().clearAll();
  });

  it('portal supports creating a ticket, displaying conversation, and submitting CSAT', async () => {
    let tickets: Ticket[] = [BASE_TICKET];
    let csatSubmitted = false;

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.includes('/api/v1/portal/service-categories')) {
        return mockJsonResponse([
          { id: 1, tenantId: 1, categoryCode: 'API_INTEGRATION', name: 'API 集成排障', description: '', sortOrder: 10, active: true },
        ]);
      }
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      if (url.includes('/api/v1/portal/tickets/3001/csat') && method === 'POST') {
        csatSubmitted = true;
        tickets = [{ ...BASE_TICKET, csatScore: 5, csatComment: '排查迅速' }];
        return mockJsonResponse(tickets[0]);
      }
      if (url.includes('/api/v1/portal/tickets/3001/messages')) {
        const msgs: TicketMessage[] = [
          {
            id: 1,
            tenantId: 1,
            ticketId: 3001,
            msgSeq: 1,
            senderType: 'CUSTOMER',
            senderId: 101,
            senderName: '林致远',
            visibility: 'PUBLIC',
            content: 'SDK 2.4.0 回调签名不匹配',
            citationsJson: null,
            metadataJson: null,
            createdAt: '2026-04-20T11:00:00Z',
          },
        ];
        return mockJsonResponse(msgs);
      }
      if (url.includes('/api/v1/portal/tickets/3002/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/3002')) {
        return mockJsonResponse(tickets.find((t) => t.id === 3002) ?? BASE_TICKET);
      }
      if (url.includes('/api/v1/portal/tickets/3001')) {
        return mockJsonResponse(tickets[0]);
      }
      if (url.includes('/api/v1/portal/tickets') && method === 'POST') {
        const created: Ticket = {
          ...BASE_TICKET,
          id: 3002,
          ticketNo: 'YF-TKT-20260420-3002',
          title: '新提单测试：申请扩容 QPS',
          status: 'AI_HANDLING',
          ownerMode: 'AI_AUTO',
        };
        tickets = [created, ...tickets];
        return mockJsonResponse(created);
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: tickets, total: tickets.length, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    renderAppAt('/portal');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /我的工单/ }));

    // Conversation & CSAT visible for RESOLVED ticket
    expect(await screen.findByText('SDK 2.4.0 回调签名不匹配')).toBeInTheDocument();
    expect(screen.getByText('服务满意度评价（CSAT）')).toBeInTheDocument();

    await user.type(screen.getByPlaceholderText(/欢迎补充服务改进建议/), '排查迅速');
    await user.click(screen.getByRole('button', { name: '提交评价' }));
    await waitFor(() => expect(csatSubmitted).toBe(true));

    // Create new ticket modal
    await user.click(screen.getByRole('button', { name: /新建工单/ }));
    await user.type(screen.getByLabelText('工单标题'), '新提单测试：申请扩容 QPS');
    await user.type(screen.getByLabelText('详细描述'), '大促期间出现 429 限流');
    await user.click(screen.getByRole('button', { name: '提交工单' }));

    expect((await screen.findAllByText('YF-TKT-20260420-3002')).length).toBeGreaterThanOrEqual(1);
  });

  it('agent workspace supports queue filtering, claim/takeover actions, and PUBLIC vs INTERNAL_NOTE toggle', async () => {
    const aiUnassignedTicket: Ticket = {
      ...BASE_TICKET,
      id: 4001,
      ticketNo: 'YF-TKT-20260420-4001',
      title: 'AI 托管待接管工单',
      status: 'AI_HANDLING',
      ownerMode: 'AI_AUTO',
      assigneeId: null,
      assigneeName: null,
      version: 0,
    };

    const calledUrls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calledUrls.push(`${method} ${url}`);

      if (url.includes('/api/v1/agent/workspace/bootstrap')) {
        return mockJsonResponse({
          tenantCode: 'yunfan',
          tenantName: '云帆开放平台 SaaS',
          currentAgentStatus: 'ONLINE',
          maxConcurrentTickets: 6,
          mySkillGroups: [],
          allSkillGroups: [{ id: 204, tenantId: 1, groupCode: 'YF_SEC_L2', name: '安全合规与二线专家组', description: '', tier: 2, escalationGroupId: null }],
          ticketQueuePreview: [],
        });
      }
      if (url.includes('/api/v1/agent/tickets/4001/claim') && method === 'POST') {
        return mockJsonResponse({ ...aiUnassignedTicket, assigneeId: 103, ownerMode: 'HUMAN', status: 'IN_PROGRESS', version: 1 });
      }
      if (url.includes('/api/v1/agent/tickets/4001/takeover') && method === 'POST') {
        return mockJsonResponse({ ...aiUnassignedTicket, assigneeId: 103, ownerMode: 'HUMAN', status: 'IN_PROGRESS', assignmentEpoch: 2 });
      }
      if (url.includes('/api/v1/agent/tickets/4001/messages') && method === 'POST') {
        return mockJsonResponse({
          id: 99,
          tenantId: 1,
          ticketId: 4001,
          msgSeq: 2,
          senderType: 'AGENT',
          senderId: 103,
          senderName: '陈思源',
          visibility: 'INTERNAL_NOTE',
          content: '内部排查笔记',
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:20:00Z',
        });
      }
      if (url.includes('/api/v1/agent/tickets/4001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/4001')) {
        return mockJsonResponse({ ticket: aiUnassignedTicket, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [aiUnassignedTicket], total: 1, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    const user = userEvent.setup();
    expect(await screen.findByText('YF-TKT-20260420-4001')).toBeInTheDocument();

    // Queue filter tab click
    await user.click(screen.getByRole('button', { name: 'AI 托管' }));
    await waitFor(() => {
      expect(calledUrls.some((u) => u.includes('tab=AI_AUTO'))).toBe(true);
    });

    // Claim & Takeover buttons present
    const claimBtn = screen.getByRole('button', { name: /抢单认领/ });
    const takeoverBtn = screen.getByRole('button', { name: /人工接管/ });
    await user.click(claimBtn);
    await waitFor(() => {
      expect(calledUrls.some((u) => u.includes('POST /api/v1/agent/tickets/4001/claim'))).toBe(true);
    });
    await user.click(takeoverBtn);
    await waitFor(() => {
      expect(calledUrls.some((u) => u.includes('POST /api/v1/agent/tickets/4001/takeover'))).toBe(true);
    });

    // Switch composer to INTERNAL_NOTE
    await user.click(screen.getByRole('button', { name: /内部备注/ }));
    expect(screen.getByText('仅本租户坐席可见，绝不会发送给客户')).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText(/记录内部排查结论/), '内部排查笔记');
    await user.click(screen.getByRole('button', { name: /保存备注/ }));
    expect(await screen.findByText('内部排查笔记')).toBeInTheDocument();
  });

  it('renders SLA warned/breached badges and distinct INTERNAL_NOTE and COPILOT_DRAFT bubbles', async () => {
    const breachedTicket: Ticket = {
      ...BASE_TICKET,
      id: 5001,
      ticketNo: 'YF-TKT-20260420-5001',
      title: 'SLA 违约测试工单',
      status: 'IN_PROGRESS',
      slaWarned: true,
      slaBreached: true,
    };
    const warnedTicket: Ticket = {
      ...BASE_TICKET,
      id: 5002,
      ticketNo: 'YF-TKT-20260420-5002',
      title: 'SLA 预警测试工单',
      status: 'IN_PROGRESS',
      slaWarned: true,
      slaBreached: false,
    };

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
      if (url.includes('/api/v1/agent/tickets/5001/messages')) {
        const msgs: TicketMessage[] = [
          {
            id: 11,
            tenantId: 1,
            ticketId: 5001,
            msgSeq: 1,
            senderType: 'AGENT',
            senderId: 103,
            senderName: '陈思源',
            visibility: 'INTERNAL_NOTE',
            content: '这是一条黄色内部备注',
            citationsJson: null,
            metadataJson: null,
            createdAt: '2026-04-20T12:00:00Z',
          },
          {
            id: 12,
            tenantId: 1,
            ticketId: 5001,
            msgSeq: 2,
            senderType: 'AI',
            senderId: null,
            senderName: 'AI',
            visibility: 'COPILOT_DRAFT',
            content: '这是一条紫色 AI 降级草稿',
            citationsJson: null,
            metadataJson: null,
            createdAt: '2026-04-20T12:01:00Z',
          },
        ];
        return mockJsonResponse(msgs);
      }
      if (url.includes('/api/v1/agent/tickets/5001')) {
        return mockJsonResponse({ ticket: breachedTicket, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [breachedTicket, warnedTicket], total: 2, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    expect((await screen.findAllByText('SLA 已违约')).length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('SLA 预警')).toBeInTheDocument();
    expect(await screen.findByText('内部备注（仅坐席可见）')).toBeInTheDocument();
    expect(screen.getByText('AI Copilot 草稿（未发送客户）')).toBeInTheDocument();
    expect(screen.getByText('这是一条黄色内部备注')).toBeInTheDocument();
    expect(screen.getByText('这是一条紫色 AI 降级草稿')).toBeInTheDocument();
  });

  it('SlaBadge keeps SLA 已违约 for breached RESOLVED/CLOSED tickets and shows SLA 已达标 only when not breached', () => {
    const { rerender } = render(
      <SlaBadge ticket={{ status: 'RESOLVED', slaWarned: true, slaBreached: true, resolveDueAt: null }} />,
    );
    expect(screen.getByText('SLA 已违约')).toBeInTheDocument();

    rerender(<SlaBadge ticket={{ status: 'CLOSED', slaWarned: true, slaBreached: true, resolveDueAt: null }} />);
    expect(screen.getByText('SLA 已违约')).toBeInTheDocument();

    rerender(<SlaBadge ticket={{ status: 'CLOSED', slaWarned: false, slaBreached: false, resolveDueAt: null }} />);
    expect(screen.getByText('SLA 已达标')).toBeInTheDocument();
  });

  it('isolates agent drafts when switching from ticket A to ticket B and prevents cross-ticket submission', async () => {
    const ticketA: Ticket = {
      ...BASE_TICKET,
      id: 6001,
      ticketNo: 'YF-TKT-20260420-6001',
      title: '工单 A：发票抬头变更',
      status: 'IN_PROGRESS',
    };
    const ticketB: Ticket = {
      ...BASE_TICKET,
      id: 6002,
      ticketNo: 'YF-TKT-20260420-6002',
      title: '工单 B：Webhook 签名排障',
      status: 'IN_PROGRESS',
    };

    const postedMessages: Array<{ ticketId: number; body: Record<string, unknown> }> = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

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
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([]);
      }
      const postMatch = url.match(/\/api\/v1\/agent\/tickets\/(\d+)\/messages/);
      if (postMatch && method === 'POST') {
        const ticketId = Number(postMatch[1]);
        const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
        postedMessages.push({ ticketId, body });
        return mockJsonResponse({
          id: 900 + postedMessages.length,
          tenantId: 1,
          ticketId,
          msgSeq: postedMessages.length,
          senderType: 'AGENT',
          senderId: 103,
          senderName: '陈思源',
          visibility: body.visibility,
          content: body.content,
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:30:00Z',
        });
      }
      if (url.includes('/api/v1/agent/tickets/6001/messages') || url.includes('/api/v1/agent/tickets/6002/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/6001')) {
        return mockJsonResponse({ ticket: ticketA, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets/6002')) {
        return mockJsonResponse({ ticket: ticketB, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [ticketA, ticketB], total: 2, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    const user = userEvent.setup();
    expect(await screen.findByRole('heading', { name: ticketA.title })).toBeInTheDocument();

    const composerA = screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement;
    await user.type(composerA, '仅属于工单A的专属草稿内容');
    expect(composerA.value).toBe('仅属于工单A的专属草稿内容');

    // Switch to ticket B
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-6002/ }));
    expect(await screen.findByRole('heading', { name: ticketB.title })).toBeInTheDocument();

    const composerB = screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement;
    expect(composerB.value).toBe('');

    await user.type(composerB, '工单B的独立回复');
    await user.click(screen.getByRole('button', { name: /发送回复/ }));

    await waitFor(() => expect(postedMessages).toHaveLength(1));
    expect(postedMessages[0]).toEqual({
      ticketId: 6002,
      body: expect.objectContaining({
        visibility: 'PUBLIC',
        content: '工单B的独立回复',
        waitCustomer: false,
        clientRequestId: expect.any(String),
      }),
    });
    expect(composerB.value).toBe('');

    // Switch back to ticket A: draft should still be preserved
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-6001/ }));
    expect(await screen.findByRole('heading', { name: ticketA.title })).toBeInTheDocument();
    expect((screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement).value).toBe(
      '仅属于工单A的专属草稿内容',
    );
  });

  it('keeps PUBLIC vs INTERNAL_NOTE drafts and waitCustomer isolated per ticket, and handles delayed/failed sends, auto-switch, and logout', async () => {
    const ticketA: Ticket = {
      ...BASE_TICKET,
      id: 6101,
      ticketNo: 'YF-TKT-20260420-6101',
      title: '工单 A：延迟发送测试',
      status: 'IN_PROGRESS',
    };
    const ticketB: Ticket = {
      ...BASE_TICKET,
      id: 6102,
      ticketNo: 'YF-TKT-20260420-6102',
      title: '工单 B：筛选换单测试',
      status: 'IN_PROGRESS',
    };

    let resolveDelayedSendA!: (res: Response) => void;
    const delayedSendAPromise = new Promise<Response>((resolve) => {
      resolveDelayedSendA = resolve;
    });
    let sendACount = 0;
    const messagesByTicket: Record<number, TicketMessage[]> = { 6101: [], 6102: [] };

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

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
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/6101/messages') && method === 'POST') {
        sendACount += 1;
        if (sendACount === 1) {
          return delayedSendAPromise;
        }
        return mockJsonResponse(null, 500);
      }
      if (url.includes('/api/v1/agent/tickets/6101/messages')) {
        return mockJsonResponse(messagesByTicket[6101]);
      }
      if (url.includes('/api/v1/agent/tickets/6102/messages')) {
        return mockJsonResponse(messagesByTicket[6102]);
      }
      if (url.includes('/api/v1/agent/tickets/6101')) {
        return mockJsonResponse({ ticket: ticketA, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets/6102')) {
        return mockJsonResponse({ ticket: ticketB, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        if (url.includes('tab=MINE')) {
          return mockJsonResponse({ items: [ticketB], total: 1, page: 1, size: 20 });
        }
        if (url.includes('tab=SLA_RISK')) {
          return mockJsonResponse({ items: [], total: 0, page: 1, size: 20 });
        }
        return mockJsonResponse({ items: [ticketA, ticketB], total: 2, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    const user = userEvent.setup();
    expect(await screen.findByRole('heading', { name: ticketA.title })).toBeInTheDocument();

    // 1. PUBLIC vs INTERNAL_NOTE + waitCustomer on ticket A
    const publicBoxA = screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement;
    await user.type(publicBoxA, 'A的公开草稿');
    const waitCheckbox = screen.getByLabelText(/发送后置为等待客户回复/) as HTMLInputElement;
    await user.click(waitCheckbox);
    expect(waitCheckbox.checked).toBe(true);

    await user.click(screen.getByRole('button', { name: /内部备注/ }));
    const noteBoxA = screen.getByPlaceholderText(/记录内部排查结论/) as HTMLTextAreaElement;
    expect(noteBoxA.value).toBe('');
    await user.type(noteBoxA, 'A的内部备注');

    await user.click(screen.getByRole('button', { name: /公开回复/ }));
    expect((screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement).value).toBe(
      'A的公开草稿',
    );
    expect((screen.getByLabelText(/发送后置为等待客户回复/) as HTMLInputElement).checked).toBe(true);

    // 2. Start delayed send on ticket A, continue editing A before it resolves, then switch to B via queue filter
    await user.click(screen.getByRole('button', { name: /发送回复/ }));
    await user.type(screen.getByPlaceholderText(/输入发送给客户的公开回复/), '（继续补充）');

    await user.click(screen.getByRole('button', { name: '我负责' }));
    expect(await screen.findByRole('heading', { name: ticketB.title })).toBeInTheDocument();
    const publicBoxB = screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement;
    expect(publicBoxB.value).toBe('');
    expect((screen.getByLabelText(/发送后置为等待客户回复/) as HTMLInputElement).checked).toBe(false);
    await user.type(publicBoxB, 'B正在输入的草稿');

    // Resolve delayed send for A while viewing B
    const savedMsgA: TicketMessage = {
      id: 951,
      tenantId: 1,
      ticketId: 6101,
      msgSeq: 1,
      senderType: 'AGENT',
      senderId: 103,
      senderName: '陈思源',
      visibility: 'PUBLIC',
      content: 'A的公开草稿',
      citationsJson: null,
      metadataJson: null,
      createdAt: '2026-04-20T12:35:00Z',
    };
    messagesByTicket[6101].push(savedMsgA);
    resolveDelayedSendA(mockJsonResponse(savedMsgA));

    // B's draft and timeline must stay untouched
    await waitFor(() => {
      expect((screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement).value).toBe(
        'B正在输入的草稿',
      );
    });
    expect(screen.queryByText('A的公开草稿')).not.toBeInTheDocument();

    // 3. Switch to empty list tab -> clears selection
    await user.click(screen.getByRole('button', { name: 'SLA 风险' }));
    expect(await screen.findByText('请从左侧队列选择一条工单')).toBeInTheDocument();

    // 4. Switch back to ALL -> A's new edit is preserved (version changed), and failed send preserves draft
    await user.click(screen.getByRole('button', { name: '全部' }));
    expect(await screen.findByRole('heading', { name: ticketA.title })).toBeInTheDocument();
    expect(await screen.findByText('A的公开草稿')).toBeInTheDocument();
    expect((screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement).value).toBe(
      'A的公开草稿（继续补充）',
    );

    await user.click(screen.getByRole('button', { name: /发送回复/ }));
    expect(await screen.findByText('Error')).toBeInTheDocument();
    expect((screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement).value).toBe(
      'A的公开草稿（继续补充）',
    );

    // 5. Logout clears all in-memory drafts
    useAuthStore.getState().clearSession();
    expect(useTicketDraftStore.getState().agentDrafts).toEqual({});
  });

  it('isolates portal reply and CSAT score/comment drafts across tickets and clears on logout', async () => {
    const ticketA: Ticket = {
      ...BASE_TICKET,
      id: 6201,
      ticketNo: 'YF-TKT-20260420-6201',
      title: '门户工单 A',
      status: 'RESOLVED',
      csatScore: null,
      csatComment: null,
    };
    const ticketB: Ticket = {
      ...BASE_TICKET,
      id: 6202,
      ticketNo: 'YF-TKT-20260420-6202',
      title: '门户工单 B',
      status: 'RESOLVED',
      csatScore: null,
      csatComment: null,
    };

    const csatCalls: Array<{ ticketId: number; body: Record<string, unknown> }> = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.includes('/api/v1/portal/service-categories')) {
        return mockJsonResponse([
          { id: 1, tenantId: 1, categoryCode: 'API_INTEGRATION', name: 'API 集成排障', description: '', sortOrder: 10, active: true },
        ]);
      }
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      const csatMatch = url.match(/\/api\/v1\/portal\/tickets\/(\d+)\/csat/);
      if (csatMatch && method === 'POST') {
        const ticketId = Number(csatMatch[1]);
        const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
        csatCalls.push({ ticketId, body });
        const base = ticketId === 6201 ? ticketA : ticketB;
        return mockJsonResponse({ ...base, csatScore: body.score, csatComment: body.comment });
      }
      if (url.includes('/api/v1/portal/tickets/6201/messages') || url.includes('/api/v1/portal/tickets/6202/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/6201')) {
        return mockJsonResponse(ticketA);
      }
      if (url.includes('/api/v1/portal/tickets/6202')) {
        return mockJsonResponse(ticketB);
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [ticketA, ticketB], total: 2, page: 1, size: 15 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    renderAppAt('/portal');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /我的工单/ }));
    expect(await screen.findByRole('heading', { name: '门户工单 A' })).toBeInTheDocument();

    // Edit ticket A's CSAT score/comment and reply draft
    await user.click(screen.getByRole('button', { name: '评分 2 星' }));
    await user.type(screen.getByPlaceholderText(/欢迎补充服务改进建议/), '工单A的评语');
    await user.type(screen.getByPlaceholderText(/输入补充说明或回复坐席/), '工单A的客户补充');

    // Switch to ticket B: must have fresh defaults (5 星, empty comment, empty reply)
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-6202/ }));
    expect(await screen.findByRole('heading', { name: '门户工单 B' })).toBeInTheDocument();
    expect(screen.getByText('5 星')).toBeInTheDocument();
    expect((screen.getByPlaceholderText(/欢迎补充服务改进建议/) as HTMLInputElement).value).toBe('');
    expect((screen.getByPlaceholderText(/输入补充说明或回复坐席/) as HTMLInputElement).value).toBe('');

    await user.click(screen.getByRole('button', { name: '评分 4 星' }));
    await user.type(screen.getByPlaceholderText(/欢迎补充服务改进建议/), '工单B的评语');
    await user.click(screen.getByRole('button', { name: '提交评价' }));

    await waitFor(() => expect(csatCalls).toHaveLength(1));
    expect(csatCalls[0]).toEqual({
      ticketId: 6202,
      body: { score: 4, comment: '工单B的评语' },
    });

    // Switch back to ticket A: score, comment, and reply draft preserved
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-6201/ }));
    expect(await screen.findByRole('heading', { name: '门户工单 A' })).toBeInTheDocument();
    expect(screen.getByText('2 星')).toBeInTheDocument();
    expect((screen.getByPlaceholderText(/欢迎补充服务改进建议/) as HTMLInputElement).value).toBe('工单A的评语');
    expect((screen.getByPlaceholderText(/输入补充说明或回复坐席/) as HTMLInputElement).value).toBe('工单A的客户补充');

    // Logout clears portal drafts
    useAuthStore.getState().clearSession();
    expect(useTicketDraftStore.getState().portalDrafts).toEqual({});
  });

  it('R01: syncs async service categories without touching select and never submits demo fallback category', async () => {
    const newTenantCustomer: UserProfile = {
      userId: 901,
      tenantId: 9,
      tenantCode: 'newcorp',
      tenantName: '新企业测试租户',
      username: 'cust_new',
      email: 'cust@newcorp.cn',
      displayName: '新租户客户',
      role: 'CUSTOMER',
      agentStatus: 'OFFLINE',
      skillGroups: [],
    };

    let resolveCategories!: (value: Response) => void;
    const categoriesPromise = new Promise<Response>((resolve) => {
      resolveCategories = resolve;
    });

    const submittedBodies: Array<Record<string, unknown>> = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.includes('/api/v1/portal/service-categories')) {
        return categoriesPromise;
      }
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      if (url.includes('/api/v1/portal/tickets') && method === 'POST' && !url.includes('/read') && !url.includes('/messages')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
        submittedBodies.push(body);
        return mockJsonResponse({
          ...BASE_TICKET,
          id: 9001,
          tenantId: 9,
          ticketNo: 'NC-TKT-20261213-9001',
          title: String(body.title ?? ''),
          description: String(body.description ?? ''),
          category: String(body.category ?? ''),
          status: 'QUEUED',
          ownerMode: 'HUMAN',
        });
      }
      if (url.includes('/api/v1/portal/tickets/9001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/9001')) {
        return mockJsonResponse({
          ...BASE_TICKET,
          id: 9001,
          tenantId: 9,
          ticketNo: 'NC-TKT-20261213-9001',
          category: 'REPAIR',
        });
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 15 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-newcorp', newTenantCustomer);
    renderAppAt('/portal');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /我的工单/ }));
    await user.click(screen.getByRole('button', { name: /新建工单/ }));

    // 目录未返回前不应填充演示分类，也不应允许提交
    expect(screen.getByRole('button', { name: '提交工单' })).toBeDisabled();

    // 异步返回唯一启用项 REPAIR / 设备报修
    resolveCategories(
      mockJsonResponse([
        { id: 1, tenantId: 9, categoryCode: 'REPAIR', name: '设备报修', description: '', sortOrder: 10, active: true },
      ]),
    );

    const categorySelect = (await screen.findByLabelText('问题分类')) as HTMLSelectElement;
    await waitFor(() => expect(categorySelect.value).toBe('REPAIR'));
    expect(screen.getByRole('option', { name: '设备报修' })).toBeInTheDocument();

    // 不触碰分类框，直接填写标题与描述提交
    await user.type(screen.getByLabelText('工单标题'), '打印机离线无法出纸');
    await user.type(screen.getByLabelText('详细描述'), '二楼打印设备指示灯闪烁');
    await user.click(screen.getByRole('button', { name: '提交工单' }));

    await waitFor(() => expect(submittedBodies).toHaveLength(1));
    expect(submittedBodies[0].category).toBe('REPAIR');
  });

  it('R01: distinguishes empty and failed service catalogs, blocks submission, and supports two categories without KB articles', async () => {
    const newTenantCustomer: UserProfile = {
      userId: 902,
      tenantId: 10,
      tenantCode: 'blankcorp',
      tenantName: '空目录企业',
      username: 'cust_blank',
      email: 'cust@blankcorp.cn',
      displayName: '空目录客户',
      role: 'CUSTOMER',
      agentStatus: 'OFFLINE',
      skillGroups: [],
    };

    let catalogMode: 'error' | 'empty' | 'two' = 'error';
    const submittedCategories: string[] = [];
    const historicalTicket: Ticket = {
      ...BASE_TICKET,
      id: 9101,
      tenantId: 10,
      ticketNo: 'BC-TKT-20261213-9101',
      title: '历史已停用分类工单',
      category: 'LEGACY_CAT',
      status: 'CLOSED',
    };

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.includes('/api/v1/portal/service-categories')) {
        if (catalogMode === 'error') {
          return mockJsonResponse(null, 500);
        }
        if (catalogMode === 'empty') {
          return mockJsonResponse([]);
        }
        return mockJsonResponse([
          { id: 11, tenantId: 10, categoryCode: 'REPAIR', name: '设备报修', description: '', sortOrder: 10, active: true },
          { id: 12, tenantId: 10, categoryCode: 'INSTALL', name: '上门安装', description: '', sortOrder: 20, active: true },
        ]);
      }
      if (url.includes('/api/v1/portal/kb/articles')) {
        return mockJsonResponse({ items: [], total: 0, page: 1, size: 12, categories: [] });
      }
      if (url.includes('/api/v1/portal/tickets') && method === 'POST' && !url.includes('/read') && !url.includes('/messages')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>;
        submittedCategories.push(String(body.category ?? ''));
        return mockJsonResponse({
          ...BASE_TICKET,
          id: 9102 + submittedCategories.length,
          tenantId: 10,
          ticketNo: `BC-TKT-20261213-910${submittedCategories.length + 1}`,
          title: String(body.title ?? ''),
          category: String(body.category ?? ''),
        });
      }
      if (url.includes('/api/v1/portal/tickets/') && url.includes('/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/910')) {
        return mockJsonResponse(historicalTicket);
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [historicalTicket], total: 1, page: 1, size: 15 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-blank', newTenantCustomer);
    renderAppAt('/portal');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /我的工单/ }));
    // 历史工单仍正常显示
    expect(await screen.findByRole('heading', { name: '历史已停用分类工单' })).toBeInTheDocument();

    // 1. 目录加载失败 -> 显示失败提示并禁用提交
    await user.click(screen.getByRole('button', { name: /新建工单/ }));
    expect(await screen.findByText(/服务分类加载失败/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '提交工单' })).toBeDisabled();

    // 2. 重试后返回空目录 -> 显示空目录提示并禁用提交
    catalogMode = 'empty';
    await user.click(screen.getByRole('button', { name: '重试' }));
    expect(await screen.findByText(/尚未配置可用的服务分类/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '提交工单' })).toBeDisabled();

    // 3. 刷新后返回两个启用分类 -> 两类在零文章下均可提交
    catalogMode = 'two';
    await user.click(screen.getByRole('button', { name: '刷新分类' }));
    const select = (await screen.findByLabelText('问题分类')) as HTMLSelectElement;
    await waitFor(() => expect(select.value).toBe('REPAIR'));

    await user.selectOptions(select, 'INSTALL');
    await user.type(screen.getByLabelText('工单标题'), '新设备安装');
    await user.type(screen.getByLabelText('详细描述'), '安排工程师上门安装');
    await user.click(screen.getByRole('button', { name: '提交工单' }));

    await waitFor(() => expect(submittedCategories).toEqual(['INSTALL']));
  });

  it('R02: preserves deep-linked ticketId off the first page on both /portal and /agent and reports missing target without auto-switching', async () => {
    const pageFirstTicket: Ticket = {
      ...BASE_TICKET,
      id: 3001,
      ticketNo: 'YF-TKT-20260420-3001',
      title: 'PageFirst',
      status: 'IN_PROGRESS',
    };
    const deepLinkTarget: Ticket = {
      ...BASE_TICKET,
      id: 7002,
      ticketNo: 'YF-TKT-20260420-7002',
      title: 'DeepLinkTarget',
      status: 'IN_PROGRESS',
    };

    const portalSentTargets: number[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      if (url.includes('/api/v1/portal/service-categories')) {
        return mockJsonResponse([
          { id: 1, tenantId: 1, categoryCode: 'API_INTEGRATION', name: 'API 集成排障', description: '', sortOrder: 10, active: true },
        ]);
      }
      if (url.includes('/api/v1/portal/tickets/7002/messages') && method === 'POST') {
        portalSentTargets.push(7002);
        return mockJsonResponse({
          id: 701,
          tenantId: 1,
          ticketId: 7002,
          msgSeq: 2,
          senderType: 'CUSTOMER',
          senderId: 101,
          senderName: '林致远',
          visibility: 'PUBLIC',
          content: '给直达单的消息',
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:30:00Z',
        });
      }
      if (url.includes('/api/v1/portal/tickets/7002/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/7002')) {
        return mockJsonResponse(deepLinkTarget);
      }
      if (url.includes('/api/v1/portal/tickets/99999')) {
        return mockJsonResponse(null, 404);
      }
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [pageFirstTicket], total: 31, page: 1, size: 15 });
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
      if (url.includes('/api/v1/agent/tickets/7002/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7002')) {
        return mockJsonResponse({ ticket: deepLinkTarget, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [pageFirstTicket], total: 31, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    // 1. Portal deep-link to 7002 (off first page)
    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    const { unmount } = renderAppAt('/portal?ticketId=7002');
    const user = userEvent.setup();

    expect(await screen.findByRole('heading', { name: 'DeepLinkTarget' })).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText(/输入补充说明或回复坐席/), '给直达单的消息');
    await user.click(screen.getByRole('button', { name: '发送' }));
    await waitFor(() => expect(portalSentTargets).toEqual([7002]));
    unmount();

    // 2. Portal deep-link to non-existent 99999 -> shows error, does NOT auto-switch to PageFirst
    const { unmount: unmountMissing } = renderAppAt('/portal?ticketId=99999');
    expect(await screen.findByRole('alert')).toHaveTextContent(/无法打开指定工单 #99999/);
    expect(screen.queryByRole('heading', { name: 'PageFirst' })).not.toBeInTheDocument();
    unmountMissing();

    // 3. Agent deep-link to 7002 (off first page)
    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent?ticketId=7002');
    expect(await screen.findByRole('heading', { name: 'DeepLinkTarget' })).toBeInTheDocument();
  });

  it('R02: keeps the new ticket through stale and fresh lists, sending and history navigation', async () => {
    const tickets = [1, 2, 3].map((id) => ({
      ...BASE_TICKET, id, ticketNo: `R02-${id}`, title: `详情 ${id}`, status: 'IN_PROGRESS',
    }));
    let release!: () => void;
    const stale = new Promise<void>((resolve) => { release = resolve; });
    let lists = 0;
    const sent: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const path = new URL(String(input), 'http://localhost').pathname;
      if (path.endsWith('/service-categories')) {
        return mockJsonResponse([{ categoryCode: 'API_INTEGRATION', name: '集成', active: true }]);
      }
      if (path.endsWith('/tickets')) {
        if (init?.method === 'POST') return mockJsonResponse(tickets[2]);
        const request = ++lists;
        if (request === 2) await stale;
        const items = tickets.slice(0, request <= 2 ? 2 : 3).reverse();
        return mockJsonResponse({ items, total: items.length, page: 1, size: 15 });
      }
      if (path.endsWith('/messages')) {
        if (init?.method !== 'POST') return mockJsonResponse([]);
        sent.push(path);
        return mockJsonResponse({ id: 44, ticketId: 3, msgSeq: 1, content: '新单追问', senderType: 'CUSTOMER', createdAt: BASE_TICKET.createdAt });
      }
      const detail = path.match(/tickets\/(\d+)$/);
      return mockJsonResponse(detail ? tickets[Number(detail[1]) - 1] : {});
    });

    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const addresses: string[] = [];
    function HistoryControls() {
      const { search } = useLocation();
      const navigate = useNavigate();
      useEffect(() => { addresses.push(search); }, [search]);
      return <>
        <button onClick={() => navigate(-1)}>后退</button>
        <button onClick={() => navigate(1)}>前进</button>
      </>;
    }
    render(
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/portal?ticketId=1']}>
          <HistoryControls />
          <AppRoutes />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    const heading = (id: number) => screen.findByRole('heading', { name: `详情 ${id}` });
    const editor = () => screen.getByPlaceholderText(/输入补充说明或回复坐席/);
    await heading(1);
    await screen.findByRole('button', { name: /R02-2/ });
    await user.click(screen.getByRole('button', { name: /新建工单/ }));
    await user.type(screen.getByLabelText('工单标题'), '详情 3');
    await user.type(screen.getByLabelText('详细描述'), '新建后保持定位');
    await user.click(screen.getByRole('button', { name: '提交工单' }));
    await heading(3);
    await user.type(editor(), '新单追问');
    expect(lists).toBe(2);
    release();
    await screen.findByText('我的工单 (2)');
    expect(addresses).toEqual(['?ticketId=1', '?ticketId=3']);
    expect(screen.getByRole('heading', { name: '详情 3' })).toBeVisible();
    expect(editor()).toHaveValue('新单追问');
    await user.click(screen.getByRole('button', { name: '发送' }));
    await screen.findByRole('button', { name: /R02-3/ });
    expect(sent).toEqual(['/api/v1/portal/tickets/3/messages']);
    expect(addresses).toEqual(['?ticketId=1', '?ticketId=3']);
    await user.click(screen.getByRole('button', { name: /R02-2/ }));
    await heading(2);
    await user.click(screen.getByText('后退'));
    await heading(3);
    await user.click(screen.getByText('前进'));
    await heading(2);
    expect(addresses).toEqual(['?ticketId=1', '?ticketId=3', '?ticketId=2', '?ticketId=3', '?ticketId=2']);
  });


  it('R03: sends clientRequestId on ticket creation and replies, reuses it on retry, and generates fresh IDs after success or ticket switch', async () => {
    const ticketA: Ticket = { ...BASE_TICKET, id: 8101, ticketNo: 'YF-TKT-20260420-8101', title: '幂等工单 A', status: 'IN_PROGRESS' };
    const ticketB: Ticket = { ...BASE_TICKET, id: 8102, ticketNo: 'YF-TKT-20260420-8102', title: '幂等工单 B', status: 'IN_PROGRESS' };

    const createReqIds: string[] = [];
    const portalMsgReqIds: Array<{ ticketId: number; clientRequestId: string }> = [];
    const agentMsgReqIds: Array<{ ticketId: number; clientRequestId: string }> = [];
    let failFirstCreate = true;
    let failFirstPortalMsg = true;

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : {};

      if (url.includes('/unread-counts')) {
        return mockJsonResponse({});
      }
      if (url.includes('/read') && method === 'POST') {
        return mockJsonResponse({ lastReadMessageSeq: 1 });
      }
      if (url.includes('/api/v1/portal/service-categories')) {
        return mockJsonResponse([
          { id: 1, tenantId: 1, categoryCode: 'API_INTEGRATION', name: 'API 集成排障', description: '', sortOrder: 10, active: true },
        ]);
      }
      if (url.includes('/api/v1/portal/tickets') && method === 'POST' && !url.includes('/messages') && !url.includes('/read')) {
        createReqIds.push(String(body.clientRequestId ?? ''));
        if (failFirstCreate) {
          failFirstCreate = false;
          throw new Error('Network timeout after server write');
        }
        return mockJsonResponse({ ...ticketA, id: 8103, ticketNo: 'YF-TKT-20260420-8103', title: String(body.title ?? '') });
      }
      if (url.includes('/api/v1/portal/tickets/8101/messages') && method === 'POST') {
        portalMsgReqIds.push({ ticketId: 8101, clientRequestId: String(body.clientRequestId ?? '') });
        if (failFirstPortalMsg) {
          failFirstPortalMsg = false;
          throw new Error('Response lost');
        }
        return mockJsonResponse({
          id: 900 + portalMsgReqIds.length,
          tenantId: 1,
          ticketId: 8101,
          msgSeq: portalMsgReqIds.length,
          senderType: 'CUSTOMER',
          senderId: 101,
          senderName: '林致远',
          visibility: 'PUBLIC',
          content: String(body.content ?? ''),
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:40:00Z',
        });
      }
      if (url.includes('/api/v1/portal/tickets/8102/messages') && method === 'POST') {
        portalMsgReqIds.push({ ticketId: 8102, clientRequestId: String(body.clientRequestId ?? '') });
        return mockJsonResponse({
          id: 950,
          tenantId: 1,
          ticketId: 8102,
          msgSeq: 1,
          senderType: 'CUSTOMER',
          senderId: 101,
          senderName: '林致远',
          visibility: 'PUBLIC',
          content: String(body.content ?? ''),
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:41:00Z',
        });
      }
      if (url.includes('/api/v1/portal/tickets/') && url.includes('/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/portal/tickets/8101')) return mockJsonResponse(ticketA);
      if (url.includes('/api/v1/portal/tickets/8102')) return mockJsonResponse(ticketB);
      if (url.includes('/api/v1/portal/tickets/8103')) return mockJsonResponse({ ...ticketA, id: 8103 });
      if (url.includes('/api/v1/portal/tickets')) {
        return mockJsonResponse({ items: [ticketA, ticketB], total: 2, page: 1, size: 15 });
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
      if (url.includes('/api/v1/agent/tickets/8101/messages') && method === 'POST') {
        agentMsgReqIds.push({ ticketId: 8101, clientRequestId: String(body.clientRequestId ?? '') });
        return mockJsonResponse({
          id: 960,
          tenantId: 1,
          ticketId: 8101,
          msgSeq: 3,
          senderType: 'AGENT',
          senderId: 103,
          senderName: '陈思源',
          visibility: 'PUBLIC',
          content: String(body.content ?? ''),
          citationsJson: null,
          metadataJson: null,
          createdAt: '2026-04-20T12:42:00Z',
        });
      }
      if (url.includes('/api/v1/agent/tickets/8101/messages')) return mockJsonResponse([]);
      if (url.includes('/api/v1/agent/tickets/8101')) return mockJsonResponse({ ticket: ticketA, events: [] });
      if (url.includes('/api/v1/agent/tickets')) return mockJsonResponse({ items: [ticketA], total: 1, page: 1, size: 20 });
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-customer', YUNFAN_CUSTOMER);
    const { unmount } = renderAppAt('/portal?ticketId=8101');
    const user = userEvent.setup();

    // 1. 建单失败后重试必须复用同一 clientRequestId
    await user.click(await screen.findByRole('button', { name: /新建工单/ }));
    await screen.findByLabelText('问题分类');
    await user.type(screen.getByLabelText('工单标题'), '幂等建单测试');
    await user.type(screen.getByLabelText('详细描述'), '模拟响应丢失重试');
    await user.click(screen.getByRole('button', { name: '提交工单' }));
    await waitFor(() => expect(createReqIds).toHaveLength(1));
    await waitFor(() => expect(screen.getByRole('button', { name: '提交工单' })).not.toBeDisabled());
    await user.click(screen.getByRole('button', { name: '提交工单' }));
    await waitFor(() => expect(createReqIds).toHaveLength(2));
    expect(createReqIds[0]).toBeTruthy();
    expect(createReqIds[1]).toBe(createReqIds[0]);

    // 2. 追问失败重试复用同 ID；成功后再次发送相同文字生成新 ID；换单不沿用旧 ID
    await user.click(await screen.findByRole('button', { name: /YF-TKT-20260420-8101/ }));
    const replyInput = screen.getByPlaceholderText(/输入补充说明或回复坐席/);
    await user.type(replyInput, '收到请核对');
    await user.click(screen.getByRole('button', { name: '发送' }));
    await waitFor(() => expect(portalMsgReqIds).toHaveLength(1));
    await waitFor(() => expect(screen.getByRole('button', { name: '发送' })).not.toBeDisabled());
    await user.click(screen.getByRole('button', { name: '发送' }));
    await waitFor(() => expect(portalMsgReqIds).toHaveLength(2));
    expect(portalMsgReqIds[0].clientRequestId).toBeTruthy();
    expect(portalMsgReqIds[1].clientRequestId).toBe(portalMsgReqIds[0].clientRequestId);

    // 成功后再次发送相同文字 -> 新 ID
    await user.type(replyInput, '收到请核对');
    await user.click(screen.getByRole('button', { name: '发送' }));
    await waitFor(() => expect(portalMsgReqIds).toHaveLength(3));
    expect(portalMsgReqIds[2].clientRequestId).not.toBe(portalMsgReqIds[1].clientRequestId);

    // 切到工单 B 发送相同文字 -> 新 ID
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-8102/ }));
    await user.type(screen.getByPlaceholderText(/输入补充说明或回复坐席/), '收到请核对');
    await user.click(screen.getByRole('button', { name: '发送' }));
    await waitFor(() => expect(portalMsgReqIds).toHaveLength(4));
    expect(portalMsgReqIds[3].ticketId).toBe(8102);
    expect(portalMsgReqIds[3].clientRequestId).not.toBe(portalMsgReqIds[2].clientRequestId);
    unmount();

    // 3. 坐席回复携带非空 clientRequestId
    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');
    expect(await screen.findByRole('heading', { name: '幂等工单 A' })).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText(/输入发送给客户的公开回复/), '坐席确认处理中');
    await user.click(screen.getByRole('button', { name: '发送回复' }));
    await waitFor(() => expect(agentMsgReqIds).toHaveLength(1));
    expect(agentMsgReqIds[0].clientRequestId).toBeTruthy();
  });

  it.each(['agent', 'portal'] as const)('R06b: %s refreshes other tickets without reordering and catches up on reconnect', async (side) => {
    const listeners = new Map<string, (frame: IMessage) => void>();
    let client!: Client;
    vi.spyOn(Client.prototype, 'activate').mockImplementation(function (this: Client) {
      client = this;
      this.onConnect({} as IFrame);
    });
    vi.spyOn(Client.prototype, 'connected', 'get').mockReturnValue(true);
    vi.spyOn(Client.prototype, 'subscribe').mockImplementation((topic, receive) => {
      listeners.set(topic, receive);
      return { id: topic, unsubscribe: () => { listeners.delete(topic); } };
    });
    const items = [1, 2].map((id) => ({
      ...BASE_TICKET, id, ticketNo: 'R06-' + id, title: '工单 ' + id, status: 'IN_PROGRESS',
    }));
    let count = 1;
    const reads: number[] = [];
    const acknowledgements: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const path = new URL(String(input), 'http://localhost').pathname;
      if (path.endsWith('/unread-counts')) return mockJsonResponse({ 1: 0, 2: reads.includes(2) ? 0 : count });
      if (path.endsWith('/2/messages')) return mockJsonResponse([{
        id: 22, ticketId: 2, msgSeq: 6, content: '已加载的追问', senderType: 'CUSTOMER',
        visibility: 'PUBLIC', createdAt: BASE_TICKET.createdAt,
      }]);
      if (path.endsWith('/read')) {
        acknowledgements.push(JSON.parse(String(init?.body)));
        reads.push(Number(path.split('/').at(-2)));
        return mockJsonResponse({ lastReadMessageSeq: count });
      }
      if (path.endsWith('/tickets')) return mockJsonResponse({ items, total: 2, page: 1, size: 15 });
      if (path.endsWith('/bootstrap')) return mockJsonResponse({ mySkillGroups: [], allSkillGroups: [], ticketQueuePreview: [] });
      const match = path.match(/tickets\/(\d+)$/);
      if (match) {
        const ticket = items[Number(match[1]) - 1];
        return mockJsonResponse(side === 'agent' ? { ticket, events: [] } : ticket);
      }
      return mockJsonResponse([]);
    });
    useAuthStore.getState().setSession('test', side === 'agent' ? YUNFAN_AGENT : YUNFAN_CUSTOMER);
    renderAppAt('/' + side + '?ticketId=1');
    const badge = side + '-unread-2';
    expect(await screen.findByTestId(badge)).toHaveTextContent('1');
    const topic = '/topic/tenant/1/' + (side === 'agent' ? 'agent/queue' : 'customer/101/queue');
    expect(listeners.has(topic)).toBe(true);
    for (count = 2; count <= 4; count++) {
      const event = { type: 'UNREAD_CHANGED', ticketId: 2 };
      act(() => listeners.get(topic)!({ body: JSON.stringify(event) } as IMessage));
      await waitFor(() => expect(screen.getByTestId(badge)).toHaveTextContent(String(count)));
    }
    const detailTopic = '/topic/tenant/1/' + (side === 'agent' ? 'agent/' : '') + 'ticket/1';
    act(() => listeners.get(detailTopic)!({ body: JSON.stringify({
      type: 'MESSAGE_CREATED', ticketId: 2, message: { id: 9, ticketId: 2, msgSeq: 9, content: '其他工单消息' },
    }) } as IMessage));
    expect(screen.queryByText('其他工单消息')).not.toBeInTheDocument();
    act(() => client.onWebSocketClose({} as CloseEvent));
    count = 6;
    act(() => client.onConnect({} as IFrame));
    await waitFor(() => expect(screen.getByTestId(badge)).toHaveTextContent('6'));
    expect(reads).not.toContain(2);
    await userEvent.setup().click(screen.getByRole('button', { name: /R06-2/ }));
    await waitFor(() => expect(reads).toContain(2));
    expect(acknowledgements).toEqual([{ lastReadMessageSeq: 6 }]);
    await waitFor(() => expect(screen.queryByTestId(badge)).not.toBeInTheDocument());
  });

  it('R06b: supports supervisor batch handover with per-ticket results and clears unread badge when opening ticket B', async () => {
    const supervisorUser: UserProfile = {
      ...YUNFAN_AGENT,
      userId: 104,
      username: 'supervisor_xu',
      displayName: '许嘉宁',
      role: 'SUPERVISOR',
    };
    const ticketA: Ticket = { ...BASE_TICKET, id: 8201, skillGroupId: 201, assigneeId: 102, ticketNo: 'YF-TKT-8201', title: '工单 A', status: 'IN_PROGRESS' };
    const ticketB: Ticket = { ...BASE_TICKET, id: 8202, skillGroupId: 202, assigneeId: 102, ticketNo: 'YF-TKT-8202', title: '工单 B', status: 'IN_PROGRESS' };
    const readMarked: number[] = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/agent/workspace/bootstrap')) {
        return mockJsonResponse({
          tenantCode: 'yunfan',
          tenantName: '云帆开放平台 SaaS',
          currentAgentStatus: 'ONLINE',
          maxConcurrentTickets: 6,
          mySkillGroups: [],
          allSkillGroups: [{ id: 201, name: '默认组' }, { id: 202, name: '维修组' }],
          ticketQueuePreview: [],
          staffMembers: [
            { id: 103, displayName: '陈思源', agentStatus: 'ONLINE', skillGroupIds: [201, 202], availableCapacity: 1, maxConcurrentTickets: 3 },
            { id: 102, displayName: '原处理人', agentStatus: 'BUSY', skillGroupIds: [202], availableCapacity: 0, maxConcurrentTickets: 2 },
            { id: 105, displayName: '满载组员', agentStatus: 'OFFLINE', skillGroupIds: [202], availableCapacity: 0, maxConcurrentTickets: 1 },
            { id: 106, displayName: '组外主管', agentStatus: 'ONLINE', skillGroupIds: [], availableCapacity: 5, maxConcurrentTickets: 5 },
          ],
        });
      }
      if (url.includes('/api/v1/agent/tickets/unread-counts')) {
        return mockJsonResponse({ '8201': 0, '8202': readMarked.includes(8202) ? 0 : 3 });
      }
      if (url.includes('/api/v1/agent/tickets/8201/read') && method === 'POST') {
        readMarked.push(8201);
        return mockJsonResponse({ lastReadMessageSeq: 1 });
      }
      if (url.includes('/api/v1/agent/tickets/8202/read') && method === 'POST') {
        readMarked.push(8202);
        return mockJsonResponse({ lastReadMessageSeq: 4 });
      }
      if (url.includes('/api/v1/agent/tickets/batch-transfer') && method === 'POST') {
        return mockJsonResponse({
          total: 2,
          succeededCount: 1,
          failedCount: 1,
          results: [
            { ticketId: 8201, success: true, status: 'IN_PROGRESS', assigneeId: 103 },
            { ticketId: 8202, success: false, error: '目标坐席已达最大并发容量' },
          ],
        });
      }
      if (url.includes('/api/v1/agent/tickets/8201/messages') || url.includes('/api/v1/agent/tickets/8202/messages')) {
        return mockJsonResponse(url.includes('8202') ? [{
          id: 23, ticketId: 8202, msgSeq: 3, content: '待办追问', senderType: 'CUSTOMER',
          visibility: 'PUBLIC', createdAt: BASE_TICKET.createdAt,
        }] : []);
      }
      if (url.includes('/api/v1/agent/tickets/8201')) return mockJsonResponse({ ticket: ticketA, events: [] });
      if (url.includes('/api/v1/agent/tickets/8202')) return mockJsonResponse({ ticket: ticketB, events: [] });
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [ticketA, ticketB], total: 2, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-sup', supervisorUser);
    renderAppAt('/agent');
    const user = userEvent.setup();

    // 工单 B 显示未读数 3，点击打开工单 B 后自动调用 /read 清零未读徽章
    expect(await screen.findByTestId('agent-unread-8202')).toHaveTextContent('3');
    await user.click(screen.getByRole('button', { name: /YF-TKT-8202/ }));
    await waitFor(() => expect(readMarked).toContain(8202));
    await waitFor(() => expect(screen.queryByTestId('agent-unread-8202')).not.toBeInTheDocument());

    await user.click(screen.getByRole('button', { name: '转派' }));
    const single = document.querySelector('#transfer-assignee') as HTMLSelectElement;
    expect([...single.options].map((o) => o.value)).toEqual(['', '103', '102', '105']);
    expect(single.options[1]).toHaveTextContent('可用 1/3');
    expect(single.options[2]).toBeEnabled();
    expect(single.options[3]).toBeDisabled();
    await user.selectOptions(single, '102');
    await user.selectOptions(document.querySelector('#transfer-group')!, '201');
    expect(single).toHaveValue('');
    expect(single.options).toHaveLength(2);
    await user.click(screen.getByRole('button', { name: '取消' }));

    // 主管勾选两张单执行批量交接，逐单展示成功与失败明细
    await user.click(screen.getByLabelText('选择工单 YF-TKT-8201'));
    await user.click(screen.getByLabelText('选择工单 YF-TKT-8202'));
    await user.click(screen.getByRole('button', { name: '批量交接' }));
    const batch = document.querySelector('#batch-assignee') as HTMLSelectElement;
    expect([...batch.options].map((o) => o.value)).toEqual(['', '103']);
    await user.selectOptions(batch, '103');
    expect(screen.getByText(/需新增 2 单，仅剩 1 个名额/)).toBeInTheDocument();
    await user.selectOptions(document.querySelector('#batch-group')!, '202');
    expect(batch).toHaveValue('');
    expect(batch.options).toHaveLength(4);
    await user.selectOptions(batch, '103');
    await user.click(screen.getByRole('button', { name: '确认批量交接' }));

    expect(await screen.findByText(/成功 1 \/ 失败 1/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '确认批量交接' })).not.toBeInTheDocument();
    expect(screen.getByText(/工单 #8201：交接成功/)).toBeInTheDocument();
    expect(screen.getByText(/工单 #8202：失败：目标坐席已达最大并发容量/)).toBeInTheDocument();
  });
});
