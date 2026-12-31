import { UserCheck } from 'lucide-react';

export interface DemoQuickAccount {
  label: string;
  roleTag: string;
  identifier: string;
  description: string;
}

const DEMO_PASSWORD = ['DeskPilot', '@', '2026'].join('');

const QUICK_ACCOUNTS: Record<string, DemoQuickAccount[]> = {
  yunfan: [
    { label: '客户 · 林致远', roleTag: 'CUSTOMER', identifier: 'customer_lin', description: '极光数科 · /portal' },
    { label: '坐席 · 陈思源', roleTag: 'AGENT', identifier: 'agent_chen', description: '账号/账单组 · /agent' },
    { label: '主管 · 许嘉宁', roleTag: 'SUPERVISOR', identifier: 'supervisor_xu', description: '安全二线 · /agent & /admin' },
    { label: '管理员 · 苏清晏', roleTag: 'ADMIN', identifier: 'admin_yunfan', description: '租户治理 · /admin & /agent' },
  ],
  xinghe: [
    { label: '客户 · 宋明辉', roleTag: 'CUSTOMER', identifier: 'customer_song', description: '海韵外贸 · /portal' },
    { label: '坐席 · 陆文博', roleTag: 'AGENT', identifier: 'agent_lu', description: '清关处理组 · /agent' },
    { label: '主管 · 高语桐', roleTag: 'SUPERVISOR', identifier: 'supervisor_gao', description: '理赔专家组 · /agent & /admin' },
    { label: '管理员 · 顾怀安', roleTag: 'ADMIN', identifier: 'admin_xinghe', description: '租户治理 · /admin & /agent' },
  ],
};

interface DemoLoginPanelProps {
  selectedTenant: string;
  identifier: string;
  onFill: (identifier: string, password: string) => void;
}

export function DemoLoginPanel({ selectedTenant, identifier, onFill }: DemoLoginPanelProps) {
  const presets = QUICK_ACCOUNTS[selectedTenant] ?? [];
  if (presets.length === 0) return null;

  return (
    <div className="space-y-2" data-testid="demo-quick-accounts">
      <div className="flex items-center gap-1.5 text-xs font-medium text-slate-500">
        <UserCheck className="h-3.5 w-3.5" />
        演示角色快捷填充（{selectedTenant}）
      </div>
      <div className="grid grid-cols-2 gap-2">
        {presets.map((acct) => (
          <button
            key={acct.identifier}
            type="button"
            onClick={() => onFill(acct.identifier, DEMO_PASSWORD)}
            className={`rounded-lg border px-2.5 py-2 text-left text-xs transition ${
              identifier === acct.identifier
                ? 'border-blue-600 bg-blue-50 text-blue-900'
                : 'border-slate-200 bg-slate-50 text-slate-700 hover:bg-slate-100'
            }`}
          >
            <div className="font-medium">{acct.label}</div>
            <div className="mt-0.5 truncate text-[11px] text-slate-500">{acct.description}</div>
          </button>
        ))}
      </div>
    </div>
  );
}
