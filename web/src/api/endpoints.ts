import { apiRequest } from './client';
import { useAuthStore } from '../store/authStore';
import type {
  AdminBootstrapResponse,
  AgentBootstrapResponse,
  AgentStatus,
  AgentTicketDetailResponse,
  AiTraceSpan,
  ApprovalDecisionResponse,
  ApproveFaqDraftResult,
  CitationItem,
  CopilotMetaEvent,
  DashboardAnalyticsResponse,
  EvalRunRecord,
  KbArticlePageResponse,
  KbDocMutationResult,
  KbDocument,
  KbFaqDraft,
  KbSyncResult,
  LoginRequest,
  LoginResponse,
  QaAuditPageResponse,
  RoutingRule,
  SlaPolicy,
  TenantPublicDto,
  Ticket,
  TicketMessage,
  TicketPageResponse,
  ToolApprovalRequest,
} from '../types/api';

export function fetchActiveTenants(): Promise<TenantPublicDto[]> {
  return apiRequest<TenantPublicDto[]>('/api/v1/auth/tenants', {
    method: 'GET',
    skipAuth: true,
  });
}

export function loginWithPassword(payload: LoginRequest): Promise<LoginResponse> {
  return apiRequest<LoginResponse>('/api/v1/auth/login', {
    method: 'POST',
    body: payload,
    skipAuth: true,
  });
}

export function fetchPortalKbArticles(params: {
  category?: string;
  keyword?: string;
  page?: number;
  size?: number;
}): Promise<KbArticlePageResponse> {
  const query = new URLSearchParams();
  if (params.category) query.set('category', params.category);
  if (params.keyword) query.set('keyword', params.keyword);
  if (params.page) query.set('page', String(params.page));
  if (params.size) query.set('size', String(params.size));
  const qs = query.toString();
  return apiRequest<KbArticlePageResponse>(`/api/v1/portal/kb/articles${qs ? `?${qs}` : ''}`);
}

export function fetchPortalKbArticleDetail(id: number): Promise<KbDocument> {
  return apiRequest<KbDocument>(`/api/v1/portal/kb/articles/${id}`);
}

export interface ServiceCategoryItem {
  id: number;
  categoryCode: string;
  name: string;
  description?: string;
  sortOrder: number;
  active: boolean;
}

export function fetchPortalServiceCategories(): Promise<ServiceCategoryItem[]> {
  return apiRequest<ServiceCategoryItem[]>('/api/v1/portal/service-categories');
}

// Portal Tickets (Phase 2)
export function createPortalTicket(payload: {
  title: string;
  description: string;
  category: string;
  priority?: string;
  requestHuman?: boolean;
  clientRequestId?: string;
}): Promise<Ticket> {
  return apiRequest<Ticket>('/api/v1/portal/tickets', {
    method: 'POST',
    body: payload,
  });
}

export function fetchPortalTickets(params?: {
  status?: string;
  page?: number;
  size?: number;
}): Promise<TicketPageResponse> {
  const query = new URLSearchParams();
  if (params?.status) query.set('status', params.status);
  if (params?.page) query.set('page', String(params.page));
  if (params?.size) query.set('size', String(params.size));
  const qs = query.toString();
  return apiRequest<TicketPageResponse>(`/api/v1/portal/tickets${qs ? `?${qs}` : ''}`);
}

export function fetchPortalTicketDetail(id: number): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/portal/tickets/${id}`);
}

export function fetchPortalTicketMessages(id: number, afterSeq = 0): Promise<TicketMessage[]> {
  return apiRequest<TicketMessage[]>(`/api/v1/portal/tickets/${id}/messages?afterSeq=${afterSeq}`);
}

export function sendPortalTicketMessage(
  id: number,
  content: string,
  clientRequestId?: string,
): Promise<TicketMessage> {
  return apiRequest<TicketMessage>(`/api/v1/portal/tickets/${id}/messages`, {
    method: 'POST',
    body: clientRequestId ? { content, clientRequestId } : { content },
  });
}

export function reopenPortalTicket(id: number): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/portal/tickets/${id}/reopen`, { method: 'POST' });
}

export function closePortalTicket(id: number): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/portal/tickets/${id}/close`, { method: 'POST' });
}

export function submitPortalCsat(id: number, score: number, comment?: string): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/portal/tickets/${id}/csat`, {
    method: 'POST',
    body: { score, comment },
  });
}

