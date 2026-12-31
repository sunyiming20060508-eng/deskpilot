import { useState } from 'react';
import { BookOpen, ChevronDown, ChevronUp } from 'lucide-react';
import type { CitationItem } from '../types/api';

interface CitationChipsProps {
  citationsJson: string | null | undefined;
}

function parseCitations(raw: string | null | undefined): CitationItem[] {
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? (parsed as CitationItem[]) : [];
  } catch {
    return [];
  }
}

export function CitationChips({ citationsJson }: CitationChipsProps) {
  const citations = parseCitations(citationsJson);
  const [expandedLabel, setExpandedLabel] = useState<string | null>(null);

  if (citations.length === 0) return null;

  const activeItem = citations.find((c) => c.label === expandedLabel);

  return (
    <div className="mt-2 space-y-2">
      <div className="flex flex-wrap gap-1.5">
        {citations.map((item) => {
          const isOpen = expandedLabel === item.label;
          return (
            <button
              key={`${item.label}-${item.docCode}`}
              type="button"
              onClick={() => setExpandedLabel(isOpen ? null : item.label)}
              className={`inline-flex items-center gap-1 rounded-md border px-2 py-0.5 text-[11px] font-medium transition ${
                isOpen
                  ? 'border-blue-500 bg-blue-50 text-blue-800'
                  : 'border-slate-200 bg-white text-slate-700 hover:border-blue-300 hover:bg-blue-50/50'
              }`}
            >
              <BookOpen className="h-3 w-3 text-blue-600" />
              <span className="font-mono font-semibold">[{item.label}]</span>
              <span className="font-mono">{item.docCode}</span>
              <span className="max-w-[140px] truncate">· {item.docTitle}</span>
              {isOpen ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
            </button>
          );
        })}
      </div>

      {activeItem && (
        <div className="rounded-lg border border-blue-200 bg-blue-50/70 p-2.5 text-xs text-slate-800">
          <div className="flex items-center justify-between gap-2 font-medium text-blue-900">
            <span>
              [{activeItem.label}] {activeItem.docCode} · {activeItem.docTitle}
            </span>
            {typeof activeItem.score === 'number' && (
              <span className="rounded bg-blue-100 px-1.5 py-0.5 font-mono text-[10px] text-blue-800">
                相关性 {(activeItem.score * 100).toFixed(0)}%
              </span>
            )}
          </div>
          <p className="mt-1.5 whitespace-pre-line leading-5 text-slate-700">{activeItem.snippet}</p>
        </div>
      )}
    </div>
  );
}
