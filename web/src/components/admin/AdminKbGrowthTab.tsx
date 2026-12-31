import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Archive,
  BookOpen,
  Check,
  ChevronLeft,
  ChevronRight,
  Loader2,
  Pencil,
  Plus,
  RefreshCw,
  RotateCcw,
  Sparkles,
  X,
} from 'lucide-react';
import {
  approveAdminFaqDraft,
  createAdminKbDocument,
  fetchAdminFaqDrafts,
  fetchAdminKbDocuments,
  rejectAdminFaqDraft,
  syncAdminTenantKb,
  updateAdminKbDocument,
  updateAdminKbDocumentStatus,
} from '../../api/endpoints';
import type { KbDocument, KbFaqDraft } from '../../types/api';

interface AdminKbGrowthTabProps {
  tenantCode?: string;
}

function draftStatusBadge(status: string) {
  switch (status) {
    case 'PENDING_REVIEW':
      return { label: '待审核', cls: 'bg-amber-50 text-amber-700 border-amber-200' };
    case 'DUPLICATE_SKIPPED':
      return { label: '语义重复拦截', cls: 'bg-slate-100 text-slate-600 border-slate-200' };
    case 'APPROVED':
      return { label: '已批准发布', cls: 'bg-emerald-50 text-emerald-700 border-emerald-200' };
    case 'REJECTED':
      return { label: '已驳回', cls: 'bg-rose-50 text-rose-700 border-rose-200' };
    default:
      return { label: status, cls: 'bg-slate-100 text-slate-700 border-slate-200' };
  }
}