// Agent Workspace (Phase 1 + Phase 2)
export function fetchAgentBootstrap(): Promise<AgentBootstrapResponse> {
  return apiRequest<AgentBootstrapResponse>('/api/v1/agent/workspace/bootstrap');
}

export function renewAgentPresence(): Promise<{ agentStatus: AgentStatus; dispatched: number }> {
  return apiRequest('/api/v1/agent/heartbeat', { method: 'POST', signal: AbortSignal.timeout(12000) });
}

export function updateMyAgentStatus(status: AgentStatus): Promise<{ agentStatus: AgentStatus }> {
  return apiRequest<{ agentStatus: AgentStatus }>('/api/v1/agent/status', {
    method: 'PATCH',
    body: { status },
  });
}

export function fetchAgentTickets(params?: {
  handoverFrom?: number;
  tab?: string;
  status?: string;
  priority?: string;
  keyword?: string;
  page?: number;
  size?: number;
}): Promise<TicketPageResponse> {
  const query = new URLSearchParams();
  if (params?.handoverFrom) query.set('handoverFrom', String(params.handoverFrom));
  if (params?.tab) query.set('tab', params.tab);
  if (params?.status) query.set('status', params.status);
  if (params?.priority) query.set('priority', params.priority);
  if (params?.keyword) query.set('keyword', params.keyword);
  if (params?.page) query.set('page', String(params.page));
  if (params?.size) query.set('size', String(params.size));
  const qs = query.toString();
  return apiRequest<TicketPageResponse>(`/api/v1/agent/tickets${qs ? `?${qs}` : ''}`);
}

export function fetchAgentTicketDetail(id: number): Promise<AgentTicketDetailResponse> {
  return apiRequest<AgentTicketDetailResponse>(`/api/v1/agent/tickets/${id}`);
}

export function fetchAgentTicketMessages(id: number, afterSeq = 0): Promise<TicketMessage[]> {
  return apiRequest<TicketMessage[]>(`/api/v1/agent/tickets/${id}/messages?afterSeq=${afterSeq}`);
}

export function fetchAgentTicketTraces(id: number): Promise<AiTraceSpan[]> {
  return apiRequest<AiTraceSpan[]>(`/api/v1/agent/tickets/${id}/traces`);
}

export function sendAgentTicketMessage(
  id: number,
  payload: {
    visibility: 'PUBLIC' | 'INTERNAL_NOTE';
    content: string;
    waitCustomer?: boolean;
    clientRequestId?: string;
  },
): Promise<TicketMessage> {
  return apiRequest<TicketMessage>(`/api/v1/agent/tickets/${id}/messages`, {
    method: 'POST',
    body: payload,
  });
}

export function claimAgentTicket(id: number, version: number): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${id}/claim`, {
    method: 'POST',
    body: { version },
  });
}

export function takeoverAgentTicket(id: number): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${id}/takeover`, {
    method: 'POST',
  });
}

export function transferAgentTicket(
  id: number,
  payload: { expectedAssigneeId?: number; targetSkillGroupId: number; targetAssigneeId?: number | null; reason?: string },
): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${id}/transfer`, {
    method: 'POST',
    body: payload,
  });
}

export function resolveAgentTicket(id: number, resolutionNote?: string): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${id}/resolve`, {
    method: 'POST',
    body: { resolutionNote },
  });
}

