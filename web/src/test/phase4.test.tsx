import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { CopilotDraftPanel } from '../components/CopilotDraftPanel';
import { useAuthStore } from '../store/authStore';
import type { Ticket, ToolApprovalRequest, UserProfile } from '../types/api';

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

const YUNFAN_SUPERVISOR: UserProfile = {
  userId: 106,
  tenantId: 1,
  tenantCode: 'yunfan',
  tenantName: '云帆开放平台 SaaS',
  username: 'supervisor_xu',
  email: 'xu.sup@yunfan.io',
  displayName: '许嘉宁 (主管)',
  role: 'SUPERVISOR',
  agentStatus: 'ONLINE',
  skillGroups: ['YF_SEC_L2'],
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
  skillGroups: ['YF_BILLING'],
};

const REFUND_TICKET: Ticket = {
  id: 7001,
  tenantId: 1,
  ticketNo: 'YF-TKT-20260420-7001',
  title: '订单 YF-ORD-20260401-001 申请退款 500 元',
  description: '请帮我给订单 YF-ORD-20260401-001 退款 50000 分',
  category: 'BILLING_REFUND',
  status: 'WAITING_APPROVAL',
  priority: 'P2',
  ownerMode: 'AI_AUTO',
  assignmentEpoch: 1,
  version: 1,
  customerId: 101,
  customerName: '林致远 (极光数科)',
  customerEmail: 'lin@acme-tech.cn',
  assigneeId: null,
  assigneeName: null,
  skillGroupId: 202,
  skillGroupName: '账单发票与退款组',
  tagsJson: '[]',
  handoffBriefJson: null,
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

const PENDING_APPROVAL: ToolApprovalRequest = {
  id: 501,
  tenantId: 1,
  ticketId: 7001,
  ticketNo: 'YF-TKT-20260420-7001',
  ticketTitle: REFUND_TICKET.title,
  threadId: 'hitl-idem-7001',
  toolName: 'refund_order',
  argsJson: JSON.stringify({ orderNo: 'YF-ORD-20260401-001', amountCents: 50000, reason: '重复下单退款' }),
  riskLevel: 'L2_HIGH_WRITE',
  status: 'PENDING',
  idempotencyKey: 'idem-7001-refund',
  requestedBy: 'AI_ENGINE',
  reviewerId: null,
  reviewerName: null,
  reviewComment: null,
  executionResultJson: null,
  reviewedAt: null,
  executedAt: null,
  createdAt: '2026-04-20T11:01:00Z',
  updatedAt: '2026-04-20T11:01:00Z',
};

describe('Phase 4 HITL Approval Panel & Copilot SSE Draft Panel', () => {
  it('renders HITL approval card with role-gated actions for SUPERVISOR vs read-only for AGENT', async () => {
    let currentApproval: ToolApprovalRequest = { ...PENDING_APPROVAL };

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/api/v1/agent/workspace/bootstrap')) {
        return mockJsonResponse({
          tenantCode: 'yunfan',
          tenantName: '云帆开放平台 SaaS',
          currentAgentStatus: 'ONLINE',
          maxConcurrentTickets: 8,
          mySkillGroups: [],
          allSkillGroups: [],
          ticketQueuePreview: [],
        });
      }
      if (url.includes('/api/v1/agent/approvals/501/approve') && init?.method === 'POST') {
        currentApproval = {
          ...currentApproval,
          status: 'EXECUTED',
          reviewerId: 106,
          reviewerName: '许嘉宁 (主管)',
          reviewComment: '核实无误批准退款',
          executionResultJson: JSON.stringify({ orderNo: 'YF-ORD-20260401-001', refundedThisTimeCents: 50000 }),
        };
        return mockJsonResponse({
          approval: currentApproval,
          resumePending: false,
          resumeMessage: '审批已通过并已自动完成幂等执行',
        });
      }
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([currentApproval]);
      }
      if (url.includes('/api/v1/agent/tickets/7001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001')) {
        return mockJsonResponse({ ticket: REFUND_TICKET, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [REFUND_TICKET], total: 1, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    // 1. AGENT sees read-only hint and NO approve button
    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    const { unmount } = renderAppAt('/agent');

    expect(await screen.findByText('HITL 高危工具审批')).toBeInTheDocument();
    expect(await screen.findByText(/需主管\/管理员审批/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /批准并恢复执行/ })).not.toBeInTheDocument();
    unmount();

    // 2. SUPERVISOR sees approve/reject buttons and clicking approve refreshes status to EXECUTED
    useAuthStore.getState().setSession('token-sup', YUNFAN_SUPERVISOR);
    renderAppAt('/agent');

    const approveBtn = await screen.findByRole('button', { name: /批准并恢复执行/ });
    expect(approveBtn).toBeInTheDocument();
    const user = userEvent.setup();
    await user.type(screen.getByPlaceholderText(/输入审批意见/), '核实无误批准退款');
    await user.click(approveBtn);

    expect(await screen.findByText('EXECUTED')).toBeInTheDocument();
    expect(await screen.findByText(/审批已通过并已自动完成幂等执行/)).toBeInTheDocument();
  });

  it('streams Copilot SSE draft chunks with citations and fills middle composer on click', async () => {
    const sseFrames = [
      `event: citations\ndata: ${JSON.stringify([
        {
          label: 'C1',
          docCode: 'YF-BILL-001',
          docTitle: '云帆订单部分退款与红字专票规则',
          snippet: '部分退款审批通过后 1-3 个工作日退回原支付渠道。',
          score: 0.93,
        },
      ])}\n\n`,
      `event: token\ndata: ${JSON.stringify({ delta: '您好，已核实您的订单退款申请，' })}\n\n`,
      `event: token\ndata: ${JSON.stringify({ delta: '预计 3 个工作日内退回原支付渠道 [C1]。' })}\n\n`,
      `event: meta\ndata: ${JSON.stringify({
        summary: '已检索本租户退款规则并生成草稿',
        suggestedTags: ['BILLING_REFUND', '账单退款'],
        traceId: 'cp-demo-1234',
      })}\n\n`,
      `event: done\ndata: ${JSON.stringify({ status: 'OK' })}\n\n`,
    ];

    let capturedMetaBody: unknown = null;

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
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
      if (url.includes('/api/v1/agent/tickets/7001/meta') && init?.method === 'PATCH') {
        capturedMetaBody = JSON.parse(String(init.body));
        return mockJsonResponse({ ...REFUND_TICKET, tagsJson: JSON.stringify(['账单退款']) });
      }
      if (url.includes('/api/v1/agent/tickets/7001/copilot/draft/stream')) {
        const encoder = new TextEncoder();
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            for (const frame of sseFrames) {
              controller.enqueue(encoder.encode(frame));
            }
            controller.close();
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' },
        });
      }
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001')) {
        return mockJsonResponse({ ticket: REFUND_TICKET, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [REFUND_TICKET], total: 1, page: 1, size: 50 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    const user = userEvent.setup();
    const generateBtn = await screen.findByRole('button', { name: /生成 AI 草稿/ });
    await user.click(generateBtn);

    const preview = await screen.findByTestId('copilot-draft-preview');
    expect(preview).toHaveTextContent('您好，已核实您的订单退款申请，预计 3 个工作日内退回原支付渠道 [C1]。');
    expect(await screen.findByRole('button', { name: /\[C1\]/ })).toBeInTheDocument();
    expect(screen.getByText('#账单退款')).toBeInTheDocument();

    await user.click(screen.getByText('#账单退款'));
    expect(capturedMetaBody).toEqual({ tags: ['账单退款'] });

    await user.click(screen.getByRole('button', { name: /一键填入回复框/ }));
    const composer = screen.getByPlaceholderText(/输入发送给客户的公开回复/) as HTMLTextAreaElement;
    expect(composer.value).toBe('您好，已核实您的订单退款申请，预计 3 个工作日内退回原支付渠道 [C1]。');
  });

  it('ignores late Copilot SSE chunks after switching tickets', async () => {
    const secondTicket: Ticket = {
      ...REFUND_TICKET,
      id: 7002,
      ticketNo: 'YF-TKT-20260420-7002',
      title: '工单 7002：独立咨询单',
    };

    let pushLateChunk!: () => void;
    const encoder = new TextEncoder();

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
      if (url.includes('/api/v1/agent/tickets/7001/copilot/draft/stream')) {
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(
              encoder.encode(`event: token\ndata: ${JSON.stringify({ delta: '7001首段草稿' })}\n\n`),
            );
            pushLateChunk = () => {
              controller.enqueue(
                encoder.encode(`event: token\ndata: ${JSON.stringify({ delta: '7001迟到草稿' })}\n\n`),
              );
              controller.close();
            };
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' },
        });
      }
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001/messages') || url.includes('/api/v1/agent/tickets/7002/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001')) {
        return mockJsonResponse({ ticket: REFUND_TICKET, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets/7002')) {
        return mockJsonResponse({ ticket: secondTicket, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [REFUND_TICKET, secondTicket], total: 2, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    renderAppAt('/agent');

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /生成 AI 草稿/ }));
    expect(await screen.findByTestId('copilot-draft-preview')).toHaveTextContent('7001首段草稿');

    // Switch to ticket 7002 before late chunk arrives
    await user.click(screen.getByRole('button', { name: /YF-TKT-20260420-7002/ }));
    expect(await screen.findByRole('heading', { name: secondTicket.title })).toBeInTheDocument();

    // Emit late chunk from 7001 stream
    pushLateChunk();
    await new Promise((r) => setTimeout(r, 30));

    expect(screen.queryByTestId('copilot-draft-preview')).not.toBeInTheDocument();
    expect(screen.queryByText(/7001迟到草稿/)).not.toBeInTheDocument();
  });

  it('R05: disables Copilot draft in HUMAN_ONLY mode while preserving login and agent reply editing', async () => {
    let copilotCalled = false;
    const sentReplyBodies: Array<Record<string, unknown>> = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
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
          capabilities: {
            deploymentMode: 'HUMAN_ONLY',
            autoAiAllowed: false,
            copilotDraftAllowed: false,
          },
        });
      }
      if (url.includes('/copilot/draft/stream')) {
        copilotCalled = true;
        return mockJsonResponse(null, 409);
      }
      if (url.includes('/api/v1/agent/tickets/7001/messages') && init?.method === 'POST') {
        const parsed = JSON.parse(String(init.body)) as Record<string, unknown>;
        sentReplyBodies.push(parsed);
        return mockJsonResponse({
          id: 9001,
          ticketId: 7001,
          msgSeq: 2,
          senderType: 'AGENT',
          senderName: '陈思源',
          visibility: 'PUBLIC',
          content: parsed.content,
          createdAt: '2026-04-20T11:35:00Z',
        });
      }
      if (url.includes('/api/v1/agent/tickets/7001/messages')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001/read') && init?.method === 'POST') {
        return mockJsonResponse(null);
      }
      if (url.includes('/api/v1/agent/tickets/unread-counts')) {
        return mockJsonResponse({ '7001': 0 });
      }
      if (url.includes('/api/v1/agent/approvals')) {
        return mockJsonResponse([]);
      }
      if (url.includes('/api/v1/agent/tickets/7001')) {
        return mockJsonResponse({ ticket: REFUND_TICKET, events: [] });
      }
      if (url.includes('/api/v1/agent/tickets')) {
        return mockJsonResponse({ items: [REFUND_TICKET], total: 1, page: 1, size: 20 });
      }
      return mockJsonResponse(null, 404);
    });

    useAuthStore.getState().setSession('token-agent-human', YUNFAN_AGENT);
    renderAppAt('/agent');

    const notice = await screen.findByTestId('copilot-disabled-notice');
    expect(notice).toHaveTextContent('HUMAN_ONLY');
    const disabledBtn = screen.getByRole('button', { name: /生成 AI 草稿（当前模式不可用）/ });
    expect(disabledBtn).toBeDisabled();

    // Agent can still edit and send a manual reply without losing login or draft
    const user = userEvent.setup();
    const replyBox = screen.getByPlaceholderText(/输入发送给客户的公开回复/);
    await user.type(replyBox, '纯人工模式下的手工回复内容');
    expect(replyBox).toHaveValue('纯人工模式下的手工回复内容');
    await user.click(screen.getByRole('button', { name: /发送回复/ }));

    expect(sentReplyBodies[0]?.content).toBe('纯人工模式下的手工回复内容');
    expect(copilotCalled).toBe(false);
    expect(useAuthStore.getState().token).toBe('token-agent-human');
  });

  it('R05: distinguishes 409 capability conflict (stays logged in, keeps draft) from 401 session expired', async () => {
    const { streamAgentCopilotDraft } = await import('../api/endpoints');

    // 1. 409 CONFLICT must NOT clear session
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          code: 'CONFLICT',
          message: '当前部署模式(HUMAN_ONLY)未启用 AI 坐席草稿能力',
          data: null,
          timestamp: new Date().toISOString(),
        }),
        { status: 409, headers: { 'Content-Type': 'application/json' } },
      ),
    );
    useAuthStore.getState().setSession('token-still-valid', YUNFAN_AGENT);
    let capturedError = '';
    await streamAgentCopilotDraft(7001, '', {
      onError: (msg) => {
        capturedError = msg;
      },
    });
    expect(capturedError).toContain('HUMAN_ONLY');
    expect(useAuthStore.getState().token).toBe('token-still-valid');

    // 2. 401 UNAUTHORIZED clears session
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          code: 'UNAUTHORIZED',
          message: '未登录或登录状态已失效',
          data: null,
          timestamp: new Date().toISOString(),
        }),
        { status: 401, headers: { 'Content-Type': 'application/json' } },
      ),
    );
    let capturedAuthError = '';
    await streamAgentCopilotDraft(7001, '', {
      onError: (msg) => {
        capturedAuthError = msg;
      },
    });
    expect(capturedAuthError).toContain('登录状态已过期');
    expect(useAuthStore.getState().token).toBeNull();
  });

  it('disables fill button when Copilot stream emits error mid-draft and labels stopped draft as incomplete', async () => {
    const encoder = new TextEncoder();
    const onFillReply = vi.fn();

    // 1. Mid-stream error keeps partial preview but disables fill button
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(encoder.encode(`event: token\ndata: ${JSON.stringify({ delta: '半截草稿内容' })}\n\n`));
            controller.enqueue(encoder.encode(`event: error\ndata: ${JSON.stringify({ message: '上游模型超时' })}\n\n`));
            controller.close();
          },
        }),
        { status: 200, headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } },
      ),
    );

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    const { unmount } = render(<CopilotDraftPanel ticketId={7001} onFillReply={onFillReply} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole('button', { name: /生成 AI 草稿/ }));
    expect(await screen.findByTestId('copilot-draft-preview')).toHaveTextContent('半截草稿内容');
    expect(await screen.findByText('上游模型超时')).toBeInTheDocument();
    const errorFillBtn = screen.getByRole('button', { name: /草稿未完成（不可直接填入）/ });
    expect(errorFillBtn).toBeDisabled();
    unmount();

    // 2. Manual stop allows filling with explicit incomplete label
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(encoder.encode(`event: token\ndata: ${JSON.stringify({ delta: '手动停止前草稿' })}\n\n`));
          },
        }),
        { status: 200, headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } },
      ),
    );

    render(<CopilotDraftPanel ticketId={7001} onFillReply={onFillReply} />);
    await user.click(screen.getByRole('button', { name: /生成 AI 草稿/ }));
    expect(await screen.findByTestId('copilot-draft-preview')).toHaveTextContent('手动停止前草稿');
    expect(screen.getByRole('button', { name: /一键填入回复框/ })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: /停止生成/ }));
    const stoppedFillBtn = await screen.findByRole('button', { name: /填入未完成草稿/ });
    expect(stoppedFillBtn).toBeEnabled();
    await user.click(stoppedFillBtn);
    expect(onFillReply).toHaveBeenCalledWith('手动停止前草稿', 7001);
  });

  it('marks draft as error when Copilot stream ends unexpectedly without done event', async () => {
    const encoder = new TextEncoder();
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(encoder.encode(`event: token\ndata: ${JSON.stringify({ delta: '被截断草稿' })}\n\n`));
            controller.close();
          },
        }),
        { status: 200, headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } },
      ),
    );

    useAuthStore.getState().setSession('token-agent', YUNFAN_AGENT);
    render(<CopilotDraftPanel ticketId={7001} onFillReply={vi.fn()} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole('button', { name: /生成 AI 草稿/ }));
    expect(await screen.findByTestId('copilot-draft-preview')).toHaveTextContent('被截断草稿');
    expect(await screen.findByText('流式连接提前结束，草稿可能不完整')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /草稿未完成（不可直接填入）/ })).toBeDisabled();
  });
});
