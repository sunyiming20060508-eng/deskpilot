import { AlertTriangle, CheckCircle2, Clock, Flame } from 'lucide-react';
import type { Ticket } from '../types/api';

interface SlaBadgeProps {
  ticket: Pick<Ticket, 'status' | 'slaWarned' | 'slaBreached' | 'resolveDueAt'>;
}

export function SlaBadge({ ticket }: SlaBadgeProps) {
  if (ticket.slaBreached) {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2 py-0.5 text-[11px] font-semibold text-rose-800">
        <Flame className="h-3 w-3" />
        SLA 已违约
      </span>
    );
  }

  if (ticket.status === 'RESOLVED' || ticket.status === 'CLOSED') {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] font-medium text-emerald-700">
        <CheckCircle2 className="h-3 w-3" />
        SLA 已达标
      </span>
    );
  }

  if (ticket.slaWarned) {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-amber-100 px-2 py-0.5 text-[11px] font-semibold text-amber-800">
        <AlertTriangle className="h-3 w-3" />
        SLA 预警
      </span>
    );
  }

  return (
    <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] font-medium text-emerald-700">
      <Clock className="h-3 w-3" />
      SLA 正常
    </span>
  );
}