export function closeAgentTicket(id: number, closeReason?: string): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${id}/close`, {
    method: 'POST',
    body: { closeReason },
  });
}

export function fetchAdminBootstrap(): Promise<AdminBootstrapResponse> {
  return apiRequest<AdminBootstrapResponse>('/api/v1/admin/bootstrap');
}

// Phase 4: HITL Approvals & Agent Copilot SSE
export function fetchAgentApprovals(params?: {
  status?: string;
  ticketId?: number;
}): Promise<ToolApprovalRequest[]> {
  const query = new URLSearchParams();
  if (params?.status) query.set('status', params.status);
  if (params?.ticketId !== undefined) query.set('ticketId', String(params.ticketId));
  const qs = query.toString();
  return apiRequest<ToolApprovalRequest[]>(`/api/v1/agent/approvals${qs ? `?${qs}` : ''}`);
}

export function approveAgentApproval(id: number, comment?: string): Promise<ApprovalDecisionResponse> {
  return apiRequest<ApprovalDecisionResponse>(`/api/v1/agent/approvals/${id}/approve`, {
    method: 'POST',
    body: { comment: comment ?? '' },
  });
}

export function rejectAgentApproval(id: number, comment?: string): Promise<ApprovalDecisionResponse> {
  return apiRequest<ApprovalDecisionResponse>(`/api/v1/agent/approvals/${id}/reject`, {
    method: 'POST',
    body: { comment: comment ?? '' },
  });
}

export function retryResumeAgentApproval(id: number): Promise<ApprovalDecisionResponse> {
  return apiRequest<ApprovalDecisionResponse>(`/api/v1/agent/approvals/${id}/retry-resume`, {
    method: 'POST',
  });
}

export interface CopilotStreamHandlers {
  onCitations?: (citations: CitationItem[]) => void;
  onToken?: (delta: string) => void;
  onMeta?: (meta: CopilotMetaEvent) => void;
  onDone?: () => void;
  onError?: (message: string) => void;
}

export async function streamAgentCopilotDraft(
  ticketId: number,
  agentHint: string,
  handlers: CopilotStreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const token = useAuthStore.getState().token;
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    Accept: 'text/event-stream, application/json',
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  const response = await fetch(`/api/v1/agent/tickets/${ticketId}/copilot/draft/stream`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ agentHint }),
    signal,
  });

  if (response.status === 401) {
    useAuthStore.getState().clearSession();
    handlers.onError?.('登录状态已过期，请重新登录');
    return;
  }

  if (!response.ok) {
    let errMsg = `AI Copilot 请求失败 (${response.status})`;
    try {
      const json = (await response.json()) as { message?: string };
      if (json?.message) errMsg = json.message;
    } catch {
      // ignore
    }
    handlers.onError?.(errMsg);
    return;
  }

  if (!response.body) {
    handlers.onError?.('浏览器不支持流式响应');
    return;
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';

  const dispatchFrame = (rawFrame: string) => {
    const lines = rawFrame.split(/\r?\n/);
    let eventName = 'message';
    const dataLines: string[] = [];
    for (const line of lines) {
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trim());
      }
    }
    if (dataLines.length === 0) return;
    const dataStr = dataLines.join('\n');
    try {
      const parsed = JSON.parse(dataStr) as Record<string, unknown>;
      if (eventName === 'citations') {
        handlers.onCitations?.(parsed as unknown as CitationItem[]);
      } else if (eventName === 'token') {
        if (typeof parsed.delta === 'string') {
          handlers.onToken?.(parsed.delta);
        }
      } else if (eventName === 'meta') {
        handlers.onMeta?.(parsed as unknown as CopilotMetaEvent);
      } else if (eventName === 'error') {
        handlers.onError?.(typeof parsed.message === 'string' ? parsed.message : '流式生成失败');
      } else if (eventName === 'done') {
        handlers.onDone?.();
      }
    } catch {
      // ignore malformed frame
    }
  };

  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const parts = buffer.split(/\r?\n\r?\n/);
    buffer = parts.pop() ?? '';
    for (const raw of parts) {
      const frame = raw.trim();
      if (frame) dispatchFrame(frame);
    }
  }
  const rest = buffer.trim();
  if (rest) {
    dispatchFrame(rest);
  }
}

export function updateAgentTicketMeta(
  ticketId: number,
  payload: { priority?: string; tags?: string[] },
): Promise<Ticket> {
  return apiRequest<Ticket>(`/api/v1/agent/tickets/${ticketId}/meta`, {
    method: 'PATCH',
    body: payload,
  });
}

// Phase 5: Admin Analytics, QA Audits, KB & FAQ Self-Growth, Policy Editing
export function fetchAdminAnalyticsDashboard(): Promise<DashboardAnalyticsResponse> {
  return apiRequest<DashboardAnalyticsResponse>('/api/v1/admin/analytics/dashboard');
}

export function fetchAdminQaAudits(params?: {
  redFlagOnly?: boolean;
  page?: number;
  size?: number;
}): Promise<QaAuditPageResponse> {
  const query = new URLSearchParams();
  if (params?.redFlagOnly !== undefined) query.set('redFlagOnly', String(params.redFlagOnly));
  if (params?.page) query.set('page', String(params.page));
  if (params?.size) query.set('size', String(params.size));
  const qs = query.toString();
  return apiRequest<QaAuditPageResponse>(`/api/v1/admin/qa/audits${qs ? `?${qs}` : ''}`);
}

export function triggerAdminTicketQa(ticketId: number): Promise<{ triggered: boolean; message: string }> {
  return apiRequest<{ triggered: boolean; message: string }>(`/api/v1/admin/qa/tickets/${ticketId}/trigger`, {
    method: 'POST',
  });
}

export function fetchAdminKbDocuments(params?: {
  category?: string;
  keyword?: string;
  status?: string;
  sourceType?: string;
  page?: number;
  size?: number;
}): Promise<KbArticlePageResponse> {
  const query = new URLSearchParams();
  if (params?.category) query.set('category', params.category);
  if (params?.keyword) query.set('keyword', params.keyword);
  if (params?.status) query.set('status', params.status);
  if (params?.sourceType) query.set('sourceType', params.sourceType);
  if (params?.page) query.set('page', String(params.page));
  if (params?.size) query.set('size', String(params.size));
  const qs = query.toString();
  return apiRequest<KbArticlePageResponse>(`/api/v1/admin/kb/documents${qs ? `?${qs}` : ''}`);
}

export function createAdminKbDocument(payload: {
  docCode?: string;
  title: string;
  category: string;
  summary?: string;
  content: string;
  tags?: string[];
  status?: string;
}): Promise<KbDocMutationResult> {
  return apiRequest<KbDocMutationResult>('/api/v1/admin/kb/documents', {
    method: 'POST',
    body: payload,
  });
}

export function updateAdminKbDocument(
  id: number,
  payload: {
    title: string;
    category: string;
    summary?: string;
    content: string;
    tags?: string[];
  },
): Promise<KbDocMutationResult> {
  return apiRequest<KbDocMutationResult>(`/api/v1/admin/kb/documents/${id}`, {
    method: 'PUT',
    body: payload,
  });
}

export function updateAdminKbDocumentStatus(id: number, status: string): Promise<KbDocMutationResult> {
  return apiRequest<KbDocMutationResult>(`/api/v1/admin/kb/documents/${id}/status`, {
    method: 'PATCH',
    body: { status },
  });
}

export function syncAdminTenantKb(): Promise<KbSyncResult> {
  return apiRequest<KbSyncResult>('/api/v1/admin/kb/sync', { method: 'POST' });
}

export function fetchAdminFaqDrafts(status?: string): Promise<KbFaqDraft[]> {
  const qs = status ? `?status=${encodeURIComponent(status)}` : '';
  return apiRequest<KbFaqDraft[]>(`/api/v1/admin/kb/faq-drafts${qs}`);
}

export function approveAdminFaqDraft(
  id: number,
  payload?: { title?: string; category?: string; answer?: string },
): Promise<ApproveFaqDraftResult> {
  return apiRequest<ApproveFaqDraftResult>(`/api/v1/admin/kb/faq-drafts/${id}/approve`, {
    method: 'POST',
    body: payload ?? {},
  });
}

export function rejectAdminFaqDraft(id: number): Promise<KbFaqDraft> {
  return apiRequest<KbFaqDraft>(`/api/v1/admin/kb/faq-drafts/${id}/reject`, {
    method: 'POST',
  });
}

export function updateAdminSlaPolicy(
  id: number,
  payload: {
    firstResponseMinutes: number;
    resolveMinutes: number;
    warnRatio: number;
    active: boolean;
  },
): Promise<SlaPolicy> {
  return apiRequest<SlaPolicy>(`/api/v1/admin/sla-policies/${id}`, {
    method: 'PUT',
    body: payload,
  });
}

export function updateAdminRoutingRule(
  id: number,
  payload: {
    defaultPriority?: string;
    autoAiEnabled?: boolean;
    active?: boolean;
  },
): Promise<RoutingRule> {
  return apiRequest<RoutingRule>(`/api/v1/admin/routing-rules/${id}`, {
    method: 'PATCH',
    body: payload,
  });
}

export function fetchAdminEvalRuns(limit = 10): Promise<EvalRunRecord[]> {
  return apiRequest<EvalRunRecord[]>(`/api/v1/admin/eval/runs?limit=${limit}`);
}

// ===================== R06a/b/c & R07: Org, Catalog, Batch Handover, Unread, Supervisor Todo & Operations Report =====================

export interface StaffInvitation {
  id: number;
  username: string;
  token: string;
  expiresAt: string;
}

export function issueInvitation(data: Omit<Parameters<typeof createAdminUser>[0], 'password'> | number) {
  return typeof data === 'number'
    ? apiRequest<StaffInvitation>(`/api/v1/admin/invitations/${data}`, { method: 'POST' })
    : apiRequest<StaffInvitation>('/api/v1/admin/invitations', { method: 'POST', body: data });
}

export function revokeInvitation(id: number) {
  return apiRequest<boolean>(`/api/v1/admin/invitations/${id}`, { method: 'DELETE' });
}

export function activateInvitation(token: string, password: string) {
  return apiRequest<LoginResponse>('/api/v1/auth/activate', {
    method: 'POST', skipAuth: true, body: { token, password },
  });
}

export interface AdminUserItem {
  invitationStatus?: 'PENDING' | 'REVOKED' | 'EXPIRED' | null;
  id: number;
  tenantId: number;
  username: string;
  email: string;
  displayName: string;
  role: string;
  agentStatus: string;
  maxConcurrentTickets: number;
  active: boolean;
  activeTickets: number;
  createdAt?: string;
}

export interface AdminUserPageResponse {
  items: AdminUserItem[];
  total: number;
  page: number;
  size: number;
}

export interface AdminSkillGroupMember {
  userId: number;
  username: string;
  displayName: string;
  role: string;
  agentStatus: string;
  active: boolean;
  maxConcurrentTickets: number;
  priorityWeight: number;
  currentLoad: number;
}

export interface AdminSkillGroupItem {
  id: number;
  tenantId: number;
  groupCode: string;
  name: string;
  description: string;
  tier: number;
  escalationGroupId: number | null;
  activeTicketCount: number;
  members: AdminSkillGroupMember[];
}

export interface RoutingDryRunResult {
  matched: boolean;
  matchReason: string;
  ruleId?: number | null;
  ruleName?: string | null;
  targetSkillGroupId?: number | null;
  targetSkillGroupName?: string | null;
  defaultPriority?: string;
  autoAiEnabled?: boolean;
}

export interface BatchTransferItemResult {
  ticketId: number;
  success: boolean;
  status?: string;
  assigneeId?: number | null;
  error?: string;
}

export interface BatchTransferResult {
  total: number;
  succeededCount: number;
  failedCount: number;
  results: BatchTransferItemResult[];
}

export interface ApprovalPageResponse {
  items: Array<
    ToolApprovalRequest & {
      ticketNo?: string;
      ticketTitle?: string;
    }
  >;
  total: number;
  pendingCount: number;
  page: number;
  size: number;
}

export interface UnauditedTicketItem {
  qaStatus: 'NOT_RUN' | 'RUNNING' | 'FAILED';
  attemptCount: number;
  ticketId: number;
  ticketNo: string;
  title: string;
  category: string;
  priority: string;
  closedAt: string | null;
  assigneeName: string | null;
}

export interface UnauditedTicketPageResponse {
  items: UnauditedTicketItem[];
  total: number;
  page: number;
  size: number;
}

export type ReportMetric = 'pending' | 'firstResponse' | 'firstResolution' | 'finalResolution' | 'frtPending' | 'ttrPending'
  | 'created' | 'backlog' | 'completed' | 'frt' | 'ttr' | 'resolved' | 'reopened' | 'csat';

export interface DurationSummary {
  averageSeconds: number | null;
  sampleCount: number;
}

export interface OperationsReportResponse {
  pendingReplyCount: number;
  longestWaitSeconds: number | null;
  aiFirstCount: number;
  humanFirstCount: number;
  firstResponse: DurationSummary;
  firstResolution: DurationSummary;
  finalResolution: DurationSummary;
  details?: {
    metric: ReportMetric;
    size: number;
    page: number;
    items: Array<{
      id: number;
      ticketNo: string;
      title: string;
      status: string;
      createdAt: string;
      resolvedAt: string | null;
      reopenedAt: string | null;
      firstResponder: 'AGENT' | 'AI' | null;
      firstResponseAt: string | null;
      firstResolvedAt: string | null;
      finalResolvedAt: string | null;
      waitingSince: string | null;
      waitSeconds: number | null;
      responseSeconds: number | null;
      firstResolutionSeconds: number | null;
      finalResolutionSeconds: number | null;
      firstResponseDueAt: string | null;
      resolveDueAt: string | null;
      frtMet: boolean | null;
      ttrMet: boolean | null;
      category: string | null;
      csatScore: number | null;
    }>;
  };
  asOf: string;
  filters: {
    from: string | null;
    to: string | null;
    skillGroupId: number | null;
    assigneeId: number | null;
  };
  totalCreated: number;
  backlogCount: number;
  completedCount: number;
  frt: { pendingCount: number; metCount: number; eligibleCount: number; rate: number | null };
  ttr: { pendingCount: number; metCount: number; eligibleCount: number; rate: number | null };
  resolutionBreakdown: {
    pureAiCount: number;
    aiAssistedCount: number;
    pureHumanCount: number;
    unknownCount: number;
  };
  reopen: {
    reopenedCount: number;
    everResolvedCount: number;
    completedCount: number;
    rate: number | null;
    definition?: string;
  };
  csat: { averageScore: number | null; sampleCount: number };
}

export function fetchAdminUsers(params?: {
  role?: string;
  keyword?: string;
  active?: boolean;
  page?: number;
  size?: number;
}): Promise<AdminUserPageResponse> {
  const q = new URLSearchParams();
  if (params?.role) q.set('role', params.role);
  if (params?.keyword) q.set('keyword', params.keyword);
  if (params?.active !== undefined) q.set('active', String(params.active));
  if (params?.page) q.set('page', String(params.page));
  if (params?.size) q.set('size', String(params.size));
  const qs = q.toString();
  return apiRequest<AdminUserPageResponse>(`/api/v1/admin/users${qs ? `?${qs}` : ''}`);
}

export function createAdminUser(payload: {
  username: string;
  email: string;
  displayName?: string;
  role: string;
  password: string;
  maxConcurrentTickets?: number;
}): Promise<AdminUserItem> {
  return apiRequest<AdminUserItem>('/api/v1/admin/users', { method: 'POST', body: payload });
}

export function updateAdminUser(
  userId: number,
  payload: { role?: string; active?: boolean; maxConcurrentTickets?: number },
): Promise<{ id: number; role: string; active: boolean; maxConcurrentTickets: number; pendingHandoverTickets: number }> {
  return apiRequest(`/api/v1/admin/users/${userId}`, { method: 'PATCH', body: payload });
}

export function fetchAdminSkillGroups(): Promise<AdminSkillGroupItem[]> {
  return apiRequest<AdminSkillGroupItem[]>('/api/v1/admin/skill-groups');
}

export interface GroupImpact {
  defaultGroup: boolean;
  rules: { id: number; name: string; active: boolean }[];
  tickets: { id: number; ticketNo: string; title: string; status: string }[];
  policies: string[];
  escalations: string[];
  revision: string;
}

export function fetchGroupImpact(id: number): Promise<GroupImpact> {
  return apiRequest(`/api/v1/admin/skill-groups/${id}/retirement`);
}

export function retireGroup(id: number, replacementGroupId: number, revision: string) {
  return apiRequest<{ movedTickets: number; updatedRules: number }>(`/api/v1/admin/skill-groups/${id}/retirement`, {
    method: 'POST', body: { replacementGroupId, revision },
  });
}

export function createAdminSkillGroup(payload: {
  escalationGroupId?: number;
  groupCode: string;
  name: string;
  description?: string;
  tier?: number;
}): Promise<{ id: number; groupCode: string; name: string; tier: number }> {
  return apiRequest('/api/v1/admin/skill-groups', { method: 'POST', body: payload });
}

export function upsertAdminGroupMember(
  skillGroupId: number,
  userId: number,
  priorityWeight = 10,
): Promise<void> {
  return apiRequest(`/api/v1/admin/skill-groups/${skillGroupId}/members/${userId}`, {
    method: 'PUT',
    body: { priorityWeight },
  });
}

export function removeAdminGroupMember(skillGroupId: number, userId: number): Promise<void> {
  return apiRequest(`/api/v1/admin/skill-groups/${skillGroupId}/members/${userId}`, {
    method: 'DELETE',
  });
}

export function fetchAdminServiceCategories(): Promise<ServiceCategoryItem[]> {
  return apiRequest<ServiceCategoryItem[]>('/api/v1/admin/service-categories');
}

export function upsertAdminServiceCategory(payload: {
  categoryCode: string;
  name: string;
  description?: string;
  sortOrder?: number;
  active?: boolean;
}): Promise<ServiceCategoryItem> {
  return apiRequest<ServiceCategoryItem>('/api/v1/admin/service-categories', {
    method: 'PUT',
    body: payload,
  });
}

export function createAdminRoutingRule(payload: {
  name: string;
  category: string;
  keywords: string[];
  targetSkillGroupId: number;
  defaultPriority?: string;
  autoAiEnabled?: boolean;
  ruleOrder?: number;
}): Promise<{ id: number; name: string; category: string; ruleOrder: number }> {
  return apiRequest('/api/v1/admin/routing-rules', { method: 'POST', body: payload });
}

export function deleteAdminRoutingRule(ruleId: number): Promise<void> {
  return apiRequest(`/api/v1/admin/routing-rules/${ruleId}`, { method: 'DELETE' });
}

export function dryRunAdminRouting(payload: {
  category: string;
  title: string;
  description: string;
}): Promise<RoutingDryRunResult> {
  return apiRequest<RoutingDryRunResult>('/api/v1/admin/routing-rules/dry-run', {
    method: 'POST',
    body: payload,
  });
}

export function batchTransferAgentTickets(payload: {
  ticketIds: number[];
  targetSkillGroupId?: number | null;
  targetAssigneeId?: number | null;
  reason?: string;
  handoverNote?: string;
  expectedAssigneeId?: number;
}): Promise<BatchTransferResult> {
  return apiRequest<BatchTransferResult>('/api/v1/agent/tickets/batch-transfer', {
    method: 'POST',
    body: payload,
  });
}

export function markAgentTicketRead(ticketId: number, lastReadMessageSeq: number): Promise<{ ticketId: number; lastReadMessageSeq: number }> {
  return apiRequest(`/api/v1/agent/tickets/${ticketId}/read`, { method: 'POST', body: { lastReadMessageSeq } });
}

export function fetchAgentUnreadCounts(ticketIds: number[]): Promise<Record<string, number>> {
  if (ticketIds.length === 0) return Promise.resolve({});
  return apiRequest(`/api/v1/agent/tickets/unread-counts?ticketIds=${ticketIds.join(',')}`);
}

export function markPortalTicketRead(ticketId: number, lastReadMessageSeq: number): Promise<{ ticketId: number; lastReadMessageSeq: number }> {
  return apiRequest(`/api/v1/portal/tickets/${ticketId}/read`, { method: 'POST', body: { lastReadMessageSeq } });
}

export function fetchPortalUnreadCounts(ticketIds: number[]): Promise<Record<string, number>> {
  if (ticketIds.length === 0) return Promise.resolve({});
  return apiRequest(`/api/v1/portal/tickets/unread-counts?ticketIds=${ticketIds.join(',')}`);
}

export function fetchAgentApprovalsPage(params?: {
  status?: string;
  page?: number;
  size?: number;
}): Promise<ApprovalPageResponse> {
  const q = new URLSearchParams();
  if (params?.status) q.set('status', params.status);
  if (params?.page) q.set('page', String(params.page));
  if (params?.size) q.set('size', String(params.size));
  const qs = q.toString();
  return apiRequest<ApprovalPageResponse>(`/api/v1/agent/approvals/page${qs ? `?${qs}` : ''}`);
}

export function fetchAdminUnauditedTickets(params?: {
  page?: number;
  size?: number;
}): Promise<UnauditedTicketPageResponse> {
  const q = new URLSearchParams();
  if (params?.page) q.set('page', String(params.page));
  if (params?.size) q.set('size', String(params.size));
  const qs = q.toString();
  return apiRequest<UnauditedTicketPageResponse>(`/api/v1/admin/qa/unaudited${qs ? `?${qs}` : ''}`);
}

export function fetchAdminOperationsReport(params?: {
  detail?: ReportMetric;
  page?: number;
  from?: string;
  to?: string;
  skillGroupId?: number;
  assigneeId?: number;
}): Promise<OperationsReportResponse> {
  const q = new URLSearchParams();
  if (params?.detail) q.set('detail', params.detail);
  if (params?.page) q.set('page', String(params.page));
  if (params?.from) q.set('from', params.from);
  if (params?.to) q.set('to', params.to);
  if (params?.skillGroupId !== undefined) q.set('skillGroupId', String(params.skillGroupId));
  if (params?.assigneeId !== undefined) q.set('assigneeId', String(params.assigneeId));
  const qs = q.toString();
  return apiRequest<OperationsReportResponse>(`/api/v1/admin/analytics/report${qs ? `?${qs}` : ''}`);
}
