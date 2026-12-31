import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  BookOpen,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  FileText,
  Loader2,
  Plus,
  RotateCcw,
  Search,
  Send,
  Star,
  Tag,
  Ticket as TicketIcon,
  X,
} from 'lucide-react';
import {
  closePortalTicket,
  createPortalTicket,
  fetchPortalKbArticleDetail,
  fetchPortalKbArticles,
  fetchPortalServiceCategories,
  fetchPortalTicketDetail,
  fetchPortalTicketMessages,
  fetchPortalTickets,
  fetchPortalUnreadCounts,
  markPortalTicketRead,
  reopenPortalTicket,
  sendPortalTicketMessage,
  submitPortalCsat,
} from '../api/endpoints';
import { AppShellHeader } from '../components/AppShellHeader';
import { CitationChips } from '../components/CitationChips';
import { SlaBadge } from '../components/SlaBadge';
import { useTicketRealtime } from '../hooks/useTicketRealtime';
import { useAuthStore } from '../store/authStore';
import {
  buildDraftScopeKey,
  buildTicketDraftKey,
  EMPTY_PORTAL_DRAFT,
  useTicketDraftStore,
} from '../store/ticketDraftStore';
import type { Ticket, TicketMessage } from '../types/api';

const IS_DEMO_BUILD = import.meta.env.VITE_DEMO_MODE === 'true';

const CATEGORY_LABELS: Record<string, string> = {
  ACCOUNT_AUTH: '账号与权限',
  BILLING_REFUND: '账单与退款',
  API_INTEGRATION: 'API 集成排障',
  QUOTA_SUBSCRIPTION: '订阅与配额',
  SECURITY_COMPLIANCE: '安全与合规',
  CUSTOMS_CLEARANCE: '跨境清关异常',
  WAYBILL_CLAIMS: '国际运单与理赔',
};

const TENANT_CATEGORIES: Record<string, string[]> = {
  yunfan: ['ACCOUNT_AUTH', 'BILLING_REFUND', 'API_INTEGRATION', 'QUOTA_SUBSCRIPTION', 'SECURITY_COMPLIANCE'],
  xinghe: ['CUSTOMS_CLEARANCE', 'WAYBILL_CLAIMS'],
};

function generateClientRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `req-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function parseTags(tagsJson: string): string[] {
  try {
    const parsed = JSON.parse(tagsJson);
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

export function PortalPage() {
  const user = useAuthStore((s) => s.user);
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();

  const selectedTicketId = useMemo(() => {
    const raw = searchParams.get('ticketId');
    const parsed = raw ? Number(raw) : NaN;
    return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
  }, [searchParams]);

  const [activeTab, setActiveTab] = useState<'kb' | 'tickets'>(
    selectedTicketId !== null ? 'tickets' : 'kb',
  );
  const [category, setCategory] = useState<string>('');
  const [searchInput, setSearchInput] = useState<string>('');
  const [keyword, setKeyword] = useState<string>('');
  const [page, setPage] = useState<number>(1);
  const [selectedDocId, setSelectedDocId] = useState<number | null>(null);

  // Ticket states
  const [ticketPageNum, setTicketPageNum] = useState<number>(1);
  const selectedTicketIdRef = useRef<number | null>(selectedTicketId);
  selectedTicketIdRef.current = selectedTicketId;
  const createRequestIdRef = useRef<{ signature: string; id: string } | null>(null);
  const sendRequestIdsRef = useRef<Record<string, { signature: string; id: string }>>({});

  useEffect(() => {
    if (selectedTicketId !== null) setActiveTab('tickets');
  }, [selectedTicketId]);

  function openTicket(ticketId: number | null, replace = false) {
    if (ticketId === selectedTicketId) return;
    const next = new URLSearchParams(searchParams);
    if (ticketId === null) next.delete('ticketId');
    else next.set('ticketId', String(ticketId));
    setSearchParams(next, { replace });
  }

  const portalTimelineRef = useRef<HTMLDivElement | null>(null);
  const [showCreateModal, setShowCreateModal] = useState(false);
  const [newTitle, setNewTitle] = useState('');
  const [newDesc, setNewDesc] = useState('');
  const [newCategory, setNewCategory] = useState('');
  const [newPriority, setNewPriority] = useState('');
  const [requestHuman, setRequestHuman] = useState(false);

  const draftScopeKey = buildDraftScopeKey(user?.tenantId, user?.userId);
  const selectedDraftKey =
    draftScopeKey && selectedTicketId !== null ? buildTicketDraftKey(draftScopeKey, selectedTicketId) : null;
  const currentDraft =
    useTicketDraftStore((s) => (selectedDraftKey ? s.portalDrafts[selectedDraftKey] : undefined)) ??
    EMPTY_PORTAL_DRAFT;
  const setPortalReply = useTicketDraftStore((s) => s.setPortalReply);
  const clearPortalReplyIfVersionMatches = useTicketDraftStore((s) => s.clearPortalReplyIfVersionMatches);
  const setPortalCsatScore = useTicketDraftStore((s) => s.setPortalCsatScore);
  const setPortalCsatComment = useTicketDraftStore((s) => s.setPortalCsatComment);
  const clearPortalCsatIfVersionMatches = useTicketDraftStore((s) => s.clearPortalCsatIfVersionMatches);

  const replyText = currentDraft.replyContent;
  const replyVersion = currentDraft.replyVersion;
  const csatScore = currentDraft.csatScore;
  const csatComment = currentDraft.csatComment;
  const csatVersion = currentDraft.csatVersion;

  const [pendingSendKeys, setPendingSendKeys] = useState<Record<string, number>>({});
  const [pendingCsatKeys, setPendingCsatKeys] = useState<Record<string, number>>({});
  const [actionError, setActionError] = useState<{ ticketId: number | null; message: string } | null>(null);

  const isCurrentSendPending = selectedDraftKey ? (pendingSendKeys[selectedDraftKey] ?? 0) > 0 : false;
  const isCurrentCsatPending = selectedDraftKey ? (pendingCsatKeys[selectedDraftKey] ?? 0) > 0 : false;
  const visibleActionError =
    actionError && (actionError.ticketId === null || actionError.ticketId === selectedTicketId)
      ? actionError.message
      : null;

  const pageSize = 12;

  // KB queries
  const {
    data: articlePage,
    isLoading,
    isError,
    error,
    refetch,
  } = useQuery({
    queryKey: ['portal-kb', user?.tenantCode, category, keyword, page],
    queryFn: () =>
      fetchPortalKbArticles({
        category: category || undefined,
        keyword: keyword || undefined,
        page,
        size: pageSize,
      }),
    enabled: activeTab === 'kb',
  });

  const {
    data: serviceCategories,
    isLoading: categoriesLoading,
    isError: categoriesError,
    refetch: refetchCategories,
  } = useQuery({
    queryKey: ['portal-service-categories', user?.tenantCode],
    queryFn: () => fetchPortalServiceCategories(),
    staleTime: 60_000,
  });

  const categoryLabels = useMemo(() => {
    const merged: Record<string, string> = { ...CATEGORY_LABELS };
    for (const item of serviceCategories ?? []) {
      if (item.categoryCode && item.name) {
        merged[item.categoryCode] = item.name;
      }
    }
    return merged;
  }, [serviceCategories]);

  const availableCategories = useMemo(() => {
    const configured = (serviceCategories ?? [])
      .filter((item) => item.active && item.categoryCode)
      .map((item) => item.categoryCode);
    if (configured.length > 0) {
      return configured;
    }
    if (IS_DEMO_BUILD && !categoriesLoading && !categoriesError) {
      return TENANT_CATEGORIES[user?.tenantCode ?? 'yunfan'] ?? [];
    }
    return [];
  }, [serviceCategories, categoriesLoading, categoriesError, user?.tenantCode]);

  useEffect(() => {
    if (availableCategories.length === 0) {
      if (newCategory !== '') {
        setNewCategory('');
      }
      return;
    }
    if (!newCategory || !availableCategories.includes(newCategory)) {
      setNewCategory(availableCategories[0]);
    }
  }, [availableCategories, newCategory]);

  const canSubmitTicket =
    !categoriesLoading &&
    !categoriesError &&
    availableCategories.length > 0 &&
    availableCategories.includes(newCategory);

  const {
    data: detailDoc,
    isLoading: detailLoading,
    isError: detailError,
  } = useQuery({
    queryKey: ['portal-kb-detail', user?.tenantCode, selectedDocId],
    queryFn: () => fetchPortalKbArticleDetail(selectedDocId!),
    enabled: selectedDocId !== null,
  });

  const ticketPageSize = 15;

  // Ticket queries
  const {
    data: ticketPage,
    isLoading: ticketsLoading,
    isError: ticketsError,
    refetch: refetchTickets,
  } = useQuery({
    queryKey: ['portal-tickets', user?.tenantCode, ticketPageNum],
    queryFn: () => fetchPortalTickets({ page: ticketPageNum, size: ticketPageSize }),
    enabled: activeTab === 'tickets',
  });

  const ticketTotalPages = Math.max(1, Math.ceil((ticketPage?.total ?? 0) / ticketPageSize));

  // A delayed list can omit a newly created ticket or a deep link. Only default an empty URL.
  const firstTicketId = ticketPage?.items[0]?.id;
  useEffect(() => {
    if (activeTab !== 'tickets' || selectedTicketId !== null || firstTicketId === undefined) return;
    const next = new URLSearchParams(searchParams);
    next.set('ticketId', String(firstTicketId));
    setSearchParams(next, { replace: true });
  }, [activeTab, selectedTicketId, firstTicketId, searchParams, setSearchParams]);

  const {
    data: ticketDetail,
    isLoading: ticketDetailLoading,
    isError: ticketDetailError,
    error: ticketDetailErrObj,
  } = useQuery({
    queryKey: ['portal-ticket-detail', user?.tenantCode, selectedTicketId],
    queryFn: () => fetchPortalTicketDetail(selectedTicketId!),
    enabled: activeTab === 'tickets' && selectedTicketId !== null,
  });

  const { data: ticketMessages = [] } = useQuery({
    queryKey: ['portal-ticket-messages', user?.tenantCode, selectedTicketId],
    queryFn: () => fetchPortalTicketMessages(selectedTicketId!, 0),
    enabled: activeTab === 'tickets' && selectedTicketId !== null,
  });

  const portalTicketIds = useMemo(() => (ticketPage?.items ?? []).map((t) => t.id), [ticketPage?.items]);
  const { data: portalUnreadCounts = {} } = useQuery({
    queryKey: ['portal-unread-counts', user?.tenantCode, portalTicketIds.join(',')],
    queryFn: () => fetchPortalUnreadCounts(portalTicketIds),
    enabled: activeTab === 'tickets' && portalTicketIds.length > 0,
    retry: false,
  });

  const readSeq = ticketMessages.reduce((seq, m) =>
    m.ticketId === selectedTicketId ? Math.max(seq, m.msgSeq) : seq, 0);
  useEffect(() => {
    if (activeTab === 'tickets' && selectedTicketId !== null && readSeq > 0) {
      void markPortalTicketRead(selectedTicketId, readSeq).then(() => {
        void queryClient.invalidateQueries({ queryKey: ['portal-unread-counts', user?.tenantCode] });
      }).catch(() => { /* Retry on the next message or visit. */ });
    }
  }, [activeTab, selectedTicketId, readSeq, queryClient, user?.tenantCode]);

  const selectedTicket: Ticket | undefined =
    ticketDetail ?? ticketPage?.items.find((t) => t.id === selectedTicketId);

  useEffect(() => {
    if (portalTimelineRef.current) {
      portalTimelineRef.current.scrollTop = portalTimelineRef.current.scrollHeight;
    }
  }, [selectedTicketId, ticketMessages.length]);

  const realtimeTopics = useMemo(() => {
    if (!user || !selectedTicketId || activeTab !== 'tickets') return [];
    return [
      `/topic/tenant/${user.tenantId}/customer/${user.userId}/queue`,
      `/topic/tenant/${user.tenantId}/ticket/${selectedTicketId}`,
    ];
  }, [user, selectedTicketId, activeTab]);

  useTicketRealtime({
    topics: realtimeTopics,
    enabled: activeTab === 'tickets' && selectedTicketId !== null,
    onFrame: (frame) => {
      const currentTicketId = selectedTicketIdRef.current;
      if (frame.type === 'UNREAD_CHANGED' && typeof frame.ticketId === 'number') {
        const queue = { queryKey: ['portal-tickets', user?.tenantCode] };
        // A message can arrive during the very first load of a newly selected filter.
        void queryClient.cancelQueries(queue).then(() => queryClient.invalidateQueries(queue));
        void queryClient.invalidateQueries({ queryKey: ['portal-unread-counts', user?.tenantCode] });
      }
      if (frame.type === 'MESSAGE_CREATED' && frame.message && typeof frame.ticketId === 'number') {
        const incoming = frame.message as TicketMessage;
        if (incoming.ticketId === frame.ticketId && frame.ticketId !== currentTicketId) {
          void queryClient.invalidateQueries({ queryKey: ['portal-unread-counts', user?.tenantCode] });
          return;
        }
        if (incoming.ticketId === frame.ticketId && frame.ticketId === currentTicketId) {
          queryClient.setQueryData<TicketMessage[]>(
            ['portal-ticket-messages', user?.tenantCode, frame.ticketId],
            (prev = []) => (prev.some((m) => m.id === incoming.id) ? prev : [...prev, incoming]),
          );
        }
      }
      if (frame.type === 'TICKET_UPDATED') {
        void queryClient.invalidateQueries({ queryKey: ['portal-tickets', user?.tenantCode] });
        const targetTicketId = typeof frame.ticketId === 'number' ? frame.ticketId : currentTicketId;
        if (targetTicketId) {
          void queryClient.invalidateQueries({
            queryKey: ['portal-ticket-detail', user?.tenantCode, targetTicketId],
          });
        }
      }
    },
    onReconnect: () => {
      const targetTenantCode = user?.tenantCode;
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', targetTenantCode] });
      void queryClient.invalidateQueries({ queryKey: ['portal-unread-counts', targetTenantCode] });
      const targetTicketId = selectedTicketIdRef.current;
      if (!targetTicketId) return;
      void queryClient.invalidateQueries({ queryKey: ['portal-ticket-detail', targetTenantCode, targetTicketId] });
      const current = queryClient.getQueryData<TicketMessage[]>([
        'portal-ticket-messages',
        targetTenantCode,
        targetTicketId,
      ]);
      const maxSeq = current && current.length > 0 ? Math.max(...current.map((m) => m.msgSeq)) : 0;
      void fetchPortalTicketMessages(targetTicketId, maxSeq).then((delta) => {
        if (delta.length === 0 || selectedTicketIdRef.current !== targetTicketId) return;
        const validDelta = delta.filter((d) => d.ticketId === targetTicketId);
        if (validDelta.length === 0) return;
        queryClient.setQueryData<TicketMessage[]>(
          ['portal-ticket-messages', targetTenantCode, targetTicketId],
          (prev = []) => {
            const seen = new Set(prev.map((m) => m.id));
            return [...prev, ...validDelta.filter((d) => !seen.has(d.id))].sort((a, b) => a.msgSeq - b.msgSeq);
          },
        );
      }).catch(() => {
        void queryClient.invalidateQueries({ queryKey: ['portal-ticket-messages', targetTenantCode, targetTicketId] });
      });
    },
  });

  // Mutations
  const createMutation = useMutation({
    mutationFn: (vars: {
      title: string;
      description: string;
      category: string;
      priority?: string;
      requestHuman: boolean;
      clientRequestId: string;
    }) =>
      createPortalTicket({
        title: vars.title,
        description: vars.description,
        category: vars.category,
        priority: vars.priority,
        requestHuman: vars.requestHuman,
        clientRequestId: vars.clientRequestId,
      }),
    onSuccess: (created) => {
      createRequestIdRef.current = null;
      setShowCreateModal(false);
      setNewTitle('');
      setNewDesc('');
      setNewPriority('');
      setRequestHuman(false);
      setActionError(null);
      setTicketPageNum(1);
      queryClient.setQueryData<{ items: Ticket[]; total: number; page: number; size: number }>(
        ['portal-tickets', user?.tenantCode, 1],
        (prev) => {
          if (!prev) return prev;
          if (prev.items.some((t) => t.id === created.id)) return prev;
          return {
            ...prev,
            items: [created, ...prev.items],
            total: prev.total + 1,
          };
        },
      );
      openTicket(created.id);
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', user?.tenantCode] });
    },
    onError: (err) =>
      setActionError({ ticketId: null, message: err instanceof Error ? err.message : '提交工单失败' }),
  });

  const sendMsgMutation = useMutation({
    mutationFn: (vars: {
      scopeKey: string;
      tenantCode?: string;
      ticketId: number;
      content: string;
      draftVersion: number;
      clientRequestId: string;
    }) => sendPortalTicketMessage(vars.ticketId, vars.content, vars.clientRequestId),
    onMutate: (vars) => {
      const pendingKey = buildTicketDraftKey(vars.scopeKey, vars.ticketId);
      setPendingSendKeys((prev) => ({ ...prev, [pendingKey]: (prev[pendingKey] ?? 0) + 1 }));
      return { pendingKey };
    },
    onSuccess: (saved, vars) => {
      const reqKey = buildTicketDraftKey(vars.scopeKey, vars.ticketId);
      delete sendRequestIdsRef.current[reqKey];
      clearPortalReplyIfVersionMatches(vars.scopeKey, vars.ticketId, vars.draftVersion);
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      queryClient.setQueryData<TicketMessage[]>(
        ['portal-ticket-messages', vars.tenantCode, vars.ticketId],
        (prev = []) => (prev.some((m) => m.id === saved.id) ? prev : [...prev, saved]),
      );
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', vars.tenantCode] });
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

  const reopenMutation = useMutation({
    mutationFn: (vars: { ticketId: number; tenantCode?: string }) => reopenPortalTicket(vars.ticketId),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', vars.tenantCode] });
      void queryClient.invalidateQueries({
        queryKey: ['portal-ticket-detail', vars.tenantCode, vars.ticketId],
      });
    },
    onError: (err, vars) =>
      setActionError({
        ticketId: vars.ticketId,
        message: err instanceof Error ? err.message : '重开工单失败',
      }),
  });

  const closeMutation = useMutation({
    mutationFn: (vars: { ticketId: number; tenantCode?: string }) => closePortalTicket(vars.ticketId),
    onSuccess: (_res, vars) => {
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', vars.tenantCode] });
      void queryClient.invalidateQueries({
        queryKey: ['portal-ticket-detail', vars.tenantCode, vars.ticketId],
      });
    },
    onError: (err, vars) =>
      setActionError({
        ticketId: vars.ticketId,
        message: err instanceof Error ? err.message : '关闭工单失败',
      }),
  });

  const csatMutation = useMutation({
    mutationFn: (vars: {
      scopeKey: string;
      tenantCode?: string;
      ticketId: number;
      score: number;
      comment: string;
      draftVersion: number;
    }) => submitPortalCsat(vars.ticketId, vars.score, vars.comment),
    onMutate: (vars) => {
      const pendingKey = buildTicketDraftKey(vars.scopeKey, vars.ticketId);
      setPendingCsatKeys((prev) => ({ ...prev, [pendingKey]: (prev[pendingKey] ?? 0) + 1 }));
      return { pendingKey };
    },
    onSuccess: (_res, vars) => {
      clearPortalCsatIfVersionMatches(vars.scopeKey, vars.ticketId, vars.draftVersion);
      setActionError((prev) => (prev?.ticketId === vars.ticketId ? null : prev));
      void queryClient.invalidateQueries({ queryKey: ['portal-tickets', vars.tenantCode] });
      void queryClient.invalidateQueries({
        queryKey: ['portal-ticket-detail', vars.tenantCode, vars.ticketId],
      });
    },
    onError: (err, vars) =>
      setActionError({
        ticketId: vars.ticketId,
        message: err instanceof Error ? err.message : '提交评价失败',
      }),
    onSettled: (_data, _error, _vars, ctx) => {
      if (!ctx?.pendingKey) return;
      setPendingCsatKeys((prev) => {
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

  const totalPages = articlePage ? Math.max(1, Math.ceil(articlePage.total / articlePage.size)) : 1;

  const handleSearch = () => {
    setKeyword(searchInput.trim());
    setPage(1);
  };

  const handleCreateSubmit = (e: FormEvent) => {
    e.preventDefault();
    if (!newTitle.trim() || !newDesc.trim() || !canSubmitTicket || createMutation.isPending) return;
    const title = newTitle.trim();
    const description = newDesc.trim();
    const priority = newPriority || undefined;
    const signature = JSON.stringify([title, description, newCategory, priority ?? '', requestHuman]);
    const clientRequestId =
      createRequestIdRef.current?.signature === signature
        ? createRequestIdRef.current.id
        : generateClientRequestId();
    createRequestIdRef.current = { signature, id: clientRequestId };
    createMutation.mutate({
      title,
      description,
      category: newCategory,
      priority,
      requestHuman,
      clientRequestId,
    });
  };

  const handleSendReply = (e: FormEvent) => {
    e.preventDefault();
    if (!replyText.trim() || !selectedTicketId || !draftScopeKey || isCurrentSendPending) return;
    const content = replyText.trim();
    const reqKey = buildTicketDraftKey(draftScopeKey, selectedTicketId);
    const signature = `${replyVersion}:${content}`;
    const existing = sendRequestIdsRef.current[reqKey];
    const clientRequestId = existing?.signature === signature ? existing.id : generateClientRequestId();
    sendRequestIdsRef.current[reqKey] = { signature, id: clientRequestId };
    sendMsgMutation.mutate({
      scopeKey: draftScopeKey,
      tenantCode: user?.tenantCode,
      ticketId: selectedTicketId,
      content,
      draftVersion: replyVersion,
      clientRequestId,
    });
  };

  return (
    <div className="min-h-screen bg-slate-50">
      <AppShellHeader />

      <main className="mx-auto max-w-[1280px] px-4 py-6 sm:px-6">
        {/* Top Portal Sub-Nav */}
        <div className="flex flex-col justify-between gap-4 border-b border-slate-200 pb-5 sm:flex-row sm:items-center">
          <div>
            <h1 className="text-xl font-semibold text-slate-900">
              {user?.tenantName} · 客户自助支持门户
            </h1>
            <p className="mt-1 text-sm text-slate-500">
              检索本租户专属帮助文档，或提交工单获取 AI 与人工坐席协同支持
            </p>
          </div>
          <div className="inline-flex rounded-lg border border-slate-200 bg-white p-1">
            <button
              type="button"
              onClick={() => setActiveTab('kb')}
              className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition ${
                activeTab === 'kb' ? 'bg-slate-900 text-white' : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              <BookOpen className="h-4 w-4" />
              自助知识库
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('tickets')}
              className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition ${
                activeTab === 'tickets' ? 'bg-slate-900 text-white' : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              <TicketIcon className="h-4 w-4" />
              我的工单
            </button>
          </div>
        </div>

        {activeTab === 'tickets' ? (
          <div className="mt-6 flex flex-col gap-5 lg:flex-row">
            {/* Left: My Tickets List */}
            <section className="flex w-full flex-col rounded-xl border border-slate-200 bg-white shadow-sm lg:w-96">
              <div className="flex items-center justify-between border-b border-slate-200 px-4 py-3">
                <h2 className="text-sm font-semibold text-slate-900">
                  我的工单 ({ticketPage?.total ?? 0})
                </h2>
                <button
                  type="button"
                  onClick={() => setShowCreateModal(true)}
                  className="inline-flex items-center gap-1 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
                >
                  <Plus className="h-3.5 w-3.5" />
                  新建工单
                </button>
              </div>

              {ticketsLoading ? (
                <div className="flex items-center justify-center py-12 text-xs text-slate-500">
                  <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                  正在加载我的工单...
                </div>
              ) : ticketsError ? (
                <div className="p-5 text-center text-xs text-red-700">
                  加载失败
                  <button type="button" onClick={() => void refetchTickets()} className="ml-2 underline">
                    重试
                  </button>
                </div>
              ) : !ticketPage || ticketPage.items.length === 0 ? (
                <div className="p-10 text-center text-xs text-slate-500">
                  暂无工单，点击右上角「新建工单」发起咨询
                </div>
              ) : (
                <div className="max-h-[620px] divide-y divide-slate-100 overflow-y-auto">
                  {ticketPage.items.map((t) => {
                    const active = t.id === selectedTicket?.id;
                    return (
                      <button
                        key={t.id}
                        type="button"
                        onClick={() => {
                          openTicket(t.id);
                          setActionError(null);
                        }}
                        className={`w-full px-4 py-3.5 text-left transition ${
                          active ? 'bg-blue-50/70' : 'hover:bg-slate-50'
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2 text-xs">
                          <span className="font-mono font-medium text-slate-500">{t.ticketNo}</span>
                          <div className="flex items-center gap-1.5">
                            {(portalUnreadCounts[String(t.id)] ?? 0) > 0 && (
                              <span
                                data-testid={`portal-unread-${t.id}`}
                                className="rounded-full bg-rose-500 px-1.5 py-0.5 text-[10px] font-bold text-white"
                              >
                                {portalUnreadCounts[String(t.id)]}
                              </span>
                            )}
                            <span className="rounded bg-slate-100 px-1.5 py-0.5 font-mono text-[10px] text-slate-700">
                              {t.status}
                            </span>
                          </div>
                        </div>
                        <p className="mt-1.5 line-clamp-2 text-sm font-medium text-slate-900">{t.title}</p>
                        <div className="mt-2 flex items-center justify-between">
                          <span className="text-[11px] text-slate-500">
                            {categoryLabels[t.category] ?? t.category} · {t.priority}
                          </span>
                          <SlaBadge ticket={t} />
                        </div>
                      </button>
                    );
                  })}
                </div>
              )}
              {ticketPage && ticketPage.total > 0 && (
                <div className="flex items-center justify-between border-t border-slate-200 px-4 py-2.5 text-xs text-slate-600">
                  <span>
                    第 {ticketPage.page} / {ticketTotalPages} 页
                  </span>
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      disabled={ticketPageNum <= 1}
                      onClick={() => setTicketPageNum((p) => Math.max(1, p - 1))}
                      className="inline-flex items-center gap-0.5 rounded border border-slate-200 px-2 py-1 hover:bg-slate-50 disabled:opacity-40"
                    >
                      <ChevronLeft className="h-3.5 w-3.5" />
                      上一页
                    </button>
                    <button
                      type="button"
                      disabled={ticketPageNum >= ticketTotalPages}
                      onClick={() => setTicketPageNum((p) => Math.min(ticketTotalPages, p + 1))}
                      className="inline-flex items-center gap-0.5 rounded border border-slate-200 px-2 py-1 hover:bg-slate-50 disabled:opacity-40"
                    >
                      下一页
                      <ChevronRight className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
              )}
            </section>

            {/* Right: Conversation + Actions + CSAT */}
            <section className="flex flex-1 flex-col rounded-xl border border-slate-200 bg-white shadow-sm">
              {selectedTicket ? (
                <>
                  <div className="flex flex-wrap items-start justify-between gap-3 border-b border-slate-200 px-5 py-4">
                    <div>
                      <div className="flex flex-wrap items-center gap-2 text-xs text-slate-500">
                        <span className="font-mono font-semibold text-slate-700">{selectedTicket.ticketNo}</span>
                        <span>·</span>
                        <span>状态：{selectedTicket.status}</span>
                        <span>·</span>
                        <SlaBadge ticket={selectedTicket} />
                      </div>
                      <h2 className="mt-1.5 text-base font-semibold text-slate-900">
                        {selectedTicket.title}
                      </h2>
                    </div>

                    <div className="flex items-center gap-2">
                      {selectedTicket.status === 'RESOLVED' && (
                        <button
                          type="button"
                          disabled={reopenMutation.isPending}
                          onClick={() =>
                            reopenMutation.mutate({
                              ticketId: selectedTicket.id,
                              tenantCode: user?.tenantCode,
                            })
                          }
                          className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                        >
                          <RotateCcw className="h-3.5 w-3.5" />
                          重开工单
                        </button>
                      )}
                      {selectedTicket.status === 'WAITING_CUSTOMER' && (
                        <>
                          <button
                            type="button"
                            disabled={closeMutation.isPending}
                            onClick={() =>
                              closeMutation.mutate({
                                ticketId: selectedTicket.id,
                                tenantCode: user?.tenantCode,
                              })
                            }
                            className="inline-flex items-center gap-1 rounded-lg bg-emerald-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-emerald-700"
                          >
                            <CheckCircle2 className="h-3.5 w-3.5" />
                            已解决
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              if (draftScopeKey && !replyText.trim()) {
                                setPortalReply(draftScopeKey, selectedTicket.id, '仍需帮助，请继续协助排查：');
                              }
                            }}
                            className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                          >
                            仍需帮助
                          </button>
                        </>
                      )}
                      {selectedTicket.status !== 'CLOSED' &&
                        ['QUEUED', 'RESOLVED'].includes(selectedTicket.status) && (
                          <button
                            type="button"
                            disabled={closeMutation.isPending}
                            onClick={() =>
                              closeMutation.mutate({
                                ticketId: selectedTicket.id,
                                tenantCode: user?.tenantCode,
                              })
                            }
                            className="inline-flex items-center gap-1 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
                          >
                            <CheckCircle2 className="h-3.5 w-3.5" />
                            确认关单
                          </button>
                        )}
                    </div>
                  </div>

                  {visibleActionError && (
                    <div className="mx-5 mt-3 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700">
                      {visibleActionError}
                    </div>
                  )}

                  {/* Messages Timeline (PUBLIC only) */}
                  <div
                    ref={portalTimelineRef}
                    className="flex-1 space-y-3 overflow-y-auto p-5"
                    style={{ maxHeight: 420 }}
                  >
                    {ticketMessages.length === 0 ? (
                      <p className="py-10 text-center text-xs text-slate-400">暂无对话消息</p>
                    ) : (
                      ticketMessages.map((msg) => {
                        const isMine = msg.senderType === 'CUSTOMER';
                        return (
                          <div
                            key={msg.id}
                            className={`flex flex-col ${isMine ? 'items-end' : 'items-start'}`}
                          >
                            <div className="mb-1 text-[11px] text-slate-400">
                              {msg.senderName} · #{msg.msgSeq}
                            </div>
                            <div
                              className={`max-w-[80%] whitespace-pre-line rounded-xl px-4 py-2.5 text-sm leading-6 ${
                                isMine
                                  ? 'bg-slate-900 text-white'
                                  : 'border border-slate-200 bg-slate-50 text-slate-800'
                              }`}
                            >
                              {msg.content}
                            </div>
                            {!isMine && <CitationChips citationsJson={msg.citationsJson} />}
                          </div>
                        );
                      })
                    )}
                  </div>

                  {/* CSAT Evaluation Card when RESOLVED or CLOSED */}
                  {(selectedTicket.status === 'RESOLVED' || selectedTicket.status === 'CLOSED') && (
                    <div className="mx-5 mb-4 rounded-xl border border-amber-200 bg-amber-50/70 p-4">
                      {selectedTicket.csatScore ? (
                        <div className="flex items-center justify-between text-xs text-amber-900">
                          <span className="font-semibold">
                            已提交满意度评价：{selectedTicket.csatScore} / 5 星
                          </span>
                          {selectedTicket.csatComment && (
                            <span className="text-amber-700">「{selectedTicket.csatComment}」</span>
                          )}
                        </div>
                      ) : (
                        <div className="space-y-2.5">
                          <div className="text-xs font-semibold text-amber-900">
                            服务满意度评价（CSAT）
                          </div>
                          <div className="flex items-center gap-1.5">
                            {[1, 2, 3, 4, 5].map((star) => (
                              <button
                                key={star}
                                type="button"
                                aria-label={`评分 ${star} 星`}
                                onClick={() => {
                                  if (draftScopeKey) {
                                    setPortalCsatScore(draftScopeKey, selectedTicket.id, star);
                                  }
                                }}
                                className="p-0.5"
                              >
                                <Star
                                  className={`h-5 w-5 ${
                                    star <= csatScore
                                      ? 'fill-amber-400 text-amber-500'
                                      : 'text-slate-300'
                                  }`}
                                />
                              </button>
                            ))}
                            <span className="ml-2 text-xs text-amber-800">{csatScore} 星</span>
                          </div>
                          <div className="flex gap-2">
                            <input
                              type="text"
                              value={csatComment}
                              onChange={(e) => {
                                if (draftScopeKey) {
                                  setPortalCsatComment(draftScopeKey, selectedTicket.id, e.target.value);
                                }
                              }}
                              placeholder="欢迎补充服务改进建议（可选）"
                              className="flex-1 rounded-lg border border-amber-200 bg-white px-3 py-1.5 text-xs outline-none focus:border-amber-500"
                            />
                            <button
                              type="button"
                              disabled={isCurrentCsatPending}
                              onClick={() => {
                                if (!draftScopeKey || isCurrentCsatPending) return;
                                csatMutation.mutate({
                                  scopeKey: draftScopeKey,
                                  tenantCode: user?.tenantCode,
                                  ticketId: selectedTicket.id,
                                  score: csatScore,
                                  comment: csatComment,
                                  draftVersion: csatVersion,
                                });
                              }}
                              className="rounded-lg bg-amber-600 px-3.5 py-1.5 text-xs font-medium text-white hover:bg-amber-700"
                            >
                              提交评价
                            </button>
                          </div>
                        </div>
                      )}
                    </div>
                  )}

                  {/* Message Input */}
                  {selectedTicket.status === 'CLOSED' ? (
                    <div className="border-t border-slate-200 bg-slate-50 px-5 py-3 text-center text-xs text-slate-500">
                      该工单已关闭，如需继续咨询请新建工单
                    </div>
                  ) : (
                    <form
                      onSubmit={handleSendReply}
                      className="flex items-center gap-2 border-t border-slate-200 p-4"
                    >
                      <input
                        type="text"
                        value={replyText}
                        onChange={(e) => {
                          if (draftScopeKey) {
                            setPortalReply(draftScopeKey, selectedTicket.id, e.target.value);
                          }
                        }}
                        placeholder="输入补充说明或回复坐席..."
                        className="flex-1 rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                      />
                      <button
                        type="submit"
                        disabled={isCurrentSendPending || !replyText.trim()}
                        className="inline-flex items-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-sm font-medium text-white hover:bg-slate-800 disabled:opacity-50"
                      >
                        <Send className="h-4 w-4" />
                        发送
                      </button>
                    </form>
                  )}
                </>
              ) : selectedTicketId !== null && ticketDetailLoading ? (
                <div className="flex flex-1 flex-col items-center justify-center gap-2 p-12 text-center text-sm text-slate-500">
                  <Loader2 className="h-6 w-6 animate-spin text-slate-400" />
                  <p>正在加载指定工单 #{selectedTicketId}...</p>
                </div>
              ) : selectedTicketId !== null && ticketDetailError ? (
                <div className="flex flex-1 flex-col items-center justify-center gap-3 p-12 text-center text-sm">
                  <TicketIcon className="h-10 w-10 text-rose-300" />
                  <p className="font-medium text-rose-700" role="alert">
                    无法打开指定工单 #{selectedTicketId}：
                    {ticketDetailErrObj instanceof Error ? ticketDetailErrObj.message : '工单不存在或无权访问'}
                  </p>
                  <button
                    type="button"
                    onClick={() => {
                      openTicket(ticketPage?.items[0]?.id ?? null, true);
                    }}
                    className="rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
                  >
                    查看当前列表工单
                  </button>
                </div>
              ) : (
                <div className="flex flex-1 flex-col items-center justify-center p-12 text-center text-sm text-slate-400">
                  <TicketIcon className="h-10 w-10 text-slate-300" />
                  <p className="mt-3">请从左侧选择工单或点击「新建工单」发起咨询</p>
                </div>
              )}
            </section>
          </div>
        ) : (
          <div className="mt-6 space-y-5">
            {/* Search & Category Filter */}
            <div className="rounded-xl border border-slate-200 bg-white p-4 shadow-sm">
              <div className="flex flex-col gap-3 sm:flex-row">
                <div className="relative flex-1">
                  <Search className="pointer-events-none absolute left-3 top-2.5 h-4 w-4 text-slate-400" />
                  <input
                    type="text"
                    value={searchInput}
                    onChange={(e) => setSearchInput(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') handleSearch();
                    }}
                    placeholder="搜索错误码、规则关键词、文档编号（如 429、Webhook、CBP）..."
                    className="w-full rounded-lg border border-slate-300 py-2 pl-9 pr-3 text-sm outline-none focus:border-slate-900"
                  />
                </div>
                <button
                  type="button"
                  onClick={handleSearch}
                  className="rounded-lg bg-slate-900 px-5 py-2 text-sm font-medium text-white transition hover:bg-slate-800"
                >
                  搜索文档
                </button>
                {(keyword || category) && (
                  <button
                    type="button"
                    onClick={() => {
                      setSearchInput('');
                      setKeyword('');
                      setCategory('');
                      setPage(1);
                    }}
                    className="rounded-lg border border-slate-200 px-3 py-2 text-sm text-slate-600 hover:bg-slate-50"
                  >
                    重置筛选
                  </button>
                )}
              </div>

              <div className="mt-3 flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={() => {
                    setCategory('');
                    setPage(1);
                  }}
                  className={`rounded-full px-3 py-1 text-xs font-medium transition ${
                    category === ''
                      ? 'bg-slate-900 text-white'
                      : 'bg-slate-100 text-slate-700 hover:bg-slate-200'
                  }`}
                >
                  全部分类 ({articlePage?.total ?? 0})
                </button>
                {(articlePage?.categories ?? []).map((cat) => (
                  <button
                    key={cat}
                    type="button"
                    onClick={() => {
                      setCategory(cat);
                      setPage(1);
                    }}
                    className={`rounded-full px-3 py-1 text-xs font-medium transition ${
                      category === cat
                        ? 'bg-slate-900 text-white'
                        : 'bg-slate-100 text-slate-700 hover:bg-slate-200'
                    }`}
                  >
                    {categoryLabels[cat] ?? cat}
                  </button>
                ))}
              </div>
            </div>

            {/* Article List States */}
            {isLoading ? (
              <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-16 text-sm text-slate-500">
                <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                正在加载知识库文档...
              </div>
            ) : isError ? (
              <div className="rounded-xl border border-red-200 bg-red-50 p-6 text-center text-sm text-red-700">
                <p>加载知识库失败：{error instanceof Error ? error.message : '未知错误'}</p>
                <button
                  type="button"
                  onClick={() => void refetch()}
                  className="mt-3 rounded-md bg-red-700 px-3 py-1.5 text-xs font-medium text-white"
                >
                  重新加载
                </button>
              </div>
            ) : !articlePage || articlePage.items.length === 0 ? (
              <div className="rounded-xl border border-slate-200 bg-white py-16 text-center">
                <FileText className="mx-auto h-8 w-8 text-slate-300" />
                <p className="mt-3 text-sm font-medium text-slate-700">未找到匹配的帮助文档</p>
                <p className="mt-1 text-xs text-slate-500">尝试更换关键词或清除分类筛选</p>
              </div>
            ) : (
              <>
                <div className="grid gap-4 md:grid-cols-2 lg:grid-cols-3">
                  {articlePage.items.map((doc) => {
                    const tags = parseTags(doc.tagsJson);
                    return (
                      <article
                        key={doc.id}
                        onClick={() => setSelectedDocId(doc.id)}
                        className="group cursor-pointer rounded-xl border border-slate-200 bg-white p-5 shadow-sm transition hover:border-slate-400 hover:shadow"
                      >
                        <div className="flex items-center justify-between gap-2 text-xs">
                          <span className="font-mono font-medium text-blue-700">{doc.docCode}</span>
                          <span className="rounded bg-slate-100 px-2 py-0.5 text-slate-600">
                            {categoryLabels[doc.category] ?? doc.category}
                          </span>
                        </div>
                        <h3 className="mt-2.5 line-clamp-2 text-sm font-semibold text-slate-900 group-hover:text-blue-700">
                          {doc.title}
                        </h3>
                        <p className="mt-2 line-clamp-3 text-xs leading-5 text-slate-500">{doc.summary}</p>
                        {tags.length > 0 && (
                          <div className="mt-3 flex flex-wrap gap-1.5">
                            {tags.slice(0, 3).map((tag) => (
                              <span
                                key={tag}
                                className="inline-flex items-center gap-1 rounded bg-slate-50 px-1.5 py-0.5 text-[11px] text-slate-500"
                              >
                                <Tag className="h-2.5 w-2.5" />
                                {tag}
                              </span>
                            ))}
                          </div>
                        )}
                      </article>
                    );
                  })}
                </div>

                {/* Pagination */}
                <div className="flex items-center justify-between rounded-xl border border-slate-200 bg-white px-4 py-3 text-xs text-slate-600">
                  <span>
                    共 <strong>{articlePage.total}</strong> 篇文档 · 第 {articlePage.page} / {totalPages} 页
                  </span>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      disabled={page <= 1}
                      onClick={() => setPage((p) => Math.max(1, p - 1))}
                      className="inline-flex items-center gap-1 rounded-md border border-slate-200 px-2.5 py-1.5 hover:bg-slate-50 disabled:opacity-40"
                    >
                      <ChevronLeft className="h-3.5 w-3.5" />
                      上一页
                    </button>
                    <button
                      type="button"
                      disabled={page >= totalPages}
                      onClick={() => setPage((p) => Math.min(totalPages, p + 1))}
                      className="inline-flex items-center gap-1 rounded-md border border-slate-200 px-2.5 py-1.5 hover:bg-slate-50 disabled:opacity-40"
                    >
                      下一页
                      <ChevronRight className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
              </>
            )}
          </div>
        )}
      </main>

      {/* Create Ticket Modal */}
      {showCreateModal && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4"
          onClick={() => setShowCreateModal(false)}
        >
          <div
            className="w-full max-w-lg rounded-2xl bg-white p-6 shadow-2xl"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="新建工单"
          >
            <div className="flex items-center justify-between border-b border-slate-200 pb-3">
              <h2 className="text-base font-semibold text-slate-900">提交新支持工单</h2>
              <button
                type="button"
                onClick={() => setShowCreateModal(false)}
                className="rounded p-1 text-slate-400 hover:bg-slate-100"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <form onSubmit={handleCreateSubmit} className="mt-4 space-y-4">
              <div>
                <label htmlFor="ticket-title" className="block text-xs font-medium text-slate-700">
                  工单标题
                </label>
                <input
                  id="ticket-title"
                  type="text"
                  required
                  value={newTitle}
                  onChange={(e) => setNewTitle(e.target.value)}
                  placeholder="简要概括您遇到的问题"
                  className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                />
              </div>

              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label htmlFor="ticket-category" className="block text-xs font-medium text-slate-700">
                    问题分类
                  </label>
                  {categoriesLoading ? (
                    <div className="mt-1 flex items-center gap-1.5 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs text-slate-500">
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      正在加载服务分类...
                    </div>
                  ) : categoriesError ? (
                    <div className="mt-1 flex items-center justify-between gap-2 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700">
                      <span>服务分类加载失败</span>
                      <button
                        type="button"
                        onClick={() => void refetchCategories()}
                        className="font-medium underline"
                      >
                        重试
                      </button>
                    </div>
                  ) : availableCategories.length === 0 ? (
                    <div className="mt-1 flex items-center justify-between gap-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900">
                      <span>当前企业尚未配置可用的服务分类，请联系管理员配置</span>
                      <button
                        type="button"
                        onClick={() => void refetchCategories()}
                        className="shrink-0 font-medium underline"
                      >
                        刷新分类
                      </button>
                    </div>
                  ) : (
                    <select
                      id="ticket-category"
                      value={newCategory}
                      onChange={(e) => setNewCategory(e.target.value)}
                      className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                    >
                      {availableCategories.map((cat) => (
                        <option key={cat} value={cat}>
                          {categoryLabels[cat] ?? cat}
                        </option>
                      ))}
                    </select>
                  )}
                </div>
                <div>
                  <label htmlFor="ticket-priority" className="block text-xs font-medium text-slate-700">
                    优先级（可选）
                  </label>
                  <select
                    id="ticket-priority"
                    value={newPriority}
                    onChange={(e) => setNewPriority(e.target.value)}
                    className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                  >
                    <option value="">自动路由判定</option>
                    <option value="P0">P0 紧急阻断</option>
                    <option value="P1">P1 核心高优</option>
                    <option value="P2">P2 标准支持</option>
                    <option value="P3">P3 一般咨询</option>
                  </select>
                </div>
              </div>

              <div>
                <label htmlFor="ticket-desc" className="block text-xs font-medium text-slate-700">
                  详细描述
                </label>
                <textarea
                  id="ticket-desc"
                  required
                  rows={4}
                  value={newDesc}
                  onChange={(e) => setNewDesc(e.target.value)}
                  placeholder="请提供报错码、单号、TraceId 或复现步骤"
                  className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-slate-900"
                />
              </div>

              <label className="flex items-center gap-2 text-xs text-slate-600">
                <input
                  type="checkbox"
                  checked={requestHuman}
                  onChange={(e) => setRequestHuman(e.target.checked)}
                />
                直接转接人工坐席（跳过 AI 自动分流）
              </label>

              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setShowCreateModal(false)}
                  className="rounded-lg border border-slate-200 px-4 py-2 text-xs font-medium text-slate-700 hover:bg-slate-50"
                >
                  取消
                </button>
                <button
                  type="submit"
                  disabled={createMutation.isPending || !canSubmitTicket}
                  className="rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
                >
                  {createMutation.isPending ? '提交中...' : '提交工单'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Article Detail Drawer */}
      {selectedDocId !== null && (
        <div
          className="fixed inset-0 z-50 flex justify-end bg-slate-900/40 backdrop-blur-[1px]"
          onClick={() => setSelectedDocId(null)}
        >
          <div
            className="flex h-full w-full max-w-2xl flex-col bg-white shadow-2xl"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="文档详情"
          >
            <div className="flex items-center justify-between border-b border-slate-200 px-6 py-4">
              <span className="font-mono text-xs font-semibold text-blue-700">
                {detailDoc?.docCode ?? '加载中...'}
              </span>
              <button
                type="button"
                onClick={() => setSelectedDocId(null)}
                className="rounded-md p-1 text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                aria-label="关闭详情"
              >
                <X className="h-5 w-5" />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto px-6 py-5">
              {detailLoading ? (
                <div className="flex items-center gap-2 py-12 text-sm text-slate-500">
                  <Loader2 className="h-4 w-4 animate-spin" />
                  正在获取文档全文...
                </div>
              ) : detailError || !detailDoc ? (
                <div className="rounded-lg border border-red-200 bg-red-50 p-4 text-sm text-red-700">
                  文档不存在或不属于当前租户。
                </div>
              ) : (
                <div className="space-y-4">
                  <div className="flex flex-wrap items-center gap-2 text-xs">
                    <span className="rounded bg-slate-100 px-2 py-0.5 font-medium text-slate-700">
                      {categoryLabels[detailDoc.category] ?? detailDoc.category}
                    </span>
                    <span className="text-slate-400">v{detailDoc.version}</span>
                  </div>
                  <h2 className="text-xl font-bold text-slate-900">{detailDoc.title}</h2>
                  <p className="rounded-lg bg-slate-50 p-3 text-sm text-slate-600">{detailDoc.summary}</p>
                  <div className="whitespace-pre-line text-sm leading-7 text-slate-800">
                    {detailDoc.content}
                  </div>
                  <div className="flex flex-wrap gap-1.5 border-t border-slate-100 pt-4">
                    {parseTags(detailDoc.tagsJson).map((tag) => (
                      <span
                        key={tag}
                        className="rounded-full bg-slate-100 px-2.5 py-0.5 text-xs text-slate-600"
                      >
                        #{tag}
                      </span>
                    ))}
                  </div>
                </div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
