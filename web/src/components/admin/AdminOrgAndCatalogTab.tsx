import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { FolderTree, Play, Plus, Trash2, UserPlus, Users } from 'lucide-react';
import {
  createAdminRoutingRule,
  createAdminSkillGroup,
  createAdminUser,
  issueInvitation,
  revokeInvitation,
  type StaffInvitation,
  deleteAdminRoutingRule,
  dryRunAdminRouting,
  fetchAdminServiceCategories,
  fetchAdminSkillGroups,
  fetchGroupImpact,
  retireGroup,
  type AdminSkillGroupItem,
  fetchAdminUsers,
  removeAdminGroupMember,
  updateAdminUser,
  upsertAdminGroupMember,
  upsertAdminServiceCategory,
  type RoutingDryRunResult,
} from '../../api/endpoints';
import { useAuthStore } from '../../store/authStore';
import type { AdminBootstrapResponse } from '../../types/api';

const roleOptions = (
  <>
    <option value="CUSTOMER">客户 (CUSTOMER)</option>
    <option value="AGENT">坐席 (AGENT)</option>
    <option value="SUPERVISOR">主管 (SUPERVISOR)</option>
    <option value="ADMIN">管理员 (ADMIN)</option>
  </>
);
const pageSize = 20;
const emptyFilters = { keyword: '', role: '', active: '' };
const field = 'rounded-lg border border-slate-300 px-2 py-1.5 text-xs disabled:opacity-40';

function RetirementPreview({ group, groups, onClose, onDone }: {
  group: AdminSkillGroupItem;
  groups: AdminSkillGroupItem[];
  onClose: () => void;
  onDone: (message: string) => void;
}) {
  const [target, setTarget] = useState('');
  const preview = useQuery({
    queryKey: ['group-impact', group.id], queryFn: () => fetchGroupImpact(group.id),
    gcTime: 0, refetchOnWindowFocus: false,
  });
  const impact = preview.data;
  const replacement = groups.find((g) => g.id === Number(target) && g.id !== group.id);
  const submit = useMutation({
    mutationFn: (revision: string) => retireGroup(group.id, Number(target), revision),
    onSuccess: (result) => onDone(`已停用${group.name}，${result.updatedRules} 条路由和 ${result.movedTickets} 张在办工单已移至${replacement?.name}`),
  });
  return (
    <div className="mt-3 space-y-2 rounded-lg border border-amber-200 bg-amber-50 p-3 text-slate-800">
      <strong>停用影响 · {group.name}</strong>
      {preview.isFetching ? <p>正在核对引用…</p> : preview.isError ? <p role="alert">无法加载预览</p> : impact && (
        <>
          <div className="max-h-48 space-y-1 overflow-auto rounded bg-white p-2">
            {impact.defaultGroup && <p>租户默认组将同步切换</p>}
            {impact.policies.length > 0 && <p>SLA 升级策略 · {impact.policies.join('、')}</p>}
            {impact.escalations.length > 0 && <p>升级到本组的技能组 · {impact.escalations.join('、')}</p>}
            <p className="font-medium">路由规则（{impact.rules.length}）</p>
            {impact.rules.map((r) => <p key={r.id}>{r.name}{!r.active && '（未启用）'}</p>)}
            <p className="font-medium">在办工单（{impact.tickets.length}）</p>
            {impact.tickets.map((t) => <p key={t.id}>{t.ticketNo} · {t.title}</p>)}
          </div>
          <p>在办工单保留处理人和状态，已解决和已关闭工单保留原组。组员不会自动加入替代组。</p>
          <select className={field} aria-label="替代技能组" value={target} disabled={submit.isPending}
            onChange={(e) => { setTarget(e.target.value); submit.reset(); }}>
            <option value="">请选择替代技能组</option>
            {groups.filter((g) => g.id !== group.id).map((g) => (
              <option key={g.id} value={g.id}>{g.name}（{g.members.length} 人）</option>
            ))}
          </select>
          {groups.length === 1 && <p>请先创建替代组。</p>}
          {replacement?.members.length === 0 && <p>替代组暂无成员，新单可能持续排队。</p>}
          <button className="ml-2 rounded-lg bg-rose-700 px-3 py-1.5 text-white disabled:opacity-40"
            disabled={!replacement || submit.isPending} onClick={() => submit.mutate(impact.revision)}>
            {submit.isPending ? '正在切换…' : '确认停用并迁移'}
          </button>
        </>
      )}
      {submit.isError && <p role="alert" className="text-rose-700">{submit.error.message}</p>}
      <div className="flex gap-3">
        <button disabled={submit.isPending || preview.isFetching} onClick={() => {
          submit.reset(); setTarget(''); void preview.refetch();
        }}>刷新预览</button>
        <button disabled={submit.isPending} onClick={onClose}>取消停用</button>
      </div>
    </div>
  );
}

