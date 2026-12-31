import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '../store/authStore';
import type { UserProfile } from '../types/api';

interface MockClientInstance {
  config: {
    reconnectDelay?: number;
    onConnect?: () => void;
    onDisconnect?: () => void;
    onWebSocketClose?: () => void;
    onStompError?: () => void;
  };
  connected: boolean;
  activate: ReturnType<typeof vi.fn>;
  deactivate: ReturnType<typeof vi.fn>;
  forceDisconnect: ReturnType<typeof vi.fn>;
  subscribe: ReturnType<typeof vi.fn>;
}

const mockClients: MockClientInstance[] = [];

vi.mock('@stomp/stompjs', () => {
  class MockClient {
    config: MockClientInstance['config'];
    connected = false;
    activate = vi.fn();
    deactivate = vi.fn().mockResolvedValue(undefined);
    forceDisconnect = vi.fn();
    subscribe = vi.fn().mockReturnValue({ unsubscribe: vi.fn() });

    constructor(config: MockClientInstance['config']) {
      this.config = config;
      mockClients.push(this);
    }
  }
  return { Client: MockClient };
});

import { useTicketRealtime } from '../hooks/useTicketRealtime';

const DEMO_USER: UserProfile = {
  userId: 103,
  tenantId: 1,
  tenantCode: 'yunfan',
  tenantName: '云帆开放平台 SaaS',
  username: 'agent_chen',
  email: 'chen.agent@yunfan.io',
  displayName: '陈思源',
  role: 'AGENT',
  agentStatus: 'ONLINE',
  skillGroups: [],
};

describe('useTicketRealtime reconnect backoff and lifecycle', () => {
  beforeEach(() => {
    mockClients.length = 0;
    vi.useFakeTimers();
    vi.spyOn(Math, 'random').mockReturnValue(0.5); // jitter = 1.0
    useAuthStore.getState().setSession('token-1', DEMO_USER);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('disables built-in reconnect and uses actual exponential backoff 3->6->12->24->30s, resetting on connect', () => {
    const disconnectEvents = vi.fn();
    window.addEventListener('deskpilot:ws-disconnected', disconnectEvents);

    const { result, unmount } = renderHook(() =>
      useTicketRealtime({ topics: [], onFrame: vi.fn(), enabled: true }),
    );

    expect(mockClients).toHaveLength(1);
    expect(mockClients[0].config.reconnectDelay).toBe(0);
    expect(mockClients[0].activate).toHaveBeenCalledTimes(1);

    const expectedDelays = [3000, 6000, 12000, 24000, 30000, 30000];
    expectedDelays.forEach((delay, idx) => {
      const current = mockClients[idx];
      act(() => {
        current.config.onWebSocketClose?.();
      });
      // Initial connection never succeeded -> must NOT dispatch disconnect event
      expect(disconnectEvents).not.toHaveBeenCalled();

      act(() => {
        vi.advanceTimersByTime(delay - 1);
      });
      expect(mockClients).toHaveLength(idx + 1);

      act(() => {
        vi.advanceTimersByTime(1);
      });
      expect(mockClients).toHaveLength(idx + 2);
      expect(current.deactivate).toHaveBeenCalledTimes(1);
    });

    // Successful connect resets backoff back to 3000ms
    const connectedClient = mockClients[mockClients.length - 1];
    act(() => {
      connectedClient.connected = true;
      connectedClient.config.onConnect?.();
    });
    expect(result.current.connected).toBe(true);

    act(() => {
      connectedClient.connected = false;
      connectedClient.config.onWebSocketClose?.();
    });
    expect(disconnectEvents).toHaveBeenCalledTimes(1);

    act(() => {
      vi.advanceTimersByTime(2999);
    });
    expect(mockClients).toHaveLength(expectedDelays.length + 1);

    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(mockClients).toHaveLength(expectedDelays.length + 2);

    unmount();
    window.removeEventListener('deskpilot:ws-disconnected', disconnectEvents);
  });

  it('deduplicates ERROR->CLOSE disconnect event, calls forceDisconnect, and recovers even without CLOSE', () => {
    const disconnectEvents = vi.fn();
    window.addEventListener('deskpilot:ws-disconnected', disconnectEvents);

    const { result, unmount } = renderHook(() =>
      useTicketRealtime({ topics: [], onFrame: vi.fn(), enabled: true }),
    );

    const first = mockClients[0];
    act(() => {
      first.connected = true;
      first.config.onConnect?.();
    });
    expect(result.current.connected).toBe(true);

    // ERROR followed immediately by CLOSE: single event, single backoff step (3000ms)
    act(() => {
      first.config.onStompError?.();
      first.config.onWebSocketClose?.();
    });
    expect(first.forceDisconnect).toHaveBeenCalledTimes(1);
    expect(disconnectEvents).toHaveBeenCalledTimes(1);
    expect(result.current.connected).toBe(false);

    act(() => {
      vi.advanceTimersByTime(3000);
    });
    expect(mockClients).toHaveLength(2);

    // Reconnect succeeds -> disconnect event is allowed again
    const second = mockClients[1];
    act(() => {
      second.connected = true;
      second.config.onConnect?.();
    });

    // ERROR WITHOUT subsequent CLOSE still triggers reconnect
    act(() => {
      second.config.onStompError?.();
    });
    expect(second.forceDisconnect).toHaveBeenCalledTimes(1);
    expect(disconnectEvents).toHaveBeenCalledTimes(2);

    act(() => {
      vi.advanceTimersByTime(3000);
    });
    expect(mockClients).toHaveLength(3);

    // Late onDisconnect from old client must NOT flip new connected client to false
    const third = mockClients[2];
    act(() => {
      third.connected = true;
      third.config.onConnect?.();
    });
    expect(result.current.connected).toBe(true);
    act(() => {
      first.config.onDisconnect?.();
      second.config.onDisconnect?.();
    });
    expect(result.current.connected).toBe(true);

    unmount();
    window.removeEventListener('deskpilot:ws-disconnected', disconnectEvents);
  });
});
