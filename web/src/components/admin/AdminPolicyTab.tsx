import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Clock, GitBranch, Save } from 'lucide-react';
import { updateAdminRoutingRule, updateAdminSlaPolicy } from '../../api/endpoints';
import type { AdminBootstrapResponse, RoutingRule, SlaPolicy } from '../../types/api';

interface AdminPolicyTabProps {
  tenantCode?: string;
  bootstrap: AdminBootstrapResponse;
}

function parseKeywords(json: string): string[] {
  try {
    const parsed = JSON.parse(json);
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

export function AdminPolicyTab({ tenantCode, bootstrap }: AdminPolicyTabProps) {
  const queryClient = useQueryClient();
  const [notice, setNotice] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [editingSlaId, setEditingSlaId] = useState<number | null>(null);
  const [frt, setFrt] = useState<number>(30);
  const [ttr, setTtr] = useState<number>(240);
  const [warnRatio, setWarnRatio] = useState<number>(0.8);
  const [slaActive, setSlaActive] = useState<boolean>(true);

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['admin-bootstrap', tenantCode] });
  };

  const slaMutation = useMutation({
    mutationFn: ({ id, payload }: { id: number; payload: { firstResponseMinutes: number; resolveMinutes: number; warnRatio: number; active: boolean } }) =>
      updateAdminSlaPolicy(id, payload),
    onSuccess: (updated) => {
      setErrorMsg(null);
      setEditingSlaId(null);
      setNotice(`SLA 策略 ${updated.priority} 已更新保存`);
      invalidate();
    },
    onError: (err) => {
      setNotice(null);
      setErrorMsg(err instanceof Error ? err.message : 'SLA 策略更新失败，请检查参数');
    },
  });

  const routingMutation = useMutation({
    mutationFn: ({ id, payload }: { id: number; payload: { defaultPriority?: string; autoAiEnabled?: boolean; active?: boolean } }) =>
      updateAdminRoutingRule(id, payload),
    onSuccess: (updated) => {
      setErrorMsg(null);
      setNotice(`路由规则「${updated.name}」配置已更新`);
      invalidate();
    },
    onError: (err) => {
      setNotice(null);
      setErrorMsg(err instanceof Error ? err.message : '路由规则更新失败');
    },
  });

  const startEditSla = (sla: SlaPolicy) => {
    setEditingSlaId(sla.id);
    setFrt(sla.firstResponseMinutes);
    setTtr(sla.resolveMinutes);
    setWarnRatio(Number(sla.warnRatio));
    setSlaActive(sla.active);
  };

  const handleRoutingToggle = (rule: RoutingRule, field: 'autoAiEnabled' | 'active') => {
    routingMutation.mutate({
      id: rule.id,
      payload: {
        defaultPriority: rule.defaultPriority,
        autoAiEnabled: field === 'autoAiEnabled' ? !rule.autoAiEnabled : rule.autoAiEnabled,
        active: field === 'active' ? !rule.active : rule.active,
      },
    });
  };

  return (
    <div className="space-y-6">
      {notice && (
        <div className="rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2.5 text-xs text-emerald-800">
          {notice}
        </div>
      )}
      {errorMsg && (
        <div className="rounded-lg border border-rose-200 bg-rose-50 px-4 py-2.5 text-xs text-rose-800" role="alert">
          {errorMsg}
        </div>
      )}

      {/* SLA Policies Table */}
      <section className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
        <div className="flex items-center gap-2">
          <Clock className="h-4 w-4 text-slate-500" />
          <h2 className="text-sm font-semibold text-slate-900">SLA 响应与解决策略（支持在线调优）</h2>
        </div>
        <div className="mt-4 overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 text-slate-500">
              <tr>
                <th className="py-2 pr-4 font-medium">优先级</th>
                <th className="py-2 pr-4 font-medium">策略名称</th>
                <th className="py-2 pr-4 font-medium">首次响应 (FRT 分钟)</th>
                <th className="py-2 pr-4 font-medium">解决时限 (TTR 分钟)</th>
                <th className="py-2 pr-4 font-medium">预警水位</th>
                <th className="py-2 pr-4 font-medium">状态</th>
                <th className="py-2 font-medium">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 text-slate-700">
              {bootstrap.slaPolicies.map((sla) => {
                const isEditing = editingSlaId === sla.id;
                return (
                  <tr key={sla.id}>
                    <td className="py-2.5 pr-4 font-mono font-semibold text-slate-900">{sla.priority}</td>
                    <td className="py-2.5 pr-4">{sla.name}</td>
                    <td className="py-2.5 pr-4">
                      {isEditing ? (
                        <input
                          type="number"
                          min={1}
                          value={frt}
                          onChange={(e) => setFrt(Number(e.target.value))}
                          className="w-20 rounded border border-slate-300 px-2 py-1"
                        />
                      ) : (
                        `${sla.firstResponseMinutes} 分钟`
                      )}
                    </td>
                    <td className="py-2.5 pr-4">
                      {isEditing ? (
                        <input
                          type="number"
                          min={1}
                          value={ttr}
                          onChange={(e) => setTtr(Number(e.target.value))}
                          className="w-24 rounded border border-slate-300 px-2 py-1"
                        />
                      ) : (
                        `${sla.resolveMinutes} 分钟`
                      )}
                    </td>
                    <td className="py-2.5 pr-4">
                      {isEditing ? (
                        <input
                          type="number"
                          step={0.05}
                          min={0.1}
                          max={0.99}
                          value={warnRatio}
                          onChange={(e) => setWarnRatio(Number(e.target.value))}
                          className="w-20 rounded border border-slate-300 px-2 py-1"
                        />
                      ) : (
                        `${Math.round(sla.warnRatio * 100)}%`
                      )}
                    </td>
                    <td className="py-2.5 pr-4">
                      {isEditing ? (
                        <label className="inline-flex items-center gap-1.5">
                          <input
                            type="checkbox"
                            checked={slaActive}
                            onChange={(e) => setSlaActive(e.target.checked)}
                          />
                          生效
                        </label>
                      ) : (
                        <span
                          className={`rounded-full px-2 py-0.5 ${
                            sla.active ? 'bg-emerald-50 text-emerald-700' : 'bg-slate-100 text-slate-500'
                          }`}
                        >
                          {sla.active ? '生效中' : '已停用'}
                        </span>
                      )}
                    </td>
                    <td className="py-2.5">
                      {isEditing ? (
                        <div className="flex items-center gap-1.5">
                          <button
                            type="button"
                            disabled={slaMutation.isPending}
                            onClick={() =>
                              slaMutation.mutate({
                                id: sla.id,
                                payload: {
                                  firstResponseMinutes: frt,
                                  resolveMinutes: ttr,
                                  warnRatio,
                                  active: slaActive,
                                },
                              })
                            }
                            className="inline-flex items-center gap-1 rounded bg-slate-900 px-2.5 py-1 text-[11px] font-medium text-white"
                          >
                            <Save className="h-3 w-3" />
                            保存
                          </button>
                          <button
                            type="button"
                            onClick={() => setEditingSlaId(null)}
                            className="rounded border border-slate-300 px-2 py-1 text-[11px] text-slate-600"
                          >
                            取消
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => startEditSla(sla)}
                          className="rounded border border-slate-200 px-2.5 py-1 text-[11px] text-slate-700 hover:bg-slate-50"
                        >
                          编辑
                        </button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>

      {/* Routing Rules Table */}
      <section className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
        <div className="flex items-center gap-2">
          <GitBranch className="h-4 w-4 text-slate-500" />
          <h2 className="text-sm font-semibold text-slate-900">智能路由规则表</h2>
        </div>
        <div className="mt-4 overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 text-slate-500">
              <tr>
                <th className="py-2 pr-4 font-medium">顺序</th>
                <th className="py-2 pr-4 font-medium">规则名称</th>
                <th className="py-2 pr-4 font-medium">分类</th>
                <th className="py-2 pr-4 font-medium">目标技能组</th>
                <th className="py-2 pr-4 font-medium">默认优先级</th>
                <th className="py-2 pr-4 font-medium">AI 自动分流</th>
                <th className="py-2 pr-4 font-medium">启停</th>
                <th className="py-2 font-medium">触发关键词</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 text-slate-700">
              {bootstrap.routingRules.map((rule) => (
                <tr key={rule.id}>
                  <td className="py-2.5 pr-4 font-mono">{rule.ruleOrder}</td>
                  <td className="py-2.5 pr-4 font-medium text-slate-900">{rule.name}</td>
                  <td className="py-2.5 pr-4 font-mono">{rule.category}</td>
                  <td className="py-2.5 pr-4">{rule.targetSkillGroupName}</td>
                  <td className="py-2.5 pr-4">
                    <select
                      value={rule.defaultPriority}
                      onChange={(e) =>
                        routingMutation.mutate({
                          id: rule.id,
                          payload: { defaultPriority: e.target.value },
                        })
                      }
                      className="rounded border border-slate-200 bg-white px-1.5 py-0.5 font-mono text-xs"
                    >
                      {['P0', 'P1', 'P2', 'P3'].map((p) => (
                        <option key={p} value={p}>
                          {p}
                        </option>
                      ))}
                    </select>
                  </td>
                  <td className="py-2.5 pr-4">
                    <button
                      type="button"
                      onClick={() => handleRoutingToggle(rule, 'autoAiEnabled')}
                      className={`rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                        rule.autoAiEnabled
                          ? 'bg-indigo-50 text-indigo-700'
                          : 'bg-slate-100 text-slate-500'
                      }`}
                    >
                      {rule.autoAiEnabled ? 'AI 开启' : '直转人工'}
                    </button>
                  </td>
                  <td className="py-2.5 pr-4">
                    <button
                      type="button"
                      onClick={() => handleRoutingToggle(rule, 'active')}
                      className={`rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                        rule.active
                          ? 'bg-emerald-50 text-emerald-700'
                          : 'bg-slate-100 text-slate-500'
                      }`}
                    >
                      {rule.active ? '生效中' : '已停用'}
                    </button>
                  </td>
                  <td className="py-2.5">
                    <div className="flex flex-wrap gap-1">
                      {parseKeywords(rule.keywordsJson).map((kw) => (
                        <span key={kw} className="rounded bg-slate-100 px-1.5 py-0.5 text-[11px]">
                          {kw}
                        </span>
                      ))}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      {/* Skill Groups + Staff List */}
      <section className="grid gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          <h2 className="text-sm font-semibold text-slate-900">技能组拓扑</h2>
          <div className="mt-4 divide-y divide-slate-100">
            {bootstrap.skillGroups.map((group) => (
              <div key={group.id} className="flex items-start justify-between py-2.5 first:pt-0 last:pb-0">
                <div>
                  <div className="flex items-center gap-2">
                    <span className="text-sm font-medium text-slate-900">{group.name}</span>
                    <span className="font-mono text-xs text-slate-400">{group.groupCode}</span>
                  </div>
                  <p className="mt-0.5 text-xs text-slate-500">{group.description}</p>
                </div>
                <span className="shrink-0 rounded bg-slate-100 px-2 py-0.5 text-xs font-medium text-slate-700">
                  Tier {group.tier}
                </span>
              </div>
            ))}
          </div>
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          <h2 className="text-sm font-semibold text-slate-900">本租户坐席与管理人员</h2>
          <div className="mt-4 overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-slate-200 text-slate-500">
                <tr>
                  <th className="py-2 pr-4 font-medium">姓名</th>
                  <th className="py-2 pr-4 font-medium">角色</th>
                  <th className="py-2 pr-4 font-medium">在线状态</th>
                  <th className="py-2 font-medium">并发上限</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 text-slate-700">
                {bootstrap.staffMembers.map((member) => (
                  <tr key={member.id}>
                    <td className="py-2 pr-4 font-medium text-slate-900">{member.displayName}</td>
                    <td className="py-2 pr-4 font-mono">{member.role}</td>
                    <td className="py-2 pr-4">{member.agentStatus}</td>
                    <td className="py-2">{member.maxConcurrentTickets}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </section>
    </div>
  );
}
