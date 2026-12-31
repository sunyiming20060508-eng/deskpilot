import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Activity,
  AlertTriangle,
  ArrowRightLeft,
  Bot,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  Circle,
  Hand,
  History,
  Inbox,
  Loader2,
  Lock,
  Search,
  Send,
  Sparkles,
  Tag,
  User,
  UserCheck,
  Users,
  X,
  XCircle,
} from 'lucide-react';
import {
  batchTransferAgentTickets,
  claimAgentTicket,
  closeAgentTicket,
  fetchAgentBootstrap,
  fetchAgentTicketDetail,
  fetchAgentTicketMessages,
  fetchAgentTicketTraces,
  fetchAgentTickets,
  fetchAgentUnreadCounts,
  markAgentTicketRead,
  resolveAgentTicket,
  sendAgentTicketMessage,
  takeoverAgentTicket,
  transferAgentTicket,
  updateAgentTicketMeta,
  renewAgentPresence,
  updateMyAgentStatus,
  type BatchTransferResult,
} from '../api/endpoints';
import { AppShellHeader } from '../components/AppShellHeader';
import { CitationChips } from '../components/CitationChips';
import { CopilotDraftPanel } from '../components/CopilotDraftPanel';
import { HitlApprovalPanel } from '../components/HitlApprovalPanel';
import { SlaBadge } from '../components/SlaBadge';
import { useTicketRealtime } from '../hooks/useTicketRealtime';
import { useAuthStore } from '../store/authStore';
import {
  buildDraftScopeKey,
  buildTicketDraftKey,
  EMPTY_AGENT_DRAFT,
  useTicketDraftStore,
  type AgentReplyMode,
} from '../store/ticketDraftStore';
import type { AgentStaffOption, AgentStatus, HandoffBrief, Ticket, TicketMessage } from '../types/api';

const STATUS_OPTIONS: { value: AgentStatus; label: string; dotClass: string }[] = [
  { value: 'ONLINE', label: '在线接单', dotClass: 'text-emerald-500 fill-emerald-500' },
  { value: 'BUSY', label: '忙碌', dotClass: 'text-amber-500 fill-amber-500' },
  { value: 'AWAY', label: '离开', dotClass: 'text-slate-400 fill-slate-400' },
  { value: 'OFFLINE', label: '离线', dotClass: 'text-rose-500 fill-rose-500' },
];

function transferCandidates(staff: AgentStaffOption[], tickets: Ticket[], group: string) {
  if (!tickets.length) return [];
  const groups = group ? [Number(group)] : [...new Set(tickets.map((t) => t.skillGroupId))];
  return staff
    .filter((member) => groups.every((id) => id !== null && member.skillGroupIds?.includes(id)))
    .map((member) => {
      const needed = tickets.filter((t) => t.assigneeId !== member.id ||
        !['IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL'].includes(t.status)).length;
      const status = STATUS_OPTIONS.find((opt) => opt.value === member.agentStatus)?.label;
      const label = member.displayName + '（' + status + ' · 可用 ' +
        member.availableCapacity + '/' + member.maxConcurrentTickets + '）';
      return { id: String(member.id), label, needed, available: member.availableCapacity };
    });
}

type Candidates = ReturnType<typeof transferCandidates>;

function candidateOptions(candidates: Candidates) {
  return candidates.map(({ id, label, needed, available }) => (
    <option key={id} value={id} disabled={needed > 0 && available === 0}>{label}</option>
  ));
}

function capacityHint(candidates: Candidates, assignee: string) {
  const chosen = candidates.find((item) => item.id === assignee);
  if (!candidates.length) return '暂无符合条件的组员，可更换目标组或退回排队。';
  if (chosen && chosen.needed > chosen.available) {
    return `需新增 ${chosen.needed} 单，仅剩 ${chosen.available} 个名额，部分工单可能交接失败。`;
  }
  const total = candidates.reduce((sum, item) => sum + item.available, 0);
  return `候选 ${candidates.length} 人，共余 ${total} 个名额（跨组共享，以提交时为准）。`;
}

function canAssign(candidates: Candidates, assignee: string) {
  return !assignee || candidates.some((c) => c.id === assignee && (!c.needed || c.available > 0));
}

const QUEUE_TABS = [
  { id: 'ALL', label: '全部' },
  { id: 'PENDING_REPLY', label: '待我回复' },
  { id: 'GROUP_UNASSIGNED', label: '组内待接' },
  { id: 'UNASSIGNED', label: '待认领' },
  { id: 'MINE', label: '我负责' },
  { id: 'AI_AUTO', label: 'AI 托管' },
  { id: 'DUE_SOON', label: '即将超时' },
  { id: 'SLA_RISK', label: 'SLA 风险' },
] as const;

const PRIORITY_STYLE: Record<string, string> = {
  P0: 'bg-rose-100 text-rose-800 border-rose-200',
  P1: 'bg-amber-100 text-amber-800 border-amber-200',
  P2: 'bg-blue-50 text-blue-700 border-blue-200',
  P3: 'bg-slate-100 text-slate-600 border-slate-200',
};

function generateClientRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `req-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export function AgentWorkspacePage() {
  const [params] = useSearchParams();
  const source = Number(params.get('handoverFrom'));
  const handoverFrom = Number.isSafeInteger(source) && source > 0 ? source : undefined;
  return <AgentWorkspace key={handoverFrom ?? 'all'} handoverFrom={handoverFrom} />;
}

function AgentWorkspace({ handoverFrom }: { handoverFrom?: number }) {
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const user = useAuthStore((s) => s.user);
  const updateStoreAgentStatus = useAuthStore((s) => s.updateAgentStatus);

  const initialTicketIdFromUrl = useMemo(() => {
    if (handoverFrom) return null;
    const raw = searchParams.get('ticketId');
    const parsed = raw ? Number(raw) : NaN;
    return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
  }, [searchParams, handoverFrom]);

  const [queueTab, setQueueTab] = useState<string>('ALL');
  const [queuePageNum, setQueuePageNum] = useState<number>(1);
  const [searchInput, setSearchInput] = useState('');
  const [keyword, setKeyword] = useState('');
  const [selectedTicketId, setSelectedTicketId] = useState<number | null>(initialTicketIdFromUrl);
  const [pinnedTicketId, setPinnedTicketId] = useState<number | null>(initialTicketIdFromUrl);
  const selectedTicketIdRef = useRef<number | null>(selectedTicketId);
  selectedTicketIdRef.current = selectedTicketId;
  const sendRequestIdsRef = useRef<Record<string, { signature: string; id: string }>>({});

  useEffect(() => {
    if (initialTicketIdFromUrl !== null && initialTicketIdFromUrl !== selectedTicketIdRef.current) {
      setPinnedTicketId(initialTicketIdFromUrl);
      setSelectedTicketId(initialTicketIdFromUrl);
    }
  }, [initialTicketIdFromUrl]);

  useEffect(() => {
    if (handoverFrom) return;
    const currentUrlTicketId = searchParams.get('ticketId');
    if (selectedTicketId !== null && currentUrlTicketId !== String(selectedTicketId)) {
      const next = new URLSearchParams(searchParams);
      next.set('ticketId', String(selectedTicketId));
      setSearchParams(next, { replace: true });
    }
  }, [selectedTicketId, searchParams, setSearchParams, handoverFrom]);
  const timelineRef = useRef<HTMLDivElement | null>(null);

  const draftScopeKey = buildDraftScopeKey(user?.tenantId, user?.userId);
  const selectedDraftKey =
    draftScopeKey && selectedTicketId !== null ? buildTicketDraftKey(draftScopeKey, selectedTicketId) : null;
  const currentDraft =
    useTicketDraftStore((s) => (selectedDraftKey ? s.agentDrafts[selectedDraftKey] : undefined)) ??
    EMPTY_AGENT_DRAFT;
  const setAgentMode = useTicketDraftStore((s) => s.setAgentMode);
  const setAgentContent = useTicketDraftStore((s) => s.setAgentContent);
  const setAgentWaitCustomer = useTicketDraftStore((s) => s.setAgentWaitCustomer);
  const clearAgentDraftIfVersionMatches = useTicketDraftStore((s) => s.clearAgentDraftIfVersionMatches);

  const replyMode: AgentReplyMode = currentDraft.mode;
  const replyContent = replyMode === 'PUBLIC' ? currentDraft.publicContent : currentDraft.internalContent;
  const replyVersion = replyMode === 'PUBLIC' ? currentDraft.publicVersion : currentDraft.internalVersion;
  const waitCustomer = currentDraft.waitCustomer;

  const [pendingSendKeys, setPendingSendKeys] = useState<Record<string, number>>({});
  const [actionError, setActionError] = useState<{ ticketId: number | null; message: string } | null>(null);

  const currentSendPendingKey = selectedDraftKey ? `${selectedDraftKey}:${replyMode}` : null;
  const isCurrentSendPending = currentSendPendingKey
    ? (pendingSendKeys[currentSendPendingKey] ?? 0) > 0
    : false;
  const visibleActionError =
    actionError && (actionError.ticketId === null || actionError.ticketId === selectedTicketId)
      ? actionError.message
      : null;

  // Transfer modal & AI Trace drawer state
  const [showTransferModal, setShowTransferModal] = useState(false);
  const [transferGroupId, setTransferGroupId] = useState<string>('');
  const [transferAssigneeId, setTransferAssigneeId] = useState<string>('');
  const [transferReason, setTransferReason] = useState('');
  const [showTraceDrawer, setShowTraceDrawer] = useState(false);

  // R06b: Supervisor batch handover state
  const canBatchHandover = user?.role === 'SUPERVISOR' || user?.role === 'ADMIN';
  const [batchTickets, setBatchTickets] = useState<Ticket[]>([]);
  const batchSelectedIds = batchTickets.map((t) => t.id);
  const [showBatchModal, setShowBatchModal] = useState(false);
  const [batchGroupId, setBatchGroupId] = useState<string>('');
  const [batchAssigneeId, setBatchAssigneeId] = useState<string>('');
  const [batchReason, setBatchReason] = useState('');
  const [batchHandoverNote, setBatchHandoverNote] = useState('');
  const [batchResult, setBatchResult] = useState<BatchTransferResult | null>(null);

  const queuePageSize = 20;

  const { data: bootstrap, isLoading: bootLoading, isError: bootError, error: bootErrObj, refetch: refetchBoot } = useQuery({
    queryKey: ['agent-bootstrap', user?.tenantCode],
    queryFn: fetchAgentBootstrap,
  });

  // All tabs renew one server-side lease. Closing a tab must never mark another tab offline.
  useEffect(() => {
    if (!user) return;
    let disposed = false;
    let pending = false;
    let first = true;
    const pulse = async () => {
      if (pending) return;
      pending = true;
      try {
        const { agentStatus, dispatched } = await renewAgentPresence();
        if (disposed) return;
        const cached = queryClient.getQueryData<typeof bootstrap>(['agent-bootstrap', user.tenantCode]);
        if (first || dispatched || cached?.currentAgentStatus !== agentStatus) {
          void queryClient.invalidateQueries({ queryKey: ['agent-bootstrap', user.tenantCode] });
          void queryClient.invalidateQueries({ queryKey: ['agent-tickets', user.tenantCode] });
        }
        first = false;
      } catch {
        first = true; // Refresh the queue after recovery, even if another tab received the dispatch.
      } finally {
        pending = false;
      }
    };
    void pulse();
    const timer = window.setInterval(pulse, 20000);
    window.addEventListener('online', pulse);
    window.addEventListener('pageshow', pulse);
    document.addEventListener('visibilitychange', pulse);
    return () => {
      disposed = true;
      window.clearInterval(timer);
      window.removeEventListener('online', pulse);
      window.removeEventListener('pageshow', pulse);
      document.removeEventListener('visibilitychange', pulse);
    };
  }, [queryClient, user?.tenantCode, user?.userId]);

  const { data: queuePage, isLoading: queueLoading, isError: queueError, refetch: retryQueue } = useQuery({
    queryKey: ['agent-tickets', user?.tenantCode, queueTab, keyword, queuePageNum, handoverFrom],
    queryFn: () =>
      fetchAgentTickets({
        tab: handoverFrom ? 'HANDOVER' : queueTab,
        handoverFrom,
        keyword: keyword || undefined,
        page: queuePageNum,
        size: queuePageSize,
      }),
  });

  const queueTotalPages = Math.max(1, Math.ceil((queuePage?.total ?? 0) / queuePageSize));

  const tickets: Ticket[] = queuePage?.items ?? [];

  useEffect(() => {
    if (!queuePage) return;
    if (handoverFrom && queuePageNum > queueTotalPages) {
      setQueuePageNum(queueTotalPages);
      return;
    }
    if (pinnedTicketId !== null) {
      return;
    }
    if (tickets.length === 0) {
      if (selectedTicketId !== null) {
        setSelectedTicketId(null);
      }
      return;
    }
    if (selectedTicketId === null || !tickets.some((t) => t.id === selectedTicketId)) {
      setSelectedTicketId(tickets[0].id);
    }
  }, [queuePage, tickets, selectedTicketId, pinnedTicketId, handoverFrom, queuePageNum, queueTotalPages]);

  const {
    data: detailData,
    isLoading: detailLoading,
    isError: detailError,
    error: detailErrObj,
  } = useQuery({
    queryKey: ['agent-ticket-detail', user?.tenantCode, selectedTicketId],
    queryFn: () => fetchAgentTicketDetail(selectedTicketId!),
    enabled: selectedTicketId !== null,
  });

  const { data: messages = [] } = useQuery({
    queryKey: ['agent-ticket-messages', user?.tenantCode, selectedTicketId],
    queryFn: () => fetchAgentTicketMessages(selectedTicketId!, 0),
    enabled: selectedTicketId !== null,
  });

  const queueTicketIds = useMemo(() => tickets.map((t) => t.id), [tickets]);
  const { data: agentUnreadCounts = {} } = useQuery({
    queryKey: ['agent-unread-counts', user?.tenantCode, queueTicketIds.join(',')],
    queryFn: () => fetchAgentUnreadCounts(queueTicketIds),
    enabled: queueTicketIds.length > 0,
    retry: false,
  });

  const readSeq = messages.reduce((seq, m) =>
    m.ticketId === selectedTicketId ? Math.max(seq, m.msgSeq) : seq, 0);
  useEffect(() => {
    if (selectedTicketId !== null && readSeq > 0) {
      void markAgentTicketRead(selectedTicketId, readSeq).then(() => {
        void queryClient.invalidateQueries({ queryKey: ['agent-unread-counts', user?.tenantCode] });
      }).catch(() => { /* Retry on the next message or visit. */ });
    }
  }, [selectedTicketId, readSeq, queryClient, user?.tenantCode]);

  function refreshHandoverCounts() {
    if (!handoverFrom) return;
    // 返回账号页时重新读取分页数据，避免短暂显示已交接的旧数量。
    queryClient.removeQueries({ queryKey: ['admin-org-users', user?.tenantCode], type: 'inactive' });
    void queryClient.invalidateQueries({ queryKey: ['agent-bootstrap', user?.tenantCode] });
  }

  const batchTransferMutation = useMutation({
    mutationFn: batchTransferAgentTickets,
    onSuccess: (res) => {
      refreshHandoverCounts();
      setBatchResult(res);
      setBatchTickets([]);
      setBatchReason('');
      setBatchHandoverNote('');
      void queryClient.invalidateQueries({ queryKey: ['agent-ticket-detail', user?.tenantCode] });
      void queryClient.invalidateQueries({ queryKey: ['agent-tickets', user?.tenantCode] });
    },
    onError: (err) =>
      setActionError({ ticketId: null, message: err instanceof Error ? err.message : '批量交接失败' }),
  });

  const { data: traceSpans = [], isLoading: tracesLoading } = useQuery({
    queryKey: ['agent-ticket-traces', user?.tenantCode, selectedTicketId],
    queryFn: () => fetchAgentTicketTraces(selectedTicketId!),
    enabled: selectedTicketId !== null && showTraceDrawer,
  });

  const selectedTicket: Ticket | undefined =
    detailData?.ticket ?? tickets.find((t) => t.id === selectedTicketId);

  const singleCandidates = showTransferModal && selectedTicket
    ? transferCandidates(bootstrap?.staffMembers ?? [], [selectedTicket], transferGroupId) : [];
  const batchCandidates = showBatchModal
    ? transferCandidates(bootstrap?.staffMembers ?? [],
        batchTickets.map((saved) => tickets.find((t) => t.id === saved.id) ?? saved), batchGroupId) : [];

  const selectedTicketTags: string[] = useMemo(() => {
    if (!selectedTicket?.tagsJson) return [];
    try {
      const parsed = JSON.parse(selectedTicket.tagsJson);
      return Array.isArray(parsed) ? parsed.map(String) : [];
    } catch {
      return [];
    }
  }, [selectedTicket?.tagsJson]);

  useEffect(() => {
    if (timelineRef.current) {
      timelineRef.current.scrollTop = timelineRef.current.scrollHeight;
    }
  }, [selectedTicketId, messages.length]);

  const handoffBrief: HandoffBrief | null = useMemo(() => {
    if (!selectedTicket?.handoffBriefJson) return null;
    try {
      return JSON.parse(selectedTicket.handoffBriefJson) as HandoffBrief;
    } catch {
      return null;
    }
  }, [selectedTicket?.handoffBriefJson]);

  const realtimeTopics = useMemo(() => {
    if (!user) return [];
    const list = [`/topic/tenant/${user.tenantId}/agent/queue`];
    if (selectedTicketId !== null) {
      list.push(`/topic/tenant/${user.tenantId}/agent/ticket/${selectedTicketId}`);
    }
    return list;
  }, [user, selectedTicketId]);

  useTicketRealtime({
    topics: realtimeTopics,
    enabled: Boolean(user),
    onFrame: (frame) => {
      const currentTicketId = selectedTicketIdRef.current;
      if (frame.type === 'UNREAD_CHANGED' && typeof frame.ticketId === 'number') {
        // A follow-up can enter PENDING_REPLY even when the ticket was outside this page.
        const queue = { queryKey: ['agent-tickets', user?.tenantCode] };
        // A message can arrive during the very first load of a newly selected filter.
        void queryClient.cancelQueries(queue).then(() => queryClient.invalidateQueries(queue));
        if (frame.ticketId !== currentTicketId && queueTicketIds.includes(frame.ticketId)) {
          void queryClient.invalidateQueries({ queryKey: ['agent-unread-counts', user?.tenantCode] });
        }
      }
      if (frame.type === 'MESSAGE_CREATED' && frame.message && typeof frame.ticketId === 'number') {
        const incoming = frame.message as TicketMessage;
        if (incoming.ticketId === frame.ticketId && frame.ticketId === currentTicketId) {
          queryClient.setQueryData<TicketMessage[]>(
            ['agent-ticket-messages', user?.tenantCode, frame.ticketId],
            (prev = []) => (prev.some((m) => m.id === incoming.id) ? prev : [...prev, incoming]),
          );
        }
      }
      if (
        frame.type === 'TICKET_UPDATED' ||
        frame.type === 'SLA_WARNED' ||
        frame.type === 'EVENT_LOG' ||
        frame.type === 'APPROVAL_CREATED' ||
        frame.type === 'APPROVAL_UPDATED'
      ) {
        void queryClient.invalidateQueries({ queryKey: ['agent-tickets', user?.tenantCode] });
        const targetTicketId = typeof frame.ticketId === 'number' ? frame.ticketId : currentTicketId;
        if (targetTicketId) {
          void queryClient.invalidateQueries({
            queryKey: ['agent-ticket-detail', user?.tenantCode, targetTicketId],
          });
          void queryClient.invalidateQueries({
            queryKey: ['agent-approvals', user?.tenantCode, targetTicketId],
          });
        }
      }
    },
    onReconnect: () => {
      const targetTenantCode = user?.tenantCode;
      void queryClient.invalidateQueries({ queryKey: ['agent-unread-counts', targetTenantCode] });
      const targetTicketId = selectedTicketIdRef.current;
      void queryClient.invalidateQueries({ queryKey: ['agent-tickets', targetTenantCode] });
      if (!targetTicketId) return;
      void queryClient.invalidateQueries({ queryKey: ['agent-ticket-detail', targetTenantCode, targetTicketId] });
      const current = queryClient.getQueryData<TicketMessage[]>([
        'agent-ticket-messages',
        targetTenantCode,
        targetTicketId,
      ]);
      const maxSeq = current && current.length > 0 ? Math.max(...current.map((m) => m.msgSeq)) : 0;
      void fetchAgentTicketMessages(targetTicketId, maxSeq).then((delta) => {
        if (delta.length === 0 || selectedTicketIdRef.current !== targetTicketId) return;
        const validDelta = delta.filter((d) => d.ticketId === targetTicketId);
        if (validDelta.length === 0) return;
        queryClient.setQueryData<TicketMessage[]>(
          ['agent-ticket-messages', targetTenantCode, targetTicketId],
          (prev = []) => {
            const seen = new Set(prev.map((m) => m.id));
            return [...prev, ...validDelta.filter((d) => !seen.has(d.id))].sort((a, b) => a.msgSeq - b.msgSeq);
          },
        );
      }).catch(() => {
        void queryClient.invalidateQueries({ queryKey: ['agent-ticket-messages', targetTenantCode, targetTicketId] });
      });
    },
  });

  const invalidateTicketAll = (ticketId?: number | null, tenantCode = user?.tenantCode) => {
    void queryClient.invalidateQueries({ queryKey: ['agent-tickets', tenantCode] });
    if (ticketId) {
      void queryClient.invalidateQueries({
        queryKey: ['agent-ticket-detail', tenantCode, ticketId],
      });
    }
  };

  const statusMutation = useMutation({
    mutationFn: (nextStatus: AgentStatus) => updateMyAgentStatus(nextStatus),
    onSuccess: (res) => {
      updateStoreAgentStatus(res.agentStatus);
      void queryClient.invalidateQueries({ queryKey: ['agent-bootstrap', user?.tenantCode] });
    },
  });

  const claimMutation = useMutation({
    mutationFn: (vars: { ticketId: number; version: number; tenantCode?: string }) =>
      claimAgentTicket(vars.ticketId, vars.version),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({ ticketId: vars.ticketId, message: err instanceof Error ? err.message : '抢单失败' }),
  });

  const takeoverMutation = useMutation({
    mutationFn: (vars: { ticketId: number; tenantCode?: string }) => takeoverAgentTicket(vars.ticketId),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({ ticketId: vars.ticketId, message: err instanceof Error ? err.message : '接管失败' }),
  });

  const transferMutation = useMutation({
    mutationFn: (vars: {
      ticketId: number;
      tenantCode?: string;
      targetSkillGroupId: number;
      targetAssigneeId: number | null;
      reason?: string;
    }) =>
      transferAgentTicket(vars.ticketId, {
        targetSkillGroupId: vars.targetSkillGroupId,
        targetAssigneeId: vars.targetAssigneeId,
        reason: vars.reason,
        expectedAssigneeId: handoverFrom,
      }),
    onSuccess: (_res, vars) => {
      refreshHandoverCounts();
      setShowTransferModal(false);
      setTransferAssigneeId('');
      setTransferReason('');
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({ ticketId: vars.ticketId, message: err instanceof Error ? err.message : '转派失败' }),
  });

  const resolveMutation = useMutation({
    mutationFn: (vars: { ticketId: number; tenantCode?: string }) => resolveAgentTicket(vars.ticketId),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({
        ticketId: vars.ticketId,
        message: err instanceof Error ? err.message : '标记解决失败',
      }),
  });

  const closeMutation = useMutation({
    mutationFn: (vars: { ticketId: number; tenantCode?: string }) => closeAgentTicket(vars.ticketId),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({ ticketId: vars.ticketId, message: err instanceof Error ? err.message : '关单失败' }),
  });

  const sendMsgMutation = useMutation({
    mutationFn: (vars: {
      scopeKey: string;
      tenantCode?: string;
      ticketId: number;
      visibility: AgentReplyMode;
      content: string;
      waitCustomer: boolean;
      draftVersion: number;
      clientRequestId: string;
    }) =>
      sendAgentTicketMessage(vars.ticketId, {
        visibility: vars.visibility,
        content: vars.content,
        waitCustomer: vars.visibility === 'PUBLIC' ? vars.waitCustomer : false,
        clientRequestId: vars.clientRequestId,
      }),
    onMutate: (vars) => {
      const pendingKey = `${buildTicketDraftKey(vars.scopeKey, vars.ticketId)}:${vars.visibility}`;
      setPendingSendKeys((prev) => ({ ...prev, [pendingKey]: (prev[pendingKey] ?? 0) + 1 }));
      return { pendingKey };
    },
    onSuccess: (saved, vars) => {
      const reqKey = `${buildTicketDraftKey(vars.scopeKey, vars.ticketId)}:${vars.visibility}`;
      delete sendRequestIdsRef.current[reqKey];
      clearAgentDraftIfVersionMatches(vars.scopeKey, vars.ticketId, vars.visibility, vars.draftVersion);
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      queryClient.setQueryData<TicketMessage[]>(
        ['agent-ticket-messages', vars.tenantCode, vars.ticketId],
        (prev = []) => (prev.some((m) => m.id === saved.id) ? prev : [...prev, saved]),
      );
      invalidateTicketAll(vars.ticketId, vars.tenantCode);
    },
    onError: (err, vars) =>
      setActionError({
        ticketId: vars.ticketId,
        message: err instanceof Error ? err.message : '发送消息失败',
      }),
    onSettled: (_data, _error, _vars, ctx) => {
      if (!ctx?.pendingKey) return;
      setPendingSendKeys((prev) => {
        const nextCount = (prev[ctx.pendingKey] ?? 1) - 1;
        if (nextCount <= 0) {
          const rest = { ...prev };
          delete rest[ctx.pendingKey];
          return rest;
        }
        return { ...prev, [ctx.pendingKey]: nextCount };
      });
    },
  });

  const handleSend = (e: FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !draftScopeKey || !replyContent.trim() || isCurrentSendPending) return;
    const content = replyContent.trim();
    const effectiveWait = replyMode === 'PUBLIC' ? waitCustomer : false;
    const reqKey = `${buildTicketDraftKey(draftScopeKey, selectedTicket.id)}:${replyMode}`;
    const signature = `${replyVersion}:${effectiveWait}:${content}`;
    const existing = sendRequestIdsRef.current[reqKey];
    const clientRequestId = existing?.signature === signature ? existing.id : generateClientRequestId();
    sendRequestIdsRef.current[reqKey] = { signature, id: clientRequestId };
    sendMsgMutation.mutate({
      scopeKey: draftScopeKey,
      tenantCode: user?.tenantCode,
      ticketId: selectedTicket.id,
      visibility: replyMode,
      content,
      waitCustomer: effectiveWait,
      draftVersion: replyVersion,
      clientRequestId,
    });
  };

  return (
    <div className="flex min-h-screen flex-col bg-slate-50">
      <AppShellHeader />

      {/* Agent Status Bar */}
      <div className="border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-[1440px] flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6">
          <div className="flex items-center gap-3 text-sm">
            <span className="font-semibold text-slate-900">
              {bootstrap?.tenantName ?? '坐席工作台'}
            </span>
            <span className="text-slate-300">|</span>
            <span className="inline-flex items-center gap-1 text-xs text-slate-600">
              <Users className="h-3.5 w-3.5" />
              所属技能组：
              {bootstrap && bootstrap.mySkillGroups.length > 0
                ? bootstrap.mySkillGroups.map((g) => g.name).join('、')
                : '未分配'}
            </span>
            {bootstrap && (
              <span className="rounded bg-slate-100 px-2 py-0.5 text-xs text-slate-600">
                最大并发：{bootstrap.maxConcurrentTickets} 单
              </span>
            )}
          </div>

          <div className="flex items-center gap-2">
            <span className="text-xs text-slate-500">坐席状态：</span>
            <div className="inline-flex rounded-lg border border-slate-200 bg-slate-50 p-0.5">
              {STATUS_OPTIONS.map((opt) => {
                const active = bootstrap?.currentAgentStatus === opt.value;
                return (
                  <button
                    key={opt.value}
                    type="button"
                    disabled={statusMutation.isPending}
                    onClick={() => statusMutation.mutate(opt.value)}
                    className={`inline-flex items-center gap-1.5 rounded-md px-2.5 py-1 text-xs font-medium transition ${
                      active
                        ? 'bg-white text-slate-900 shadow-sm'
                        : 'text-slate-600 hover:text-slate-900'
                    }`}
                  >
                    <Circle className={`h-2.5 w-2.5 ${opt.dotClass}`} />
                    {opt.label}
                  </button>
                );
              })}
            </div>
          </div>
        </div>
      </div>

      {/* Main 3-Column Workspace */}
      <main className="mx-auto flex w-full max-w-[1440px] flex-1 flex-col gap-4 p-4 sm:px-6 lg:flex-row">
        {bootLoading ? (
          <div className="flex flex-1 items-center justify-center rounded-xl border border-slate-200 bg-white py-20 text-sm text-slate-500">
            <Loader2 className="mr-2 h-4 w-4 animate-spin" />
            正在初始化坐席工作台...
          </div>
        ) : bootError ? (
          <div className="flex flex-1 flex-col items-center justify-center rounded-xl border border-red-200 bg-red-50 p-8 text-sm text-red-700">
            <p>工作台加载失败：{bootErrObj instanceof Error ? bootErrObj.message : '未知错误'}</p>
            <button
              type="button"
              onClick={() => void refetchBoot()}
              className="mt-3 rounded-md bg-red-700 px-3 py-1.5 text-xs font-medium text-white"
            >
              重试
            </button>
          </div>
        ) : (
          <>
            {/* Column 1: Queue Tabs + Search + Ticket Cards */}
            <section className="flex w-full flex-col rounded-xl border border-slate-200 bg-white lg:w-80 xl:w-96">
              <div className="space-y-2.5 border-b border-slate-200 p-3">
                <div className="flex items-center justify-between">
                  <h2 className="text-sm font-semibold text-slate-900">
                    {handoverFrom ? '待交接 · ' + (tickets[0]?.assigneeName || '员工 #' + handoverFrom) : '本租户工单队列'}
                  </h2>
                  <span className="rounded-full bg-slate-100 px-2 py-0.5 text-xs font-medium text-slate-600">
                    {queuePage?.total ?? 0}
                  </span>
                </div>

                {handoverFrom ? (
                  <div className="flex justify-between text-xs text-slate-600">
                    <span>勾选在办工单后批量交接</span>
                    <Link className="text-blue-700 hover:underline" to="/admin" state={{ tab: 'org' }}>返回账号管理</Link>
                  </div>
                ) : (
                <div className="flex flex-wrap gap-1">
                  {QUEUE_TABS.map((t) => (
                    <button
                      key={t.id}
                      type="button"
                      onClick={() => {
                        setQueueTab(t.id);
                        setQueuePageNum(1);
                      }}
                      className={`rounded-md px-2 py-1 text-[11px] font-medium transition ${
                        queueTab === t.id
                          ? 'bg-slate-900 text-white'
                          : 'bg-slate-100 text-slate-600 hover:bg-slate-200'
                      }`}
                    >
                      {t.label}
                    </button>
                  ))}
                </div>
                )}

                {/* Search Box */}
                <div className="relative">
                  <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-slate-400" />
                  <input
                    type="text"
                    value={searchInput}
                    onChange={(e) => setSearchInput(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') {
                        setKeyword(searchInput.trim());
                        setQueuePageNum(1);
                      }
                    }}
                    placeholder="搜索单号、标题或客户..."
                    className="w-full rounded-lg border border-slate-200 py-1.5 pl-8 pr-2 text-xs outline-none focus:border-slate-900"
                  />
                </div>
                {canBatchHandover && (
                  <div className="flex items-center justify-between text-[11px] text-slate-600">
                    <span>已选 {batchSelectedIds.length} 单</span>
                    <button
                      type="button"
                      disabled={batchSelectedIds.length === 0}
                      onClick={() => {
                        setBatchResult(null);
                        setBatchGroupId('');
                        setBatchAssigneeId('');
                        void refetchBoot();
                        setShowBatchModal(true);
                      }}
                      className="rounded-md bg-slate-900 px-2.5 py-1 text-[11px] font-medium text-white hover:bg-slate-800 disabled:opacity-40"
                    >
                      批量交接
                    </button>
                  </div>
                )}
              </div>

              {queueLoading ? (
                <div className="flex flex-1 items-center justify-center p-8 text-xs text-slate-400">
                  <Loader2 className="mr-1.5 h-4 w-4 animate-spin" />
                  刷新队列中...
                </div>
              ) : queueError ? (
                <button type="button" onClick={() => void retryQueue()} className="p-6 text-sm text-red-700">
                  队列加载失败，点击重试
                </button>
              ) : tickets.length === 0 ? (
                <div className="flex flex-1 flex-col items-center justify-center p-8 text-center text-xs text-slate-500">
                  <Inbox className="h-8 w-8 text-slate-300" />
                  <p className="mt-2">{handoverFrom && !keyword ? '该员工已无待交接工单' : '当前筛选条件下暂无工单'}</p>
                </div>
              ) : (
                <div className="max-h-[620px] divide-y divide-slate-100 overflow-y-auto">
                  {tickets.map((ticket) => {
                    const selected = ticket.id === selectedTicket?.id;
                    const unread = agentUnreadCounts[String(ticket.id)] ?? 0;
                    const checked = batchSelectedIds.includes(ticket.id);
                    return (
                      <div
                        key={ticket.id}
                        className={`flex items-start gap-2 px-3 py-3 transition ${
                          selected ? 'bg-blue-50/70' : 'hover:bg-slate-50'
                        }`}
                      >
                        {canBatchHandover && (
                          <input
                            type="checkbox"
                            aria-label={`选择工单 ${ticket.ticketNo}`}
                            checked={checked}
                            onChange={(e) => {
                              setBatchTickets((prev) =>
                                e.target.checked
                                  ? [...prev, ticket]
                                  : prev.filter((t) => t.id !== ticket.id),
                              );
                            }}
                            className="mt-1 h-3.5 w-3.5 rounded border-slate-300"
                          />
                        )}
                        <button
                          type="button"
                          onClick={() => {
                            setPinnedTicketId(null);
                            setSelectedTicketId(ticket.id);
                            setActionError(null);
                          }}
                          className="min-w-0 flex-1 text-left"
                        >
                        <div className="flex items-center justify-between gap-1.5">
                          <span className="font-mono text-[11px] font-medium text-slate-500">
                            {ticket.ticketNo}
                          </span>
                          <div className="flex items-center gap-1">
                            {unread > 0 && (
                              <span
                                data-testid={`agent-unread-${ticket.id}`}
                                className="rounded-full bg-rose-500 px-1.5 py-0.5 text-[10px] font-bold text-white"
                              >
                                {unread}
                              </span>
                            )}
                            <span
                              className={`rounded border px-1.5 py-0.5 text-[10px] font-semibold ${
                                PRIORITY_STYLE[ticket.priority] ?? PRIORITY_STYLE.P3
                              }`}
                            >
                              {ticket.priority}
                            </span>
                            <span className="inline-flex items-center gap-0.5 rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-600">
                              {ticket.ownerMode === 'AI_AUTO' ? (
                                <Bot className="h-3 w-3 text-blue-600" />
                              ) : (
                                <User className="h-3 w-3 text-emerald-600" />
                              )}
                              {ticket.ownerMode}
                            </span>
                          </div>
                        </div>
                        <p className="mt-1.5 line-clamp-2 text-xs font-semibold text-slate-900">
                          {ticket.title}
                        </p>
                        <div className="mt-2 flex items-center justify-between gap-1">
                          <span className="truncate text-[11px] text-slate-500">{ticket.customerName}</span>
                          <SlaBadge ticket={ticket} />
                        </div>
                      </button>
                      </div>
                    );
                  })}
                </div>
              )}
              {queuePage && queuePage.total > 0 && (
                <div className="flex items-center justify-between border-t border-slate-200 px-3 py-2 text-[11px] text-slate-600">
                  <span>
                    第 {queuePage.page} / {queueTotalPages} 页
                  </span>
                  <div className="flex items-center gap-1">
                    <button
                      type="button"
                      disabled={queuePageNum <= 1}
                      onClick={() => setQueuePageNum((p) => Math.max(1, p - 1))}
                      className="inline-flex items-center gap-0.5 rounded border border-slate-200 px-2 py-0.5 hover:bg-slate-50 disabled:opacity-40"
                    >
                      <ChevronLeft className="h-3 w-3" />
                      上一页
                    </button>
                    <button
                      type="button"
                      disabled={queuePageNum >= queueTotalPages}
                      onClick={() => setQueuePageNum((p) => Math.min(queueTotalPages, p + 1))}
                      className="inline-flex items-center gap-0.5 rounded border border-slate-200 px-2 py-0.5 hover:bg-slate-50 disabled:opacity-40"
                    >
                      下一页
                      <ChevronRight className="h-3 w-3" />
                    </button>
                  </div>
                </div>
              )}
            </section>

            {/* Column 2: Actions + Message Timeline + Dual-Mode Composer */}
            <section className="flex flex-1 flex-col rounded-xl border border-slate-200 bg-white">
              {selectedTicket ? (
                <>
                  {/* Header & Action Toolbar */}
                  <div className="space-y-3 border-b border-slate-200 px-5 py-4">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-2 text-xs text-slate-500">
                        <span className="font-mono font-semibold text-slate-700">
                          {selectedTicket.ticketNo}
                        </span>
                        <span className="rounded bg-slate-100 px-1.5 py-0.5 font-mono text-slate-700">
                          {selectedTicket.status}
                        </span>
                        <SlaBadge ticket={selectedTicket} />
                      </div>

                      <div className="flex flex-wrap items-center gap-1.5">
                        {selectedTicket.assigneeId === null &&
                          ['NEW', 'AI_HANDLING', 'QUEUED'].includes(selectedTicket.status) && (
                            <button
                              type="button"
                              disabled={claimMutation.isPending}
                              onClick={() =>
                                claimMutation.mutate({
                                  ticketId: selectedTicket.id,
                                  version: selectedTicket.version,
                                  tenantCode: user?.tenantCode,
                                })
                              }
                              className="inline-flex items-center gap-1 rounded-md bg-blue-600 px-2.5 py-1.5 text-xs font-medium text-white hover:bg-blue-700"
                            >
                              <UserCheck className="h-3.5 w-3.5" />
                              抢单认领
                            </button>
                          )}
                        {selectedTicket.ownerMode === 'AI_AUTO' &&
                          selectedTicket.status !== 'RESOLVED' &&
                          selectedTicket.status !== 'CLOSED' && (
                            <button
                              type="button"
                              disabled={takeoverMutation.isPending}
                              onClick={() =>
                                takeoverMutation.mutate({
                                  ticketId: selectedTicket.id,
                                  tenantCode: user?.tenantCode,
                                })
                              }
                              className="inline-flex items-center gap-1 rounded-md bg-amber-600 px-2.5 py-1.5 text-xs font-medium text-white hover:bg-amber-700"
                            >
                              <Hand className="h-3.5 w-3.5" />
                              人工接管
                            </button>
                          )}
                        {selectedTicket.status !== 'CLOSED' && (
                          <button
                            type="button"
                            onClick={() => {
                              const defaultGroup =
                                selectedTicket.skillGroupId ?? bootstrap?.allSkillGroups[0]?.id ?? '';
                              setTransferGroupId(String(defaultGroup));
                              setTransferAssigneeId('');
                              void refetchBoot();
                              setShowTransferModal(true);
                            }}
                            className="inline-flex items-center gap-1 rounded-md border border-slate-300 px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                          >
                            <ArrowRightLeft className="h-3.5 w-3.5" />
                            转派
                          </button>
                        )}
                        {['AI_HANDLING', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL'].includes(
                          selectedTicket.status,
                        ) && (
                          <button
                            type="button"
                            disabled={resolveMutation.isPending}
                            onClick={() =>
                              resolveMutation.mutate({
                                ticketId: selectedTicket.id,
                                tenantCode: user?.tenantCode,
                              })
                            }
                            className="inline-flex items-center gap-1 rounded-md bg-emerald-600 px-2.5 py-1.5 text-xs font-medium text-white hover:bg-emerald-700"
                          >
                            <CheckCircle2 className="h-3.5 w-3.5" />
                            标记解决
                          </button>
                        )}
                        {['QUEUED', 'WAITING_CUSTOMER', 'RESOLVED'].includes(selectedTicket.status) && (
                          <button
                            type="button"
                            disabled={closeMutation.isPending}
                            onClick={() =>
                              closeMutation.mutate({
                                ticketId: selectedTicket.id,
                                tenantCode: user?.tenantCode,
                              })
                            }
                            className="inline-flex items-center gap-1 rounded-md border border-slate-300 px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                          >
                            <XCircle className="h-3.5 w-3.5" />
                            关单
                          </button>
                        )}
                      </div>
                    </div>

                    <h2 className="text-base font-semibold text-slate-900">{selectedTicket.title}</h2>
                  </div>

                  {visibleActionError && (
                    <div className="mx-5 mt-3 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700">
                      {visibleActionError}
                    </div>
                  )}

                  {/* Message Timeline */}
                  <div
                    ref={timelineRef}
                    className="flex-1 space-y-3 overflow-y-auto p-5"
                    style={{ maxHeight: 430 }}
                  >
                    {messages.length === 0 ? (
                      <p className="py-10 text-center text-xs text-slate-400">暂无消息记录</p>
                    ) : (
                      messages.map((msg) => {
                        const isInternal = msg.visibility === 'INTERNAL_NOTE';
                        const isDraft = msg.visibility === 'COPILOT_DRAFT';
                        const isCustomer = msg.senderType === 'CUSTOMER';

                        let bubbleStyle = 'border border-slate-200 bg-white text-slate-800';
                        let badgeText = '公开消息';
                        if (isInternal) {
                          bubbleStyle = 'border border-amber-300 bg-amber-50 text-amber-950';
                          badgeText = '内部备注（仅坐席可见）';
                        } else if (isDraft) {
                          bubbleStyle = 'border border-purple-300 bg-purple-50 text-purple-950';
                          badgeText = 'AI Copilot 草稿（未发送客户）';
                        } else if (!isCustomer) {
                          bubbleStyle = 'bg-slate-900 text-white';
                          badgeText = '坐席公开回复';
                        }

                        return (
                          <div
                            key={msg.id}
                            data-visibility={msg.visibility}
                            className={`flex flex-col ${!isCustomer && !isInternal && !isDraft ? 'items-end' : 'items-start'}`}
                          >
                            <div className="mb-1 flex items-center gap-2 text-[11px] text-slate-500">
                              <span className="font-medium">{msg.senderName}</span>
                              <span>#{msg.msgSeq}</span>
                              <span
                                className={`rounded px-1.5 py-0.5 text-[10px] font-medium ${
                                  isInternal
                                    ? 'bg-amber-200/80 text-amber-900'
                                    : isDraft
                                      ? 'bg-purple-200/80 text-purple-900'
                                      : 'bg-slate-100 text-slate-600'
                                }`}
                              >
                                {badgeText}
                              </span>
                            </div>
                            <div
                              className={`max-w-[85%] whitespace-pre-line rounded-xl px-4 py-2.5 text-sm leading-6 ${bubbleStyle}`}
                            >
                              {msg.content}
                            </div>
                            <CitationChips citationsJson={msg.citationsJson} />
                          </div>
                        );
                      })
                    )}
                  </div>

                  {/* Dual-Mode Composer */}
                  {selectedTicket.status === 'CLOSED' ? (
                    <div className="border-t border-slate-200 bg-slate-50 px-5 py-3 text-center text-xs text-slate-500">
                      工单已关闭，禁止继续发送消息
                    </div>
                  ) : (
                    <form
                      onSubmit={handleSend}
                      className={`border-t p-4 transition ${
                        replyMode === 'INTERNAL_NOTE'
                          ? 'border-amber-200 bg-amber-50/50'
                          : 'border-slate-200 bg-white'
                      }`}
                    >
                      <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                        <div className="inline-flex rounded-lg border border-slate-200 bg-white p-0.5 text-xs">
                          <button
                            type="button"
                            onClick={() => {
                              if (draftScopeKey) setAgentMode(draftScopeKey, selectedTicket.id, 'PUBLIC');
                            }}
                            className={`rounded-md px-3 py-1 font-medium transition ${
                              replyMode === 'PUBLIC'
                                ? 'bg-slate-900 text-white'
                                : 'text-slate-600 hover:text-slate-900'
                            }`}
                          >
                            公开回复
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              if (draftScopeKey) setAgentMode(draftScopeKey, selectedTicket.id, 'INTERNAL_NOTE');
                            }}
                            className={`inline-flex items-center gap-1 rounded-md px-3 py-1 font-medium transition ${
                              replyMode === 'INTERNAL_NOTE'
                                ? 'bg-amber-500 text-white'
                                : 'text-slate-600 hover:text-slate-900'
                            }`}
                          >
                            <Lock className="h-3 w-3" />
                            内部备注
                          </button>
                        </div>

                        {replyMode === 'INTERNAL_NOTE' ? (
                          <span className="text-[11px] font-medium text-amber-800">
                            仅本租户坐席可见，绝不会发送给客户
                          </span>
                        ) : (
                          <label className="flex items-center gap-1.5 text-xs text-slate-600">
                            <input
                              type="checkbox"
                              checked={waitCustomer}
                              onChange={(e) => {
                                if (draftScopeKey) {
                                  setAgentWaitCustomer(draftScopeKey, selectedTicket.id, e.target.checked);
                                }
                              }}
                            />
                            发送后置为等待客户回复
                          </label>
                        )}
                      </div>

                      <div className="flex gap-2">
                        <textarea
                          rows={2}
                          value={replyContent}
                          onChange={(e) => {
                            if (draftScopeKey) {
                              setAgentContent(draftScopeKey, selectedTicket.id, replyMode, e.target.value);
                            }
                          }}
                          placeholder={
                            replyMode === 'INTERNAL_NOTE'
                              ? '记录内部排查结论或交接备注（客户不可见）...'
                              : '输入发送给客户的公开回复...'
                          }
                          className="flex-1 rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm outline-none focus:border-slate-900"
                        />
                        <button
                          type="submit"
                          disabled={isCurrentSendPending || !replyContent.trim()}
                          className={`inline-flex items-center gap-1.5 self-end rounded-lg px-4 py-2 text-sm font-medium text-white disabled:opacity-50 ${
                            replyMode === 'INTERNAL_NOTE'
                              ? 'bg-amber-600 hover:bg-amber-700'
                              : 'bg-slate-900 hover:bg-slate-800'
                          }`}
                        >
                          <Send className="h-4 w-4" />
                          {replyMode === 'INTERNAL_NOTE' ? '保存备注' : '发送回复'}
                        </button>
                      </div>
                    </form>
                  )}
                </>
              ) : pinnedTicketId !== null && selectedTicketId === pinnedTicketId && detailLoading ? (
                <div className="flex flex-1 flex-col items-center justify-center gap-2 p-10 text-sm text-slate-500">
                  <Loader2 className="h-6 w-6 animate-spin text-slate-400" />
                  <p>正在加载指定工单 #{pinnedTicketId}...</p>
                </div>
              ) : pinnedTicketId !== null && selectedTicketId === pinnedTicketId && detailError ? (
                <div className="flex flex-1 flex-col items-center justify-center gap-3 p-10 text-center text-sm">
                  <p className="font-medium text-rose-700" role="alert">
                    无法打开指定工单 #{pinnedTicketId}：
                    {detailErrObj instanceof Error ? detailErrObj.message : '工单不存在或无权访问'}
                  </p>
                  <button
                    type="button"
                    onClick={() => {
                      setPinnedTicketId(null);
                      const fallbackId = tickets[0]?.id ?? null;
                      setSelectedTicketId(fallbackId);
                      const next = new URLSearchParams(searchParams);
                      if (fallbackId !== null) {
                        next.set('ticketId', String(fallbackId));
                      } else {
                        next.delete('ticketId');
                      }
                      setSearchParams(next, { replace: true });
                    }}
                    className="rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                  >
                    查看当前列表工单
                  </button>
                </div>
              ) : (
                <div className="flex flex-1 items-center justify-center p-10 text-sm text-slate-400">
                  请从左侧队列选择一条工单
                </div>
              )}
            </section>

            {/* Column 3: Ticket Context + Event Audit + Copilot Placeholder */}
            <aside className="flex w-full flex-col gap-4 lg:w-72 xl:w-80">
              <div className="rounded-xl border border-slate-200 bg-white p-4">
                <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-500">
                  工单与 SLA 上下文
                </h3>
                {selectedTicket ? (
                  <dl className="mt-3 space-y-2 text-xs">
                    <div className="flex justify-between">
                      <dt className="text-slate-500">客户姓名</dt>
                      <dd className="font-medium text-slate-900">{selectedTicket.customerName}</dd>
                    </div>
                    <div className="flex justify-between">
                      <dt className="text-slate-500">技能组</dt>
                      <dd className="font-medium text-slate-900">
                        {selectedTicket.skillGroupName ?? '未分配'}
                      </dd>
                    </div>
                    <div className="flex justify-between">
                      <dt className="text-slate-500">负责人</dt>
                      <dd className="font-medium text-slate-900">
                        {selectedTicket.assigneeName ?? '待认领'}
                      </dd>
                    </div>
                    <div className="flex justify-between">
                      <dt className="text-slate-500">Epoch / Version</dt>
                      <dd className="font-mono text-slate-800">
                        #{selectedTicket.assignmentEpoch} / v{selectedTicket.version}
                      </dd>
                    </div>
                    <div className="flex justify-between">
                      <dt className="text-slate-500">首次响应</dt>
                      <dd className="text-slate-800">
                        {selectedTicket.firstRespondedAt ? '已响应' : '待首次响应'}
                      </dd>
                    </div>
                    <div className="pt-1">
                      <dt className="text-slate-500">工单标签</dt>
                      <dd className="mt-1.5 flex flex-wrap gap-1.5">
                        {selectedTicketTags.length === 0 ? (
                          <span className="text-slate-400">暂无标签</span>
                        ) : (
                          selectedTicketTags.map((tag) => (
                            <span
                              key={tag}
                              className="inline-flex items-center gap-1 rounded-md border border-blue-200 bg-blue-50 px-2 py-0.5 text-[11px] font-medium text-blue-800"
                            >
                              <Tag className="h-2.5 w-2.5" />
                              {tag}
                              <button
                                type="button"
                                aria-label={`移除标签 ${tag}`}
                                onClick={() => {
                                  const targetTicketId = selectedTicket.id;
                                  const targetTenantCode = user?.tenantCode;
                                  const nextTags = selectedTicketTags.filter((t) => t !== tag);
                                  updateAgentTicketMeta(targetTicketId, { tags: nextTags })
                                    .then(() => {
                                      setActionError((prev) =>
                                        prev?.ticketId === targetTicketId ? null : prev,
                                      );
                                      invalidateTicketAll(targetTicketId, targetTenantCode);
                                    })
                                    .catch((err) => {
                                      setActionError({
                                        ticketId: targetTicketId,
                                        message: err instanceof Error ? err.message : '移除工单标签失败',
                                      });
                                    });
                                }}
                                className="ml-0.5 rounded text-blue-600 hover:text-blue-900"
                              >
                                <X className="h-2.5 w-2.5" />
                              </button>
                            </span>
                          ))
                        )}
                      </dd>
                    </div>
                  </dl>
                ) : (
                  <p className="mt-3 text-xs text-slate-400">暂无选中工单</p>
                )}
              </div>

              {/* HandoffBrief Card when AI handed off */}
              {handoffBrief && (
                <div className="rounded-xl border border-amber-300 bg-amber-50/80 p-4">
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5 text-xs font-semibold text-amber-900">
                      <AlertTriangle className="h-3.5 w-3.5 text-amber-600" />
                      AI 转人工交接简报
                    </div>
                    <span className="rounded bg-amber-200/80 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-amber-950">
                      {handoffBrief.reason}
                    </span>
                  </div>
                  <dl className="mt-2.5 space-y-1.5 text-xs text-amber-950">
                    {handoffBrief.intent && (
                      <div>
                        <span className="font-medium text-amber-800">识别意图：</span>
                        <span className="font-mono">{handoffBrief.intent}</span>
                      </div>
                    )}
                    {handoffBrief.knowledgeGap && (
                      <div>
                        <span className="font-medium text-amber-800">知识缺口：</span>
                        <span>{handoffBrief.knowledgeGap}</span>
                      </div>
                    )}
                    {handoffBrief.retrievedSummary && (
                      <div>
                        <span className="font-medium text-amber-800">已检索摘要：</span>
                        <span>{handoffBrief.retrievedSummary}</span>
                      </div>
                    )}
                  </dl>
                </div>
              )}

              {/* Event Audit Timeline */}
              <div className="rounded-xl border border-slate-200 bg-white p-4">
                <div className="flex items-center justify-between">
                  <div className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-slate-500">
                    <History className="h-3.5 w-3.5" />
                    事件审计日志
                  </div>
                  {selectedTicket && (
                    <button
                      type="button"
                      onClick={() => setShowTraceDrawer(true)}
                      className="inline-flex items-center gap-1 rounded-md border border-blue-200 bg-blue-50 px-2 py-1 text-[11px] font-medium text-blue-700 hover:bg-blue-100"
                    >
                      <Activity className="h-3 w-3" />
                      查看 AI 执行链路
                    </button>
                  )}
                </div>
                {!detailData || detailData.events.length === 0 ? (
                  <p className="mt-3 text-xs text-slate-400">暂无事件记录</p>
                ) : (
                  <ul className="mt-3 max-h-48 space-y-2 overflow-y-auto text-xs">
                    {detailData.events.map((ev) => (
                      <li key={ev.id} className="rounded-lg bg-slate-50 px-2.5 py-2">
                        <div className="flex items-center justify-between font-mono text-[11px] font-semibold text-slate-800">
                          <span>{ev.eventType}</span>
                          <span className="font-sans font-normal text-slate-500">{ev.actorName}</span>
                        </div>
                      </li>
                    ))}
                  </ul>
                )}
              </div>

              {/* Phase 4: HITL Approvals & AI Copilot SSE */}
              {selectedTicket ? (
                <>
                  <HitlApprovalPanel
                    ticketId={selectedTicket.id}
                    tenantCode={user?.tenantCode}
                    userRole={user?.role}
                    onUpdated={() => {
                      invalidateTicketAll(selectedTicket.id, user?.tenantCode);
                      void queryClient.invalidateQueries({
                        queryKey: ['agent-ticket-messages', user?.tenantCode, selectedTicket.id],
                      });
                    }}
                  />
                  <CopilotDraftPanel
                    ticketId={selectedTicket.id}
                    copilotDraftAllowed={bootstrap?.capabilities?.copilotDraftAllowed ?? true}
                    deploymentMode={bootstrap?.capabilities?.deploymentMode}
                    onFillReply={(draftText, targetTicketId) => {
                      if (!draftScopeKey || targetTicketId !== selectedTicketIdRef.current) return;
                      setAgentMode(draftScopeKey, targetTicketId, 'PUBLIC');
                      setAgentContent(draftScopeKey, targetTicketId, 'PUBLIC', draftText);
                    }}
                    onApplyTag={(tag, targetTicketId) => {
                      if (targetTicketId !== selectedTicketIdRef.current) return;
                      if (selectedTicketTags.includes(tag)) return;
                      const targetTenantCode = user?.tenantCode;
                      updateAgentTicketMeta(targetTicketId, {
                        tags: [...selectedTicketTags, tag],
                      })
                        .then(() => {
                          setActionError((prev) => (prev?.ticketId === targetTicketId ? null : prev));
                          invalidateTicketAll(targetTicketId, targetTenantCode);
                        })
                        .catch((err) => {
                          setActionError({
                            ticketId: targetTicketId,
                            message: err instanceof Error ? err.message : '添加工单标签失败',
                          });
                        });
                    }}
                  />
                </>
              ) : (
                <div className="flex flex-1 flex-col items-center justify-center rounded-xl border border-dashed border-slate-300 bg-white p-5 text-center">
                  <Sparkles className="h-7 w-7 text-blue-500" />
                  <p className="mt-2 text-xs text-slate-500">请先选择工单以使用 HITL 审批与 Copilot 草拟</p>
                </div>
              )}
            </aside>
          </>
        )}
      </main>

      {/* AI Trace Drawer */}
      {showTraceDrawer && selectedTicket && (
        <div
          className="fixed inset-0 z-50 flex justify-end bg-slate-900/40 backdrop-blur-[1px]"
          onClick={() => setShowTraceDrawer(false)}
        >
          <div
            className="flex h-full w-full max-w-lg flex-col bg-white shadow-2xl"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="AI 执行链路 Trace"
          >
            <div className="flex items-center justify-between border-b border-slate-200 px-5 py-4">
              <div>
                <h3 className="text-sm font-semibold text-slate-900">AI 执行链路（Trace Spans）</h3>
                <p className="mt-0.5 font-mono text-xs text-slate-500">{selectedTicket.ticketNo}</p>
              </div>
              <button
                type="button"
                onClick={() => setShowTraceDrawer(false)}
                className="rounded p-1 text-slate-400 hover:bg-slate-100"
                aria-label="关闭 Trace 抽屉"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto p-5">
              {tracesLoading ? (
                <div className="flex items-center gap-2 py-10 text-xs text-slate-500">
                  <Loader2 className="h-4 w-4 animate-spin" />
                  正在加载 AI Trace...
                </div>
              ) : traceSpans.length === 0 ? (
                <p className="py-10 text-center text-xs text-slate-400">
                  当前工单暂无 AI 执行链路记录
                </p>
              ) : (
                <ol className="space-y-3">
                  {traceSpans.map((span) => (
                    <li key={span.id} className="rounded-xl border border-slate-200 bg-slate-50 p-3.5 text-xs">
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-mono font-semibold text-slate-900">{span.spanName}</span>
                        <div className="flex items-center gap-1.5">
                          <span className="rounded bg-white px-1.5 py-0.5 font-mono text-[10px] text-slate-600">
                            {span.latencyMs} ms
                          </span>
                          <span
                            className={`rounded px-1.5 py-0.5 font-mono text-[10px] font-semibold ${
                              span.status === 'OK'
                                ? 'bg-emerald-100 text-emerald-800'
                                : 'bg-amber-100 text-amber-800'
                            }`}
                          >
                            {span.status}
                          </span>
                        </div>
                      </div>
                      <div className="mt-1.5 font-mono text-[11px] text-slate-500">
                        graph={span.graphName} · trace={span.traceId}
                      </div>
                      {span.metadataJson && span.metadataJson !== '{}' && (
                        <pre className="mt-2 overflow-x-auto rounded bg-white p-2 font-mono text-[11px] text-slate-700">
                          {span.metadataJson}
                        </pre>
                      )}
                    </li>
                  ))}
                </ol>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Transfer Modal */}
      {showTransferModal && selectedTicket && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4"
          onClick={() => setShowTransferModal(false)}
        >
          <div
            className="w-full max-w-md rounded-2xl bg-white p-6 shadow-2xl"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="转派工单"
          >
            <div className="flex items-center justify-between border-b border-slate-200 pb-3">
              <h3 className="text-sm font-semibold text-slate-900">
                转派工单 {selectedTicket.ticketNo}
              </h3>
              <button
                type="button"
                onClick={() => setShowTransferModal(false)}
                className="rounded p-1 text-slate-400 hover:bg-slate-100"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4 space-y-3">
              <div>
                <label htmlFor="transfer-group" className="block text-xs font-medium text-slate-700">
                  目标技能组
                </label>
                <select
                  id="transfer-group"
                  value={transferGroupId}
                  onChange={(e) => {
                    setTransferGroupId(e.target.value);
                    setTransferAssigneeId('');
                  }}
                  className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                >
                  {(bootstrap?.allSkillGroups ?? []).map((g) => (
                    <option key={g.id} value={g.id}>
                      {g.name} ({g.groupCode})
                    </option>
                  ))}
                </select>
              </div>
              <div>
                <label htmlFor="transfer-assignee" className="block text-xs font-medium text-slate-700">
                  指定接收坐席（可选，留空转入技能组队列）
                </label>
                <select
                  id="transfer-assignee"
                  value={transferAssigneeId}
                  onChange={(e) => setTransferAssigneeId(e.target.value)}
                  className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                >
                  <option value="">不指定（进入目标技能组待认领队列）</option>
                  {candidateOptions(singleCandidates)}
                </select>
                <p className="mt-1 text-xs text-slate-600">
                  {capacityHint(singleCandidates, transferAssigneeId)}
                </p>
              </div>
              <div>
                <label htmlFor="transfer-reason" className="block text-xs font-medium text-slate-700">
                  转派说明（可选）
                </label>
                <input
                  id="transfer-reason"
                  type="text"
                  value={transferReason}
                  onChange={(e) => setTransferReason(e.target.value)}
                  placeholder="例如：需二线安全专家介入排查"
                  className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                />
              </div>
              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setShowTransferModal(false)}
                  className="rounded-lg border border-slate-200 px-3 py-1.5 text-xs text-slate-700"
                >
                  取消
                </button>
                <button
                  type="button"
                  disabled={!transferGroupId || !canAssign(singleCandidates, transferAssigneeId) || transferMutation.isPending}
                  onClick={() =>
                    transferMutation.mutate({
                      ticketId: selectedTicket.id,
                      tenantCode: user?.tenantCode,
                      targetSkillGroupId: Number(transferGroupId),
                      targetAssigneeId: transferAssigneeId ? Number(transferAssigneeId) : null,
                      reason: transferReason || undefined,
                    })
                  }
                  className="rounded-lg bg-slate-900 px-4 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
                >
                  确认转派
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
      {/* R06b: Batch Handover Modal */}
      {showBatchModal && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4"
          onClick={() => setShowBatchModal(false)}
        >
          <div
            className="w-full max-w-lg rounded-2xl bg-white p-6 shadow-2xl"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="主管批量交接工单"
          >
            <h3 className="text-base font-semibold text-slate-900">
              {batchResult ? '批量交接结果' : `批量交接工单（已选 ${batchSelectedIds.length} 单）`}
            </h3>
            <div className="mt-4 space-y-3 text-xs">
              <fieldset className="space-y-3" hidden={!!batchResult} disabled={batchTransferMutation.isPending}>
                <div>
                  <label htmlFor="batch-group" className="block font-medium text-slate-700">
                    目标技能组（可选，不选则沿用原组）
                  </label>
                  <select
                    id="batch-group"
                    value={batchGroupId}
                    onChange={(e) => {
                      setBatchGroupId(e.target.value);
                      setBatchAssigneeId('');
                    }}
                    className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-xs"
                  >
                    <option value="">沿用原技能组</option>
                    {bootstrap?.allSkillGroups.map((g) => (
                      <option key={g.id} value={g.id}>
                        {g.name}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <label htmlFor="batch-assignee" className="block font-medium text-slate-700">
                    目标接收坐席（可选，不选则退回组内排队）
                  </label>
                  <select
                    id="batch-assignee"
                    value={batchAssigneeId}
                    onChange={(e) => setBatchAssigneeId(e.target.value)}
                    className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-xs"
                  >
                    <option value="">退回目标组排队</option>
                    {candidateOptions(batchCandidates)}
                  </select>
                  <p className="mt-1 text-xs text-slate-600">
                    {capacityHint(batchCandidates, batchAssigneeId)}
                  </p>
                </div>
                <div>
                  <label htmlFor="batch-reason" className="block font-medium text-slate-700">
                    交接原因
                  </label>
                  <input
                    id="batch-reason"
                    type="text"
                    value={batchReason}
                    onChange={(e) => setBatchReason(e.target.value)}
                    placeholder="例如：班次交接 / 人员请假"
                    className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-xs"
                  />
                </div>
                <div>
                  <label htmlFor="batch-note" className="block font-medium text-slate-700">
                    内部交接备注（仅坐席可见）
                  </label>
                  <input
                    id="batch-note"
                    type="text"
                    value={batchHandoverNote}
                    onChange={(e) => setBatchHandoverNote(e.target.value)}
                    placeholder="可选，写入 INTERNAL_NOTE"
                    className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-xs"
                  />
                </div>
              </fieldset>

              {batchResult && (
                <div className="rounded-lg border border-slate-200 bg-slate-50 p-3">
                  <div className="font-medium text-slate-800">
                    执行结果：成功 {batchResult.succeededCount} / 失败 {batchResult.failedCount}（共 {batchResult.total} 单）
                  </div>
                  <ul className="mt-1.5 space-y-1 text-[11px]">
                    {batchResult.results.map((r) => (
                      <li key={r.ticketId} className={r.success ? 'text-emerald-700' : 'text-rose-700'}>
                        工单 #{r.ticketId}：{r.success ? `交接成功（${r.status ?? ''}）` : `失败：${r.error ?? '未知原因'}`}
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setShowBatchModal(false)}
                  className="rounded-lg border border-slate-200 px-3 py-1.5 text-xs text-slate-700"
                >
                  关闭
                </button>
                <button
                  type="button"
                  hidden={!!batchResult}
                  disabled={batchSelectedIds.length === 0 || !canAssign(batchCandidates, batchAssigneeId) || batchTransferMutation.isPending}
                  onClick={() =>
                    batchTransferMutation.mutate({
                      ticketIds: batchSelectedIds,
                      expectedAssigneeId: handoverFrom,
                      targetSkillGroupId: batchGroupId ? Number(batchGroupId) : null,
                      targetAssigneeId: batchAssigneeId ? Number(batchAssigneeId) : null,
                      reason: batchReason.trim() || undefined,
                      handoverNote: batchHandoverNote.trim() || undefined,
                    })
                  }
                  className="rounded-lg bg-slate-900 px-4 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
                >
                  确认批量交接
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
