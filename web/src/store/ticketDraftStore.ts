import { create } from 'zustand';

export type AgentReplyMode = 'PUBLIC' | 'INTERNAL_NOTE';

export interface AgentTicketDraft {
  mode: AgentReplyMode;
  publicContent: string;
  publicVersion: number;
  waitCustomer: boolean;
  internalContent: string;
  internalVersion: number;
}

export interface PortalTicketDraft {
  replyContent: string;
  replyVersion: number;
  csatScore: number;
  csatComment: string;
  csatVersion: number;
}

export const EMPTY_AGENT_DRAFT: AgentTicketDraft = {
  mode: 'PUBLIC',
  publicContent: '',
  publicVersion: 0,
  waitCustomer: false,
  internalContent: '',
  internalVersion: 0,
};

export const EMPTY_PORTAL_DRAFT: PortalTicketDraft = {
  replyContent: '',
  replyVersion: 0,
  csatScore: 5,
  csatComment: '',
  csatVersion: 0,
};

export function buildDraftScopeKey(tenantId?: number | null, userId?: number | null): string | null {
  if (tenantId == null || userId == null) return null;
  return `${tenantId}:${userId}`;
}

export function buildTicketDraftKey(scopeKey: string, ticketId: number): string {
  return `${scopeKey}:${ticketId}`;
}

interface TicketDraftState {
  agentDrafts: Record<string, AgentTicketDraft>;
  portalDrafts: Record<string, PortalTicketDraft>;

  setAgentMode: (scopeKey: string, ticketId: number, mode: AgentReplyMode) => void;
  setAgentContent: (scopeKey: string, ticketId: number, mode: AgentReplyMode, content: string) => void;
  setAgentWaitCustomer: (scopeKey: string, ticketId: number, waitCustomer: boolean) => void;
  clearAgentDraftIfVersionMatches: (
    scopeKey: string,
    ticketId: number,
    mode: AgentReplyMode,
    expectedVersion: number,
  ) => void;

  setPortalReply: (scopeKey: string, ticketId: number, content: string) => void;
  clearPortalReplyIfVersionMatches: (
    scopeKey: string,
    ticketId: number,
    expectedVersion: number,
  ) => void;
  setPortalCsatScore: (scopeKey: string, ticketId: number, score: number) => void;
  setPortalCsatComment: (scopeKey: string, ticketId: number, comment: string) => void;
  clearPortalCsatIfVersionMatches: (
    scopeKey: string,
    ticketId: number,
    expectedVersion: number,
  ) => void;

  clearAll: () => void;
}

export const useTicketDraftStore = create<TicketDraftState>()((set) => ({
  agentDrafts: {},
  portalDrafts: {},

  setAgentMode: (scopeKey, ticketId, mode) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.agentDrafts[key] ?? EMPTY_AGENT_DRAFT;
      return {
        agentDrafts: {
          ...state.agentDrafts,
          [key]: { ...current, mode },
        },
      };
    }),

  setAgentContent: (scopeKey, ticketId, mode, content) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.agentDrafts[key] ?? EMPTY_AGENT_DRAFT;
      const next: AgentTicketDraft =
        mode === 'PUBLIC'
          ? { ...current, publicContent: content, publicVersion: current.publicVersion + 1 }
          : { ...current, internalContent: content, internalVersion: current.internalVersion + 1 };
      return {
        agentDrafts: {
          ...state.agentDrafts,
          [key]: next,
        },
      };
    }),

  setAgentWaitCustomer: (scopeKey, ticketId, waitCustomer) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.agentDrafts[key] ?? EMPTY_AGENT_DRAFT;
      return {
        agentDrafts: {
          ...state.agentDrafts,
          [key]: { ...current, waitCustomer },
        },
      };
    }),

  clearAgentDraftIfVersionMatches: (scopeKey, ticketId, mode, expectedVersion) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.agentDrafts[key];
      if (!current) return state;
      if (mode === 'PUBLIC') {
        if (current.publicVersion !== expectedVersion) return state;
        return {
          agentDrafts: {
            ...state.agentDrafts,
            [key]: {
              ...current,
              publicContent: '',
              publicVersion: current.publicVersion + 1,
            },
          },
        };
      }
      if (current.internalVersion !== expectedVersion) return state;
      return {
        agentDrafts: {
          ...state.agentDrafts,
          [key]: {
            ...current,
            internalContent: '',
            internalVersion: current.internalVersion + 1,
          },
        },
      };
    }),

  setPortalReply: (scopeKey, ticketId, content) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.portalDrafts[key] ?? EMPTY_PORTAL_DRAFT;
      return {
        portalDrafts: {
          ...state.portalDrafts,
          [key]: {
            ...current,
            replyContent: content,
            replyVersion: current.replyVersion + 1,
          },
        },
      };
    }),

  clearPortalReplyIfVersionMatches: (scopeKey, ticketId, expectedVersion) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.portalDrafts[key];
      if (!current || current.replyVersion !== expectedVersion) return state;
      return {
        portalDrafts: {
          ...state.portalDrafts,
          [key]: {
            ...current,
            replyContent: '',
            replyVersion: current.replyVersion + 1,
          },
        },
      };
    }),

  setPortalCsatScore: (scopeKey, ticketId, score) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.portalDrafts[key] ?? EMPTY_PORTAL_DRAFT;
      return {
        portalDrafts: {
          ...state.portalDrafts,
          [key]: {
            ...current,
            csatScore: score,
            csatVersion: current.csatVersion + 1,
          },
        },
      };
    }),

  setPortalCsatComment: (scopeKey, ticketId, comment) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.portalDrafts[key] ?? EMPTY_PORTAL_DRAFT;
      return {
        portalDrafts: {
          ...state.portalDrafts,
          [key]: {
            ...current,
            csatComment: comment,
            csatVersion: current.csatVersion + 1,
          },
        },
      };
    }),

  clearPortalCsatIfVersionMatches: (scopeKey, ticketId, expectedVersion) =>
    set((state) => {
      const key = buildTicketDraftKey(scopeKey, ticketId);
      const current = state.portalDrafts[key];
      if (!current || current.csatVersion !== expectedVersion) return state;
      return {
        portalDrafts: {
          ...state.portalDrafts,
          [key]: {
            ...current,
            csatScore: EMPTY_PORTAL_DRAFT.csatScore,
            csatComment: '',
            csatVersion: current.csatVersion + 1,
          },
        },
      };
    }),

  clearAll: () => set({ agentDrafts: {}, portalDrafts: {} }),
}));