export function AdminKbGrowthTab({ tenantCode }: AdminKbGrowthTabProps) {
  const queryClient = useQueryClient();
  const [draftStatusFilter, setDraftStatusFilter] = useState<string>('');
  const [docKeyword, setDocKeyword] = useState('');
  const [docPage, setDocPage] = useState(1);
  const [notice, setNotice] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const docPageSize = 20;

  // Approve edit modal state
  const [editingDraft, setEditingDraft] = useState<KbFaqDraft | null>(null);
  const [editTitle, setEditTitle] = useState('');
  const [editCategory, setEditCategory] = useState('');
  const [editAnswer, setEditAnswer] = useState('');

  // Create KB document modal state
  const [showCreateDoc, setShowCreateDoc] = useState(false);
  const [newDocTitle, setNewDocTitle] = useState('');
  const [newDocCategory, setNewDocCategory] = useState('GENERAL');
  const [newDocSummary, setNewDocSummary] = useState('');
  const [newDocContent, setNewDocContent] = useState('');

  // Edit existing KB document modal state
  const [editingDoc, setEditingDoc] = useState<KbDocument | null>(null);
  const [editDocTitle, setEditDocTitle] = useState('');
  const [editDocCategory, setEditDocCategory] = useState('');
  const [editDocSummary, setEditDocSummary] = useState('');
  const [editDocContent, setEditDocContent] = useState('');

  const draftsQuery = useQuery({
    queryKey: ['admin-faq-drafts', tenantCode, draftStatusFilter],
    queryFn: () => fetchAdminFaqDrafts(draftStatusFilter || undefined),
  });

  const docsQuery = useQuery({
    queryKey: ['admin-kb-documents', tenantCode, docKeyword, docPage],
    queryFn: () => fetchAdminKbDocuments({ keyword: docKeyword || undefined, page: docPage, size: docPageSize }),
  });

  const docTotalPages = Math.max(1, Math.ceil((docsQuery.data?.total ?? 0) / docPageSize));

  const invalidateAll = () => {
    void queryClient.invalidateQueries({ queryKey: ['admin-faq-drafts', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-kb-documents', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-analytics', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-bootstrap', tenantCode] });
  };

  const handleMutationError = (err: unknown, fallback: string) => {
    setNotice(null);
    setErrorMsg(err instanceof Error ? err.message : fallback);
  };

  const approveMutation = useMutation({
    mutationFn: ({ id, payload }: { id: number; payload: { title: string; category: string; answer: string } }) =>
      approveAdminFaqDraft(id, payload),
    onSuccess: (res) => {
      setErrorMsg(null);
      setEditingDraft(null);
      setNotice(
        `已发布知识库文档 ${res.publishedDoc.docCode}（${res.vectorSynced ? '向量索引秒级同步完成' : res.syncMessage}）`,
      );
      invalidateAll();
    },
    onError: (err) => handleMutationError(err, '批准发布 FAQ 草案失败'),
  });

  const rejectMutation = useMutation({
    mutationFn: (id: number) => rejectAdminFaqDraft(id),
    onSuccess: () => {
      setErrorMsg(null);
      setNotice('已驳回该 FAQ 草案');
      invalidateAll();
    },
    onError: (err) => handleMutationError(err, '驳回 FAQ 草案失败'),
  });

  const createDocMutation = useMutation({
    mutationFn: createAdminKbDocument,
    onSuccess: (res) => {
      setErrorMsg(null);
      setShowCreateDoc(false);
      setNewDocTitle('');
      setNewDocSummary('');
      setNewDocContent('');
      setNotice(
        `已新建知识文档 ${res.document.docCode}（${res.vectorSynced ? '向量同步完成' : res.syncMessage}）`,
      );
      invalidateAll();
    },
    onError: (err) => handleMutationError(err, '新建知识库文档失败'),
  });

  const updateDocMutation = useMutation({
    mutationFn: ({
      id,
      payload,
    }: {
      id: number;
      payload: { title: string; category: string; summary?: string; content: string };
    }) => updateAdminKbDocument(id, payload),
    onSuccess: (res) => {
      setErrorMsg(null);
      setEditingDoc(null);
      setNotice(
        `已更新文档 ${res.document.docCode} 至 v${res.document.version}（${res.vectorSynced ? '向量索引已同步' : res.syncMessage}）`,
      );
      invalidateAll();
    },
    onError: (err) => handleMutationError(err, '更新知识库文档失败'),
  });

  const toggleStatusMutation = useMutation({
    mutationFn: ({ id, status }: { id: number; status: string }) => updateAdminKbDocumentStatus(id, status),
    onSuccess: (res) => {
      setErrorMsg(null);
      setNotice(`文档 ${res.document.docCode} 已切换为 ${res.document.status}（${res.syncMessage}）`);
      invalidateAll();
    },
    onError: (err) => handleMutationError(err, '切换文档状态失败'),
  });

  const syncAllMutation = useMutation({
    mutationFn: syncAdminTenantKb,
    onSuccess: (res) => {
      setErrorMsg(null);
      setNotice(`本租户知识库向量重同步：${res.message}`);
    },
    onError: (err) => handleMutationError(err, '触发向量同步失败'),
  });

  const openApproveModal = (draft: KbFaqDraft) => {
    setEditingDraft(draft);
    setEditTitle(draft.title);
    setEditCategory(draft.category);
    setEditAnswer(draft.answer);
  };

  const openEditDocModal = (doc: KbDocument) => {
    setEditingDoc(doc);
    setEditDocTitle(doc.title);
    setEditDocCategory(doc.category);
    setEditDocSummary(doc.summary ?? '');
    setEditDocContent(doc.content ?? '');
  };

  return (
    <div className="space-y-6">
      {notice && (
        <div className="flex items-center justify-between rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2.5 text-xs text-emerald-800">
          <span>{notice}</span>
          <button type="button" onClick={() => setNotice(null)} className="text-emerald-600 hover:text-emerald-900">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}
      {errorMsg && (
        <div
          role="alert"
          className="flex items-center justify-between rounded-lg border border-rose-200 bg-rose-50 px-4 py-2.5 text-xs text-rose-800"
        >
          <span>{errorMsg}</span>
          <button type="button" onClick={() => setErrorMsg(null)} className="text-rose-600 hover:text-rose-900">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {/* Section 1: AI FAQ Self-Growth Review Queue */}
      <section className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-indigo-600" />
            <h2 className="text-sm font-semibold text-slate-900">AI 挖掘 FAQ 审核队列</h2>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {[
              { key: '', label: '全部' },
              { key: 'PENDING_REVIEW', label: '待审核' },
              { key: 'DUPLICATE_SKIPPED', label: '重复拦截' },
              { key: 'APPROVED', label: '已发布' },
              { key: 'REJECTED', label: '已驳回' },
            ].map((item) => (
              <button
                key={item.key || 'ALL'}
                type="button"
                onClick={() => setDraftStatusFilter(item.key)}
                className={`rounded-md px-2.5 py-1 text-xs font-medium ${
                  draftStatusFilter === item.key
                    ? 'bg-slate-900 text-white'
                    : 'bg-slate-100 text-slate-600 hover:bg-slate-200'
                }`}
              >
                {item.label}
              </button>
            ))}
          </div>
        </div>

        <div className="mt-4 space-y-3">
          {draftsQuery.isLoading ? (
            <div className="flex items-center justify-center py-8 text-xs text-slate-400">
              <Loader2 className="mr-2 h-4 w-4 animate-spin" />
              正在加载 FAQ 草案...
            </div>
          ) : (draftsQuery.data?.length ?? 0) === 0 ? (
            <div className="rounded-lg border border-dashed border-slate-200 py-8 text-center text-xs text-slate-400">
              暂无符合条件的 AI 挖掘 FAQ 草案
            </div>
          ) : (
            draftsQuery.data!.map((draft) => {
              const badge = draftStatusBadge(draft.status);
              const simPct = `${(Number(draft.similarityScore ?? 0) * 100).toFixed(1)}%`;
              return (
                <div
                  key={draft.id}
                  className="rounded-lg border border-slate-200 bg-slate-50/60 p-4"
                >
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div>
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="text-sm font-semibold text-slate-900">{draft.title}</span>
                        <span className={`rounded-full border px-2 py-0.5 text-[11px] font-medium ${badge.cls}`}>
                          {badge.label}
                        </span>
                        <span className="rounded bg-slate-200/70 px-1.5 py-0.5 font-mono text-[11px] text-slate-700">
                          {draft.category}
                        </span>
                        <span className="rounded bg-indigo-50 px-1.5 py-0.5 font-mono text-[11px] text-indigo-700">
                          语义相似度 {simPct}
                        </span>
                        {draft.sourceTicketNo && (
                          <span className="font-mono text-[11px] text-slate-400">
                            来源 {draft.sourceTicketNo}
                          </span>
                        )}
                      </div>
                    </div>

                    {draft.status === 'PENDING_REVIEW' && (
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() => openApproveModal(draft)}
                          className="inline-flex items-center gap-1 rounded-md bg-emerald-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-emerald-700"
                        >
                          <Check className="h-3.5 w-3.5" />
                          审核编辑并发布
                        </button>
                        <button
                          type="button"
                          onClick={() => rejectMutation.mutate(draft.id)}
                          disabled={rejectMutation.isPending}
                          className="inline-flex items-center gap-1 rounded-md border border-slate-300 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-50"
                        >
                          <X className="h-3.5 w-3.5" />
                          驳回
                        </button>
                      </div>
                    )}
                    {draft.publishedDocCode && (
                      <span className="font-mono text-xs font-medium text-emerald-700">
                        已发布：{draft.publishedDocCode}
                      </span>
                    )}
                  </div>

                  <div className="mt-3 grid gap-3 md:grid-cols-2">
                    <div className="rounded-md bg-white p-3 text-xs text-slate-700">
                      <div className="font-medium text-slate-500">客户问题（已脱敏）</div>
                      <p className="mt-1 whitespace-pre-wrap">{draft.question}</p>
                    </div>
                    <div className="rounded-md bg-white p-3 text-xs text-slate-700">
                      <div className="font-medium text-slate-500">提炼解答（已脱敏）</div>
                      <p className="mt-1 whitespace-pre-wrap">{draft.answer}</p>
                    </div>
                  </div>
                </div>
              );
            })
          )}
        </div>
      </section>

      {/* Section 2: Enterprise Knowledge Base Management */}
      <section className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <BookOpen className="h-4 w-4 text-slate-600" />
            <h2 className="text-sm font-semibold text-slate-900">企业知识库文档管理</h2>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <input
              type="text"
              value={docKeyword}
              onChange={(e) => setDocKeyword(e.target.value)}
              placeholder="搜索文档编码或标题..."
              className="rounded-md border border-slate-300 px-2.5 py-1.5 text-xs focus:border-slate-900 focus:outline-none"
            />
            <button
              type="button"
              onClick={() => syncAllMutation.mutate()}
              disabled={syncAllMutation.isPending}
              className="inline-flex items-center gap-1 rounded-md border border-slate-300 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${syncAllMutation.isPending ? 'animate-spin' : ''}`} />
              一键同步向量索引
            </button>
            <button
              type="button"
              onClick={() => setShowCreateDoc(true)}
              className="inline-flex items-center gap-1 rounded-md bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
            >
              <Plus className="h-3.5 w-3.5" />
              新建知识文档
            </button>
          </div>
        </div>

        <div className="mt-4 overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 text-slate-500">
              <tr>
                <th className="py-2 pr-4 font-medium">编码</th>
                <th className="py-2 pr-4 font-medium">标题</th>
                <th className="py-2 pr-4 font-medium">分类</th>
                <th className="py-2 pr-4 font-medium">来源</th>
                <th className="py-2 pr-4 font-medium">版本</th>
                <th className="py-2 pr-4 font-medium">状态</th>
                <th className="py-2 font-medium">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 text-slate-700">
              {(docsQuery.data?.items ?? []).map((doc) => (
                <tr key={doc.id}>
                  <td className="py-2.5 pr-4 font-mono font-medium text-slate-900">{doc.docCode}</td>
                  <td className="py-2.5 pr-4 font-medium text-slate-900">{doc.title}</td>
                  <td className="py-2.5 pr-4 font-mono">{doc.category}</td>
                  <td className="py-2.5 pr-4">
                    <span
                      className={`rounded-full px-2 py-0.5 text-[11px] font-medium ${
                        doc.sourceType === 'FAQ_MINED'
                          ? 'bg-indigo-50 text-indigo-700'
                          : 'bg-slate-100 text-slate-600'
                      }`}
                    >
                      {doc.sourceType === 'FAQ_MINED' ? 'FAQ_MINED' : 'MANUAL'}
                    </span>
                  </td>
                  <td className="py-2.5 pr-4 font-mono">v{doc.version}</td>
                  <td className="py-2.5 pr-4">
                    <span
                      className={`rounded-full px-2 py-0.5 text-[11px] font-medium ${
                        doc.status === 'PUBLISHED'
                          ? 'bg-emerald-50 text-emerald-700'
                          : 'bg-slate-100 text-slate-500'
                      }`}
                    >
                      {doc.status}
                    </span>
                  </td>
                  <td className="py-2.5">
                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => openEditDocModal(doc)}
                        className="inline-flex items-center gap-1 rounded border border-slate-200 px-2 py-1 text-[11px] text-slate-700 hover:bg-slate-100"
                      >
                        <Pencil className="h-3 w-3" />
                        编辑
                      </button>
                      {doc.status === 'PUBLISHED' ? (
                        <button
                          type="button"
                          onClick={() => toggleStatusMutation.mutate({ id: doc.id, status: 'ARCHIVED' })}
                          className="inline-flex items-center gap-1 rounded border border-slate-200 px-2 py-1 text-[11px] text-slate-600 hover:bg-slate-100"
                        >
                          <Archive className="h-3 w-3" />
                          归档
                        </button>
                      ) : (
                        <button
                          type="button"
                          onClick={() => toggleStatusMutation.mutate({ id: doc.id, status: 'PUBLISHED' })}
                          className="inline-flex items-center gap-1 rounded border border-emerald-200 bg-emerald-50 px-2 py-1 text-[11px] text-emerald-700 hover:bg-emerald-100"
                        >
                          <RotateCcw className="h-3 w-3" />
                          重新发布
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        {docTotalPages > 1 && (
          <div className="mt-4 flex items-center justify-between border-t border-slate-100 pt-3 text-xs text-slate-600">
            <span>
              第 {docPage} / {docTotalPages} 页（共 {docsQuery.data?.total ?? 0} 篇）
            </span>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={docPage <= 1}
                onClick={() => setDocPage((p) => Math.max(1, p - 1))}
                className="inline-flex items-center gap-1 rounded border border-slate-200 px-2.5 py-1 hover:bg-slate-50 disabled:opacity-40"
              >
                <ChevronLeft className="h-3.5 w-3.5" />
                上一页
              </button>
              <button
                type="button"
                disabled={docPage >= docTotalPages}
                onClick={() => setDocPage((p) => Math.min(docTotalPages, p + 1))}
                className="inline-flex items-center gap-1 rounded border border-slate-200 px-2.5 py-1 hover:bg-slate-50 disabled:opacity-40"
              >
                下一页
                <ChevronRight className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>
        )}
      </section>

      {/* Edit KB Document Modal */}
      {editingDoc && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4">
          <div className="w-full max-w-2xl rounded-xl border border-slate-200 bg-white p-6 shadow-xl">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-semibold text-slate-900">
                编辑知识库文档（{editingDoc.docCode}）
              </h3>
              <button
                type="button"
                onClick={() => setEditingDoc(null)}
                className="text-slate-400 hover:text-slate-700"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4 space-y-3 text-xs">
              <div>
                <label className="block font-medium text-slate-700">标题</label>
                <input
                  type="text"
                  value={editDocTitle}
                  onChange={(e) => setEditDocTitle(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-200 px-3 py-1.5"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">分类</label>
                <input
                  type="text"
                  value={editDocCategory}
                  onChange={(e) => setEditDocCategory(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-200 px-3 py-1.5 font-mono"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">摘要</label>
                <input
                  type="text"
                  value={editDocSummary}
                  onChange={(e) => setEditDocSummary(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-200 px-3 py-1.5"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">正文</label>
                <textarea
                  rows={8}
                  value={editDocContent}
                  onChange={(e) => setEditDocContent(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-200 px-3 py-2"
                />
              </div>
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setEditingDoc(null)}
                className="rounded-md border border-slate-200 px-3 py-1.5 text-xs text-slate-600 hover:bg-slate-50"
              >
                取消
              </button>
              <button
                type="button"
                disabled={updateDocMutation.isPending || !editDocTitle.trim() || !editDocContent.trim()}
                onClick={() =>
                  updateDocMutation.mutate({
                    id: editingDoc.id,
                    payload: {
                      title: editDocTitle.trim(),
                      category: editDocCategory.trim() || 'GENERAL',
                      summary: editDocSummary.trim(),
                      content: editDocContent.trim(),
                    },
                  })
                }
                className="rounded-md bg-slate-900 px-4 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
              >
                {updateDocMutation.isPending ? '保存中...' : '保存并同步向量'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Approve Edit Modal */}
      {editingDraft && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4">
          <div className="w-full max-w-lg rounded-xl bg-white p-5 shadow-xl">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-semibold text-slate-900">审核编辑并发布 FAQ</h3>
              <button type="button" onClick={() => setEditingDraft(null)} className="text-slate-400 hover:text-slate-700">
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4 space-y-3 text-xs">
              <div>
                <label className="block font-medium text-slate-700">文档标题</label>
                <input
                  type="text"
                  value={editTitle}
                  onChange={(e) => setEditTitle(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">业务分类</label>
                <input
                  type="text"
                  value={editCategory}
                  onChange={(e) => setEditCategory(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2 font-mono"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">标准解答内容</label>
                <textarea
                  rows={5}
                  value={editAnswer}
                  onChange={(e) => setEditAnswer(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2"
                />
              </div>
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setEditingDraft(null)}
                className="rounded-md border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-600"
              >
                取消
              </button>
              <button
                type="button"
                disabled={approveMutation.isPending}
                onClick={() =>
                  approveMutation.mutate({
                    id: editingDraft.id,
                    payload: { title: editTitle, category: editCategory, answer: editAnswer },
                  })
                }
                className="inline-flex items-center gap-1 rounded-md bg-emerald-600 px-4 py-1.5 text-xs font-medium text-white hover:bg-emerald-700"
              >
                {approveMutation.isPending && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                批准发布并同步向量
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Create Document Modal */}
      {showCreateDoc && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-4">
          <div className="w-full max-w-lg rounded-xl bg-white p-5 shadow-xl">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-semibold text-slate-900">新建企业知识库文档</h3>
              <button type="button" onClick={() => setShowCreateDoc(false)} className="text-slate-400 hover:text-slate-700">
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4 space-y-3 text-xs">
              <div>
                <label className="block font-medium text-slate-700">标题</label>
                <input
                  type="text"
                  value={newDocTitle}
                  onChange={(e) => setNewDocTitle(e.target.value)}
                  placeholder="例如：API 网关错误码排查指南"
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">分类</label>
                <input
                  type="text"
                  value={newDocCategory}
                  onChange={(e) => setNewDocCategory(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2 font-mono"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">摘要</label>
                <input
                  type="text"
                  value={newDocSummary}
                  onChange={(e) => setNewDocSummary(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2"
                />
              </div>
              <div>
                <label className="block font-medium text-slate-700">正文</label>
                <textarea
                  rows={5}
                  value={newDocContent}
                  onChange={(e) => setNewDocContent(e.target.value)}
                  className="mt-1 w-full rounded-md border border-slate-300 px-3 py-2"
                />
              </div>
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setShowCreateDoc(false)}
                className="rounded-md border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-600"
              >
                取消
              </button>
              <button
                type="button"
                disabled={createDocMutation.isPending || !newDocTitle.trim() || !newDocContent.trim()}
                onClick={() =>
                  createDocMutation.mutate({
                    title: newDocTitle.trim(),
                    category: newDocCategory.trim() || 'GENERAL',
                    summary: newDocSummary.trim(),
                    content: newDocContent.trim(),
                    status: 'PUBLISHED',
                  })
                }
                className="rounded-md bg-slate-900 px-4 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
              >
                保存并发布
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
