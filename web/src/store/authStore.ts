import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { AgentStatus, UserProfile, UserRole } from '../types/api';
import { useTicketDraftStore } from './ticketDraftStore';

interface AuthState {
  token: string | null;
  user: UserProfile | null;
  setSession: (token: string, user: UserProfile) => void;
  updateAgentStatus: (status: AgentStatus) => void;
  clearSession: () => void;
}

export function getDefaultRouteForRole(role: UserRole): string {
  switch (role) {
    case 'CUSTOMER':
      return '/portal';
    case 'AGENT':
      return '/agent';
    case 'SUPERVISOR':
    case 'ADMIN':
      return '/admin';
  }
}

export function canAccessRoute(role: UserRole, path: '/portal' | '/agent' | '/admin'): boolean {
  if (path === '/portal') {
    return role === 'CUSTOMER';
  }
  if (path === '/agent') {
    return role === 'AGENT' || role === 'SUPERVISOR' || role === 'ADMIN';
  }
  if (path === '/admin') {
    return role === 'SUPERVISOR' || role === 'ADMIN';
  }
  return false;
}

export const useAuthStore = create<AuthState>()(
  persist(
    (set) => ({
      token: null,
      user: null,
      setSession: (token, user) => set({ token, user }),
      updateAgentStatus: (status) =>
        set((state) => ({
          user: state.user ? { ...state.user, agentStatus: status } : null,
        })),
      clearSession: () => {
        useTicketDraftStore.getState().clearAll();
        set({ token: null, user: null });
      },
    }),
    {
      name: 'deskpilot-auth-v1',
    },
  ),
);