interface AdminOrgAndCatalogTabProps {
  tenantCode?: string;
  bootstrap: AdminBootstrapResponse;
}

export function AdminOrgAndCatalogTab({ tenantCode, bootstrap }: AdminOrgAndCatalogTabProps) {
  const queryClient = useQueryClient();
  const [feedback, setFeedback] = useState<ReactNode>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const [filters, setFilters] = useState(emptyFilters);
  const [page, setPage] = useState(1);
  const [editor, setEditor] = useState<{ id: number; role: string; capacity: string } | null>(null);

  // Users
  const isAdmin = useAuthStore((s) => s.user?.role === 'ADMIN');
  const [inviteMode, setInviteMode] = useState(false);
  const [issued, setIssued] = useState<StaffInvitation | null>(null);
  const link = issued ? `${window.location.origin}/activate#${issued.token}` : '';
  const [newUsername, setNewUsername] = useState('');
  const [newEmail, setNewEmail] = useState('');
  const [newDisplayName, setNewDisplayName] = useState('');
  const [newRole, setNewRole] = useState('AGENT');
  const [newPassword, setNewPassword] = useState('');
  const [newCapacity, setNewCapacity] = useState(6);

  // Skill groups
  const [retiring, setRetiring] = useState<number | null>(null);
  const [groupResult, setGroupResult] = useState('');
  const [escalation, setEscalation] = useState('');
  const [newGroupCode, setNewGroupCode] = useState('');
  const [newGroupName, setNewGroupName] = useState('');
  const [memberGroupId, setMemberGroupId] = useState<string>('');
  const [memberUserId, setMemberUserId] = useState<string>('');

  // Service categories
  const [catCode, setCatCode] = useState('');
  const [catName, setCatName] = useState('');
  const [catOrder, setCatOrder] = useState(10);

  // Routing rule & dry-run
  const [ruleName, setRuleName] = useState('');
  const [ruleCategory, setRuleCategory] = useState('');
  const [ruleKeywords, setRuleKeywords] = useState('');
  const [ruleGroupId, setRuleGroupId] = useState<string>('');
  const [rulePriority, setRulePriority] = useState('P2');
  const [ruleOrder, setRuleOrder] = useState(20);

  const [dryCategory, setDryCategory] = useState('');
  const [dryTitle, setDryTitle] = useState('');
  const [dryDesc, setDryDesc] = useState('');
  const [dryResult, setDryResult] = useState<RoutingDryRunResult | null>(null);

  const usersQuery = useQuery({
    queryKey: ['admin-org-users', tenantCode, filters, page],
    queryFn: () => fetchAdminUsers({
      page, size: pageSize, keyword: filters.keyword, role: filters.role,
      active: filters.active === '' ? undefined : filters.active === 'true',
    }),
  });

  const groupsQuery = useQuery({
    queryKey: ['admin-org-groups', tenantCode],
    queryFn: fetchAdminSkillGroups,
  });

  const categoriesQuery = useQuery({
    queryKey: ['admin-org-categories', tenantCode],
    queryFn: fetchAdminServiceCategories,
  });

  const refreshOrg = () => {
    void queryClient.invalidateQueries({ queryKey: ['admin-org-users', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-org-groups', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-org-categories', tenantCode] });
    void queryClient.invalidateQueries({ queryKey: ['admin-bootstrap', tenantCode] });
  };

  const invitationMut = useMutation({
    mutationFn: issueInvitation,
    onMutate: () => setIssued(null),
    onSuccess: (result, data) => {
      setIssued(result);
      setErrorMsg(null);
      setFeedback(null);
      if (typeof data !== 'number') {
        setNewUsername('');
        setNewDisplayName('');
        setNewEmail('');
      }
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '生成邀请失败'),
  });
  const revokeMut = useMutation({
    mutationFn: revokeInvitation,
    onSuccess: (_, id) => {
      if (issued?.id === id) setIssued(null);
      setErrorMsg(null);
      setFeedback('已撤销邀请，原链接已失效');
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '撤销失败'),
  });

  const createUserMut = useMutation({
    mutationFn: createAdminUser,
    onSuccess: (created) => {
      setFeedback(`已创建账号 ${created.username}（${created.role}）`);
      setErrorMsg(null);
      setNewUsername('');
      setNewEmail('');
      setNewDisplayName('');
      setNewPassword('');
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '创建用户失败'),
  });

  const updateUserMut = useMutation({
    mutationFn: ({ userId, ...changes }: { userId: number } & Parameters<typeof updateAdminUser>[1]) =>
      updateAdminUser(userId, changes),
    onSuccess: (res) => {
      setEditor(null);
      setFeedback(
        res.active
          ? `已更新用户 #${res.id}（${res.role}，容量 ${res.maxConcurrentTickets}，在办 ${res.pendingHandoverTickets} 单）`
          : (
            <>
              已停用用户 #{res.id}，当前待交接工单：{res.pendingHandoverTickets} 单
              {res.pendingHandoverTickets > 0 && (
                <Link className="ml-2 font-medium underline" to={'/agent?handoverFrom=' + res.id}>立即交接</Link>
              )}
            </>
          ),
      );
      setErrorMsg(null);
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '更新用户失败'),
  });

  const createGroupMut = useMutation({
    mutationFn: createAdminSkillGroup,
    onSuccess: (g) => {
      setFeedback(`已创建技能组 ${g.name}（${g.groupCode}）`);
      setErrorMsg(null);
      setEscalation('');
      setNewGroupCode('');
      setNewGroupName('');
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '创建技能组失败'),
  });

  const addMemberMut = useMutation({
    mutationFn: (vars: { groupId: number; userId: number; weight: number }) =>
      upsertAdminGroupMember(vars.groupId, vars.userId, vars.weight),
    onSuccess: () => {
      setFeedback('已保存技能组成员和权重');
      setMemberUserId('');
      setErrorMsg(null);
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '添加成员失败'),
  });

  const removeMemberMut = useMutation({
    mutationFn: (vars: { groupId: number; userId: number }) => removeAdminGroupMember(vars.groupId, vars.userId),
    onSuccess: () => {
      setFeedback('已移除技能组成员');
      setErrorMsg(null);
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '移除成员失败'),
  });

  const upsertCatMut = useMutation({
    mutationFn: upsertAdminServiceCategory,
    onSuccess: (cat) => {
      setFeedback(`已保存服务分类 ${cat.categoryCode} · ${cat.name}`);
      setErrorMsg(null);
      setCatCode('');
      setCatName('');
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '保存服务分类失败'),
  });

  const createRuleMut = useMutation({
    mutationFn: createAdminRoutingRule,
    onSuccess: (r) => {
      setFeedback(`已新建路由规则「${r.name}」`);
      setErrorMsg(null);
      setRuleName('');
      setRuleKeywords('');
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '创建路由规则失败'),
  });

  const deleteRuleMut = useMutation({
    mutationFn: deleteAdminRoutingRule,
    onSuccess: () => {
      setFeedback('已删除路由规则');
      setErrorMsg(null);
      refreshOrg();
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '删除路由规则失败'),
  });

  const dryRunMut = useMutation({
    mutationFn: dryRunAdminRouting,
    onSuccess: (res) => {
      setDryResult(res);
      setErrorMsg(null);
    },
    onError: (err) => setErrorMsg(err instanceof Error ? err.message : '路由试算失败'),
  });

  const users = usersQuery.data?.items ?? [];
  const staffUsers = users.filter((u) => u.role !== 'CUSTOMER');
  const groups = groupsQuery.data ?? [];
  const categories = categoriesQuery.data ?? [];
  const total = usersQuery.data?.total;
  const pages = Math.max(1, Math.ceil((total ?? 0) / pageSize));
  const changePage = (next: number) => {
    setPage(next);
    setEditor(null);
    setMemberUserId('');
  };
  useEffect(() => {
    if (total !== undefined && page > pages) changePage(pages);
  }, [page, pages, total]);
  const selectedGroup = groups.find((g) => g.id === Number(memberGroupId));
  const candidates = staffUsers.filter((u) => !selectedGroup?.members.some((m) => m.userId === u.id));
  const canAdd = selectedGroup && candidates.some((u) => u.id === Number(memberUserId));


  const handleCreateUser = (e: FormEvent) => {
    e.preventDefault();
    if (!newUsername.trim() || !newEmail.trim()) return;
    const account = {
      username: newUsername.trim(),
      email: newEmail.trim(),
      displayName: newDisplayName.trim() || newUsername.trim(),
      role: newRole,
      maxConcurrentTickets: newRole === 'CUSTOMER' ? 0 : newCapacity,
    };
    if (inviteMode && isAdmin && newRole !== 'CUSTOMER') invitationMut.mutate(account);
    else if (newPassword) createUserMut.mutate({ ...account, password: newPassword });
  };

  const handleCreateGroup = (e: FormEvent) => {
    e.preventDefault();
    if (!newGroupCode.trim() || !newGroupName.trim()) return;
    createGroupMut.mutate({ groupCode: newGroupCode.trim(), name: newGroupName.trim(), tier: 1, escalationGroupId: Number(escalation) || undefined });
  };

  const handleUpsertCategory = (e: FormEvent) => {
    e.preventDefault();
    if (!catCode.trim() || !catName.trim()) return;
    upsertCatMut.mutate({
      categoryCode: catCode.trim().toUpperCase(),
      name: catName.trim(),
      sortOrder: catOrder,
      active: true,
    });
  };

  const handleCreateRule = (e: FormEvent) => {
    e.preventDefault();
    const targetId = Number(ruleGroupId || groups[0]?.id);
    if (!ruleName.trim() || !ruleCategory.trim() || !targetId) return;
    createRuleMut.mutate({
      name: ruleName.trim(),
      category: ruleCategory.trim().toUpperCase(),
      keywords: ruleKeywords
        .split(/[,，\s]+/)
        .map((s) => s.trim())
        .filter(Boolean),
      targetSkillGroupId: targetId,
      defaultPriority: rulePriority,
      autoAiEnabled: false,
      ruleOrder,
    });
  };

  return (
    <div className="space-y-6">
      {feedback && (
        <div className="rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2.5 text-xs text-emerald-800">
          {feedback}
        </div>
      )}
      {errorMsg && (
        <div className="rounded-lg border border-rose-200 bg-rose-50 px-4 py-2.5 text-xs text-rose-700" role="alert">
          {errorMsg}
        </div>
      )}

      {/* 1. Users & Accounts (D01) */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex items-center gap-2">
          <UserPlus className="h-4 w-4 text-slate-600" />
          <h2 className="text-sm font-semibold text-slate-900">人员与客户账号管理</h2>
        </div>

        {isAdmin && (
          <label className="mt-3 flex items-center gap-2 text-xs text-slate-700">
            <input type="checkbox" checked={inviteMode} onChange={(e) => {
              setInviteMode(e.target.checked);
              setNewPassword('');
              if (newRole === 'CUSTOMER') setNewRole('AGENT');
            }} />
            邀请员工自行设置密码
          </label>
        )}
        {issued && (
          <div className="mt-3 space-y-2 rounded-lg border border-indigo-100 bg-indigo-50 p-3 text-xs">
            <p>请将一次性链接私下交给 {issued.username}，有效期至 {new Date(issued.expiresAt).toLocaleString()}。关闭后需重新生成。</p>
            <div className="flex gap-2">
              <input aria-label="员工激活链接" readOnly value={link} onFocus={(e) => e.target.select()}
                className="min-w-0 flex-1 rounded border bg-white px-2" />
              <button type="button" className={field} onClick={async () => {
                try {
                  await navigator.clipboard.writeText(link);
                  setFeedback('已复制邀请链接');
                } catch {
                  setErrorMsg('请选中链接手动复制');
                }
              }}>复制链接</button>
              <button type="button" className={field} onClick={() => setIssued(null)}>关闭</button>
            </div>
          </div>
        )}

        <form onSubmit={handleCreateUser} className="mt-4 grid grid-cols-2 gap-2.5 md:grid-cols-6">
          <input
            type="text"
            required
            placeholder="用户名"
            aria-label="新用户名"
            value={newUsername}
            onChange={(e) => setNewUsername(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="email"
            required
            placeholder="邮箱"
            aria-label="新用户邮箱"
            value={newEmail}
            onChange={(e) => setNewEmail(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="text"
            placeholder="姓名（可选）"
            aria-label="新用户姓名"
            value={newDisplayName}
            onChange={(e) => setNewDisplayName(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <select
            aria-label="新用户角色"
            value={newRole}
            onChange={(e) => {
              setNewRole(e.target.value);
              if (e.target.value === 'CUSTOMER') setInviteMode(false);
            }}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          >
            {roleOptions}
          </select>
          {inviteMode ? (
            <p className="self-center text-xs text-slate-500">激活链接 24 小时内有效</p>
          ) : (
            <input
              type="password"
              required
              minLength={8}
              placeholder="初始密码（至少8位）"
              aria-label="新用户密码"
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
            />
          )}
          <div className="flex gap-2">
            {newRole !== 'CUSTOMER' && (
              <input
                type="number"
                min={1}
                max={50}
                aria-label="接待容量"
                value={newCapacity}
                onChange={(e) => setNewCapacity(Number(e.target.value))}
                className="w-16 rounded-lg border border-slate-300 px-2 py-1.5 text-xs"
                title="最大并发接待容量"
              />
            )}
            <button
              type="submit"
              disabled={createUserMut.isPending || invitationMut.isPending}
              className="flex-1 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-50"
            >
              {inviteMode ? '生成邀请' : '新建账号'}
            </button>
          </div>
        </form>

        <form className="mt-5 flex flex-wrap gap-2 border-t pt-4" onSubmit={(e) => {
          e.preventDefault();
          const data = new FormData(e.currentTarget);
          setFilters({ keyword: String(data.get('keyword')).trim(), role: String(data.get('role')), active: String(data.get('active')) });
          changePage(1);
        }} onReset={() => { setFilters(emptyFilters); changePage(1); }}>
          <input className={field + ' min-w-48 flex-1'} name="keyword" aria-label="搜索账号" placeholder="用户名、姓名或邮箱" />
          <select className={field} name="role" aria-label="筛选角色">
            <option value="">全部角色</option>
            {roleOptions}
          </select>
          <select className={field} name="active" aria-label="筛选状态">
            <option value="">全部状态</option>
            <option value="true">启用</option>
            <option value="false">停用</option>
          </select>
          <button className={field} type="submit">查询账号</button>
          <button className={field} type="reset">重置筛选</button>
        </form>
        {usersQuery.isLoading && <p className="mt-3 text-xs">正在加载账号…</p>}
        {usersQuery.isError && <p role="alert">账号加载失败。<button onClick={() => void usersQuery.refetch()}>重试</button></p>}
        {total === 0 && <p className="mt-3 text-xs">没有符合条件的账号</p>}
        <div className="mt-4 overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 text-slate-500">
              <tr>
                <th className="py-2">用户名 / 姓名</th>
                <th className="py-2">角色</th>
                <th className="py-2">在办 / 容量</th>
                <th className="py-2">状态</th>
                <th className="py-2 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {users.map((u) => (
                <tr key={u.id}>
                  <td className="py-2">
                    <span className="font-medium text-slate-900">{u.displayName}</span>{' '}
                    <span className="font-mono text-slate-500">({u.username})</span>
                  </td>
                  <td className="py-2">
                    {editor?.id === u.id ? (
                      <select className={field} aria-label="修改角色" value={editor.role}
                        onChange={(e) => setEditor({ ...editor, role: e.target.value })}>
                        {roleOptions}
                      </select>
                    ) : u.role}
                  </td>
                  <td className="py-2">
                    {editor?.id === u.id ? editor.role === 'CUSTOMER' ? '—' : (
                      <>
                        {u.activeTickets} / <input className={field + ' w-16'} type="number" min={0} max={50}
                          required form="edit-account" aria-label="修改接待容量" value={editor.capacity}
                          onChange={(e) => setEditor({ ...editor, capacity: e.target.value })} />
                        {editor.capacity && Number(editor.capacity) < u.activeTickets && (
                          <p className="text-amber-700">降容后保留现有工单，负载低于容量后再接新单。</p>
                        )}
                      </>
                    ) : u.role === 'CUSTOMER' ? '—' : `${u.activeTickets} / ${u.maxConcurrentTickets}`}
                  </td>
                  <td className="py-2">
                    <span
                      className={`rounded-full px-2 py-0.5 text-[11px] font-medium ${
                        u.active ? 'bg-emerald-50 text-emerald-700' : 'bg-slate-100 text-slate-500'
                      }`}
                    >
                      {u.invitationStatus
                        ? { PENDING: '待激活', EXPIRED: '邀请过期', REVOKED: '已撤销' }[u.invitationStatus]
                        : u.active ? '启用' : '已停用'}
                    </span>
                  </td>
                  <td className="py-2 text-right">
                    {u.invitationStatus ? (
                      isAdmin && <>
                        <button className={field} type="button" disabled={invitationMut.isPending || revokeMut.isPending}
                          onClick={() => invitationMut.mutate(u.id)}>重新生成邀请</button>
                        {u.invitationStatus === 'PENDING' && (
                          <button className={field} type="button" disabled={invitationMut.isPending || revokeMut.isPending}
                            onClick={() => revokeMut.mutate(u.id)}>撤销邀请</button>
                        )}
                      </>
                    ) : editor?.id === u.id ? (
                      <form id="edit-account" onSubmit={(e) => {
                        e.preventDefault();
                        const capacity = editor.role === 'CUSTOMER' ? 0 : Number(editor.capacity);
                        updateUserMut.mutate({
                          userId: u.id,
                          role: editor.role === u.role ? undefined : editor.role,
                          maxConcurrentTickets: capacity === u.maxConcurrentTickets ? undefined : capacity,
                        });
                      }}>
                        <button className={field} disabled={updateUserMut.isPending}>保存</button>
                        <button className={field} type="button" disabled={updateUserMut.isPending} onClick={() => setEditor(null)}>取消</button>
                      </form>
                    ) : (
                      <>
                        <button className={field} type="button" disabled={updateUserMut.isPending}
                          aria-label={`编辑 ${u.username}`}
                          onClick={() => setEditor({ id: u.id, role: u.role, capacity: String(u.maxConcurrentTickets) })}>
                          编辑
                        </button>
                        <button className={field} type="button" disabled={updateUserMut.isPending}
                          onClick={() => updateUserMut.mutate({ userId: u.id, active: !u.active })}>
                          {u.active ? '停用' : '重新启用'}
                        </button>
                        {!u.active && u.activeTickets > 0 && (
                          <Link className="ml-2 font-medium text-blue-700 hover:underline"
                            to={'/agent?handoverFrom=' + u.id}>
                            交接 {u.activeTickets} 单
                          </Link>
                        )}
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {total !== undefined && (
          <nav aria-label="账号分页" className="mt-3 flex items-center justify-end gap-2 text-xs">
            共 {total} 人 · 第 {page} / {pages} 页
            <button className={field} disabled={page <= 1} onClick={() => changePage(page - 1)}>上一页</button>
            <button className={field} disabled={page >= pages} onClick={() => changePage(page + 1)}>下一页</button>
          </nav>
        )}
      </section>

      {/* 2. Skill Groups & Members (D02) */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex items-center gap-2">
          <Users className="h-4 w-4 text-slate-600" />
          <h2 className="text-sm font-semibold text-slate-900">技能组与成员配置</h2>
        </div>

        <div className="mt-4 grid gap-3 md:grid-cols-2">
          <form onSubmit={handleCreateGroup} className="flex flex-wrap gap-2">
            <input
              type="text"
              required
              placeholder="组编码（如 GRP_REPAIR）"
              aria-label="技能组编码"
              value={newGroupCode}
              onChange={(e) => setNewGroupCode(e.target.value)}
              className="w-40 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
            />
            <input
              type="text"
              required
              placeholder="技能组名称"
              aria-label="技能组名称"
              value={newGroupName}
              onChange={(e) => setNewGroupName(e.target.value)}
              className="flex-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
            />
            <select aria-label="升级目标组" className={field} value={escalation} onChange={(e) => setEscalation(e.target.value)}>
              <option value="">不设置升级目标</option>
              {groups.map((g) => <option key={g.id} value={g.id}>升级至 {g.name}</option>)}
            </select>
            <button
              type="submit"
              className="inline-flex items-center gap-1 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
            >
              <Plus className="h-3.5 w-3.5" />
              建组
            </button>
          </form>

          <form className="flex flex-wrap items-center gap-2" onSubmit={(e) => {
            e.preventDefault();
            if (!canAdd) return;
            addMemberMut.mutate({
              groupId: Number(memberGroupId),
              userId: Number(memberUserId),
              weight: Number(new FormData(e.currentTarget).get('weight')),
            });
          }}>
            <select
              aria-label="选择目标技能组"
              value={memberGroupId}
              onChange={(e) => { setMemberGroupId(e.target.value); setMemberUserId(''); }}
              className="flex-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
            >
              <option value="">选择技能组</option>
              {groups.map((g) => (
                <option key={g.id} value={g.id}>
                  {g.name} ({g.groupCode})
                </option>
              ))}
            </select>
            <select
              aria-label="选择加入坐席"
              value={memberUserId}
              onChange={(e) => setMemberUserId(e.target.value)}
              className="flex-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
            >
              <option value="">选择本页员工</option>
              {candidates.map((u) => (
                <option key={u.id} value={u.id}>
                  {u.displayName} ({u.username})
                </option>
              ))}
            </select>
            <label className="text-xs">权重 <input className={field + ' w-16'} name="weight" type="number" min={1} max={100} required defaultValue={10} /></label>
            <button className={field} disabled={!canAdd || addMemberMut.isPending}>加入组员</button>
            <p className="w-full text-xs text-slate-500">如需其他员工，请先在上方查询账号或翻页。权重范围 1–100。</p>
          </form>
        </div>

        {groupResult && <p role="status" className="mt-3 text-xs text-emerald-800">{groupResult}</p>}
        <div className="mt-4 grid gap-3 md:grid-cols-2">
          {groups.map((g) => (
            <div key={g.id} className="rounded-lg border border-slate-200 p-3 text-xs">
              <div className="flex items-center justify-between">
                <div>
                  <span className="font-semibold text-slate-900">{g.name}</span>{' '}
                  <span className="font-mono text-slate-500">({g.groupCode})</span>
                </div>
                <span className="text-slate-500">在途工单 {g.activeTicketCount}</span>
                {isAdmin && <button className="text-rose-700 disabled:opacity-40" disabled={retiring !== null}
                  aria-label={'停用技能组 ' + g.name} onClick={() => { setGroupResult(''); setRetiring(g.id); }}>停用组</button>}
              </div>
              {g.escalationGroupId && <p className="mt-2 text-slate-500">升级至 {groups.find((x) => x.id === g.escalationGroupId)?.name}</p>}
              {retiring === g.id && <RetirementPreview group={g} groups={groups} onClose={() => setRetiring(null)}
                onDone={(message) => {
                  setGroupResult(message);
                  setRetiring(null);
                  setDryResult(null);
                  setMemberGroupId('');
                  setRuleGroupId('');
                  setEscalation('');
                  refreshOrg();
                  for (const key of ['agent-bootstrap', 'agent-tickets', 'agent-ticket-detail', 'admin-analytics']) {
                    void queryClient.invalidateQueries({ queryKey: [key, tenantCode] });
                  }
                }} />}
              <div className="mt-2 flex flex-wrap gap-1.5">
                {g.members.length === 0 ? (
                  <span className="text-slate-400">暂无组员</span>
                ) : (
                  g.members.map((m) => (
                    <form
                      onSubmit={(e) => {
                        e.preventDefault();
                        addMemberMut.mutate({
                          groupId: g.id,
                          userId: m.userId,
                          weight: Number(new FormData(e.currentTarget).get('weight')),
                        });
                      }}
                      key={m.userId}
                      className="inline-flex items-center gap-1 rounded-full bg-slate-100 px-2 py-0.5 text-[11px] text-slate-700"
                    >
                      {m.displayName} ({m.currentLoad}/{m.maxConcurrentTickets})
                      <input key={m.priorityWeight} type="number" min={1} max={100} required name="weight"
                        className="w-14 rounded border px-1" aria-label={`${g.name} ${m.displayName} 权重`} defaultValue={m.priorityWeight} />
                      <button className="text-blue-700" disabled={addMemberMut.isPending}>保存权重</button>
                      <button
                        type="button"
                        onClick={() => removeMemberMut.mutate({ groupId: g.id, userId: m.userId })}
                        className="text-slate-400 hover:text-rose-600"
                        aria-label={`移除 ${m.displayName}`}
                      >
                        ×
                      </button>
                    </form>
                  ))
                )}
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* 3. Service Catalog & Routing Rules + Dry-Run (D03) */}
      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="flex items-center gap-2">
          <FolderTree className="h-4 w-4 text-slate-600" />
          <h2 className="text-sm font-semibold text-slate-900">服务分类目录与路由试算</h2>
        </div>

        <form onSubmit={handleUpsertCategory} className="mt-4 flex flex-wrap gap-2">
          <input
            type="text"
            required
            placeholder="分类编码（如 REPAIR）"
            aria-label="服务分类编码"
            value={catCode}
            onChange={(e) => setCatCode(e.target.value)}
            className="w-40 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="text"
            required
            placeholder="分类名称（如 设备报修）"
            aria-label="服务分类名称"
            value={catName}
            onChange={(e) => setCatName(e.target.value)}
            className="w-48 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="number"
            aria-label="排序值"
            value={catOrder}
            onChange={(e) => setCatOrder(Number(e.target.value))}
            className="w-20 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <button
            type="submit"
            className="rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
          >
            保存服务分类
          </button>
        </form>

        <div className="mt-3 flex flex-wrap gap-2">
          {categories.map((cat) => (
            <div
              key={cat.categoryCode}
              className="inline-flex items-center gap-2 rounded-lg border border-slate-200 px-2.5 py-1 text-xs"
            >
              <span className="font-mono font-semibold text-slate-800">{cat.categoryCode}</span>
              <span>{cat.name}</span>
              <button
                type="button"
                onClick={() =>
                  upsertCatMut.mutate({
                    categoryCode: cat.categoryCode,
                    name: cat.name,
                    sortOrder: cat.sortOrder,
                    active: !cat.active,
                  })
                }
                className={`rounded px-1.5 py-0.5 text-[11px] ${
                  cat.active ? 'bg-emerald-50 text-emerald-700' : 'bg-slate-100 text-slate-500'
                }`}
              >
                {cat.active ? '已启用' : '已停用'}
              </button>
            </div>
          ))}
        </div>

        {/* New routing rule */}
        <form onSubmit={handleCreateRule} className="mt-5 grid grid-cols-2 gap-2 border-t border-slate-100 pt-4 md:grid-cols-6">
          <input
            type="text"
            required
            placeholder="规则名称"
            aria-label="路由规则名称"
            value={ruleName}
            onChange={(e) => setRuleName(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="text"
            required
            placeholder="匹配分类编码"
            aria-label="路由分类编码"
            value={ruleCategory}
            onChange={(e) => setRuleCategory(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <input
            type="text"
            placeholder="关键词（逗号分隔）"
            aria-label="路由关键词"
            value={ruleKeywords}
            onChange={(e) => setRuleKeywords(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          />
          <select
            aria-label="路由目标技能组"
            value={ruleGroupId}
            onChange={(e) => setRuleGroupId(e.target.value)}
            className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs"
          >
            <option value="">目标技能组</option>
            {groups.map((g) => (
              <option key={g.id} value={g.id}>
                {g.name}
              </option>
            ))}
          </select>
          <div className="flex gap-1.5">
            <select
              aria-label="默认优先级"
              value={rulePriority}
              onChange={(e) => setRulePriority(e.target.value)}
              className="w-20 rounded-lg border border-slate-300 px-2 py-1.5 text-xs"
            >
              <option value="P0">P0</option>
              <option value="P1">P1</option>
              <option value="P2">P2</option>
              <option value="P3">P3</option>
            </select>
            <input
              type="number"
              aria-label="规则顺序"
              value={ruleOrder}
              onChange={(e) => setRuleOrder(Number(e.target.value))}
              className="w-16 rounded-lg border border-slate-300 px-2 py-1.5 text-xs"
            />
          </div>
          <button
            type="submit"
            className="rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
          >
            新增路由规则
          </button>
        </form>

        {bootstrap.routingRules.length > 0 && (
          <div className="mt-3 space-y-1.5">
            {bootstrap.routingRules.map((r) => (
              <div
                key={r.id}
                className="flex items-center justify-between rounded-lg border border-slate-100 bg-slate-50 px-3 py-1.5 text-xs"
              >
                <div>
                  <span className="font-medium text-slate-900">{r.name}</span> · 分类{' '}
                  <span className="font-mono">{r.category}</span> → {r.targetSkillGroupName}（顺序 {r.ruleOrder}）
                </div>
                <button
                  type="button"
                  onClick={() => deleteRuleMut.mutate(r.id)}
                  className="text-slate-400 hover:text-rose-600"
                  aria-label={`删除规则 ${r.name}`}
                >
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              </div>
            ))}
          </div>
        )}

        {/* Routing Dry-Run */}
        <div className="mt-5 rounded-lg border border-slate-200 bg-slate-50/70 p-4">
          <div className="text-xs font-semibold text-slate-800">路由试算（与真实建单同源）</div>
          <div className="mt-2.5 grid gap-2 md:grid-cols-4">
            <input
              type="text"
              placeholder="试算分类编码（如 REPAIR）"
              aria-label="试算分类"
              value={dryCategory}
              onChange={(e) => setDryCategory(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-xs"
            />
            <input
              type="text"
              placeholder="试算标题"
              aria-label="试算标题"
              value={dryTitle}
              onChange={(e) => setDryTitle(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-xs"
            />
            <input
              type="text"
              placeholder="试算描述"
              aria-label="试算描述"
              value={dryDesc}
              onChange={(e) => setDryDesc(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-xs"
            />
            <button
              type="button"
              onClick={() => dryRunMut.mutate({ category: dryCategory, title: dryTitle, description: dryDesc })}
              className="inline-flex items-center justify-center gap-1 rounded-lg bg-blue-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-blue-700"
            >
              <Play className="h-3.5 w-3.5" />
              执行路由试算
            </button>
          </div>
          {dryResult && (
            <div className="mt-3 rounded-lg border border-blue-200 bg-blue-50 px-3 py-2 text-xs text-blue-900">
              命中组：<strong>{dryResult.targetSkillGroupName ?? '未命中'}</strong>（组ID:{' '}
              {dryResult.targetSkillGroupId ?? '-'}） · 原因：{dryResult.matchReason} · 默认优先级：
              {dryResult.defaultPriority ?? 'P2'}
            </div>
          )}
        </div>
      </section>
    </div>
  );
}
