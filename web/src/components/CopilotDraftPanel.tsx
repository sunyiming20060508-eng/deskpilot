import { useEffect, useRef, useState } from 'react';
import { ClipboardPaste, Loader2, Sparkles, Square } from 'lucide-react';
import { streamAgentCopilotDraft } from '../api/endpoints';
import { CitationChips } from './CitationChips';
import type { CitationItem, CopilotMetaEvent } from '../types/api';

interface CopilotDraftPanelProps {
  ticketId: number;
  copilotDraftAllowed?: boolean;
  deploymentMode?: string;
  onFillReply: (draftText: string, ticketId: number) => void;
  onApplyTag?: (tag: string, ticketId: number) => void;
}

type DraftStatus = 'idle' | 'streaming' | 'done' | 'error' | 'stopped';

export function CopilotDraftPanel({
  ticketId,
  copilotDraftAllowed = true,
  deploymentMode,
  onFillReply,
  onApplyTag,
}: CopilotDraftPanelProps) {
  const [agentHint, setAgentHint] = useState('');
  const [draftStatus, setDraftStatus] = useState<DraftStatus>('idle');
  const [draftText, setDraftText] = useState('');
  const [citations, setCitations] = useState<CitationItem[]>([]);
  const [meta, setMeta] = useState<CopilotMetaEvent | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const activeTicketIdRef = useRef<number>(ticketId);
  const requestSeqRef = useRef<number>(0);

  const streaming = draftStatus === 'streaming';
  activeTicketIdRef.current = ticketId;

  useEffect(() => {
    requestSeqRef.current += 1;
    abortRef.current?.abort();
    abortRef.current = null;
    setAgentHint('');
    setDraftStatus('idle');
    setDraftText('');
    setCitations([]);
    setMeta(null);
    setErrorMsg(null);
  }, [ticketId]);

  useEffect(() => {
    return () => {
      requestSeqRef.current += 1;
      abortRef.current?.abort();
      abortRef.current = null;
    };
  }, []);

  const handleGenerate = async () => {
    if (!copilotDraftAllowed) {
      setErrorMsg(
        `当前部署模式(${deploymentMode || 'HUMAN_ONLY'})未启用 AI 坐席草稿能力，请直接人工编辑回复`,
      );
      return;
    }
    const requestTicketId = ticketId;
    const requestSeq = requestSeqRef.current + 1;
    requestSeqRef.current = requestSeq;

    abortRef.current?.abort();
    const controller = new AbortController();
    abortRef.current = controller;

    const isStale = () =>
      controller.signal.aborted ||
      requestSeqRef.current !== requestSeq ||
      activeTicketIdRef.current !== requestTicketId;

    let hadError = false;
    let completed = false;

    setDraftStatus('streaming');
    setDraftText('');
    setCitations([]);
    setMeta(null);
    setErrorMsg(null);

    try {
      await streamAgentCopilotDraft(
        requestTicketId,
        agentHint.trim(),
        {
          onCitations: (items) => {
            if (!isStale()) setCitations(items);
          },
          onToken: (delta) => {
            if (!isStale()) setDraftText((prev) => prev + delta);
          },
          onMeta: (m) => {
            if (!isStale()) setMeta(m);
          },
          onError: (msg) => {
            if (!isStale()) {
              hadError = true;
              setErrorMsg(msg);
              setDraftStatus('error');
            }
          },
          onDone: () => {
            if (!isStale() && !hadError) {
              completed = true;
              setDraftStatus('done');
            }
          },
        },
        controller.signal,
      );
    } catch (err) {
      if (!isStale() && (err as Error)?.name !== 'AbortError') {
        hadError = true;
        setErrorMsg(err instanceof Error ? err.message : '流式生成草稿失败');
        setDraftStatus('error');
      }
    } finally {
      if (!isStale() && !hadError && !completed) {
        setDraftStatus('error');
        setErrorMsg((prev) => prev ?? '流式连接提前结束，草稿可能不完整');
      }
    }
  };

  const handleStop = () => {
    requestSeqRef.current += 1;
    abortRef.current?.abort();
    abortRef.current = null;
    setDraftStatus('stopped');
  };

  const fillDisabled = draftStatus === 'streaming' || draftStatus === 'error';
  const fillLabel =
    draftStatus === 'stopped'
      ? '填入未完成草稿'
      : draftStatus === 'error'
        ? '草稿未完成（不可直接填入）'
        : '一键填入回复框';

  return (
    <div className="rounded-xl border border-slate-200 bg-white p-4">
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-slate-600">
          <Sparkles className="h-3.5 w-3.5 text-blue-600" />
          AI Copilot 流式草拟
        </div>
        {streaming && (
          <span className="inline-flex items-center gap-1 text-[10px] font-medium text-blue-600">
            <Loader2 className="h-3 w-3 animate-spin" />
            生成中...
          </span>
        )}
      </div>

      {!copilotDraftAllowed ? (
        <div
          data-testid="copilot-disabled-notice"
          className="mt-2.5 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs leading-5 text-amber-800"
        >
          <p className="font-medium">当前模式未启用 AI 坐席草稿</p>
          <p className="mt-1 text-[11px] text-amber-700">
            部署模式为 {deploymentMode || 'HUMAN_ONLY'}（纯人工），AI 草稿功能已关闭。请直接在回复框手动编写并发送回复。
          </p>
          <button
            type="button"
            disabled
            className="mt-2 inline-flex w-full cursor-not-allowed items-center justify-center gap-1.5 rounded-lg bg-slate-200 px-3 py-1.5 text-xs font-medium text-slate-500"
          >
            <Sparkles className="h-3.5 w-3.5" />
            生成 AI 草稿（当前模式不可用）
          </button>
        </div>
      ) : (
        <div className="mt-2.5 space-y-2">
          <input
            type="text"
            value={agentHint}
            onChange={(e) => setAgentHint(e.target.value)}
            placeholder="可选坐席提示，如：礼貌道歉并说明 3 个工作日退回原渠道"
            className="w-full rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs outline-none focus:border-slate-900"
          />

          <div className="flex items-center gap-1.5">
            {!streaming ? (
              <button
                type="button"
                onClick={() => void handleGenerate()}
                className="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-blue-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-blue-700"
              >
                <Sparkles className="h-3.5 w-3.5" />
                生成 AI 草稿
              </button>
            ) : (
              <button
                type="button"
                onClick={handleStop}
                className="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-slate-700 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800"
              >
                <Square className="h-3 w-3" />
                停止生成
              </button>
            )}
          </div>
        </div>
      )}

      {errorMsg && (
        <div className="mt-2.5 rounded-lg border border-red-200 bg-red-50 px-2.5 py-1.5 text-[11px] text-red-700">
          {errorMsg}
        </div>
      )}

      {citations.length > 0 && (
        <div className="mt-2.5">
          <p className="text-[10px] font-medium text-slate-500">本租户命中引用</p>
          <CitationChips citationsJson={JSON.stringify(citations)} />
        </div>
      )}

      {draftText.trim() && (
        <div className="mt-2.5 space-y-2">
          <div
            data-testid="copilot-draft-preview"
            className="max-h-48 overflow-y-auto whitespace-pre-line rounded-lg border border-blue-200 bg-blue-50/50 p-2.5 text-xs leading-5 text-slate-800"
          >
            {draftText}
          </div>
          <button
            type="button"
            disabled={fillDisabled}
            onClick={() => onFillReply(draftText, ticketId)}
            className="inline-flex w-full items-center justify-center gap-1.5 rounded-lg border border-slate-900 bg-white px-3 py-1.5 text-xs font-medium text-slate-900 hover:bg-slate-900 hover:text-white disabled:cursor-not-allowed disabled:opacity-50 disabled:hover:bg-white disabled:hover:text-slate-900"
          >
            <ClipboardPaste className="h-3.5 w-3.5" />
            {fillLabel}
          </button>
        </div>
      )}

      {meta && (
        <div className="mt-2.5 space-y-1.5 rounded-lg bg-slate-50 p-2.5 text-[11px] text-slate-600">
          <p>
            <span className="font-medium text-slate-800">会话摘要：</span>
            {meta.summary}
          </p>
          {meta.suggestedTags.length > 0 && (
            <div className="flex flex-wrap gap-1">
              {meta.suggestedTags.map((tag) =>
                onApplyTag ? (
                  <button
                    key={tag}
                    type="button"
                    onClick={() => onApplyTag(tag, ticketId)}
                    title="点击贴标到当前工单"
                    className="rounded bg-slate-200/80 px-1.5 py-0.5 text-[10px] font-medium text-slate-700 transition hover:bg-blue-600 hover:text-white"
                  >
                    #{tag}
                  </button>
                ) : (
                  <span
                    key={tag}
                    className="rounded bg-slate-200/80 px-1.5 py-0.5 text-[10px] font-medium text-slate-700"
                  >
                    #{tag}
                  </span>
                ),
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
