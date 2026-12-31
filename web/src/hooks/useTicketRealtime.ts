import { useEffect, useRef, useState } from 'react';
import { Client, type StompSubscription } from '@stomp/stompjs';
import { useAuthStore } from '../store/authStore';

export interface RealtimeFrame {
  type: string;
  ticketId?: number;
  message?: unknown;
  event?: unknown;
  [key: string]: unknown;
}

interface UseTicketRealtimeOptions {
  topics: string[];
  onFrame: (frame: RealtimeFrame) => void;
  onReconnect?: () => void;
  enabled?: boolean;
}

const RECONNECT_BACKOFF_MS = [3000, 6000, 12000, 24000, 30000] as const;

export function useTicketRealtime({
  topics,
  onFrame,
  onReconnect,
  enabled = true,
}: UseTicketRealtimeOptions) {
  const token = useAuthStore((s) => s.token);
  const [connected, setConnected] = useState(false);
  const clientRef = useRef<Client | null>(null);
  const onFrameRef = useRef(onFrame);
  const onReconnectRef = useRef(onReconnect);
  const hasConnectedOnceRef = useRef(false);
  const disconnectNotifiedRef = useRef(false);
  const reconnectAttemptRef = useRef(0);
  const reconnectTimerRef = useRef<number | undefined>(undefined);
  const subscriptions = useRef(new Map<string, StompSubscription>());
  const reconnectPending = useRef(false);

  onFrameRef.current = onFrame;
  onReconnectRef.current = onReconnect;

  const topicsKey = topics.join('|');

  // Effect 1: Connection lifecycle (depends ONLY on enabled & token -> zero reconnect when switching tickets)
  useEffect(() => {
    if (!enabled || !token || typeof window === 'undefined' || !('WebSocket' in window)) {
      setConnected(false);
      return;
    }

    let disposed = false;
    hasConnectedOnceRef.current = false;
    disconnectNotifiedRef.current = false;
    reconnectAttemptRef.current = 0;
    reconnectPending.current = false;
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const brokerURL = `${protocol}//${window.location.host}/ws`;

    const clearReconnectTimer = () => {
      if (reconnectTimerRef.current !== undefined) {
        window.clearTimeout(reconnectTimerRef.current);
        reconnectTimerRef.current = undefined;
      }
    };

    const notifyDisconnected = () => {
      if (hasConnectedOnceRef.current && !disconnectNotifiedRef.current) {
        disconnectNotifiedRef.current = true;
        window.dispatchEvent(new Event('deskpilot:ws-disconnected'));
      }
    };

    const scheduleReconnect = () => {
      if (disposed || reconnectTimerRef.current !== undefined) return;
      const idx = Math.min(reconnectAttemptRef.current, RECONNECT_BACKOFF_MS.length - 1);
      const jitter = 0.8 + Math.random() * 0.4;
      const delay = Math.round(RECONNECT_BACKOFF_MS[idx] * jitter);
      reconnectAttemptRef.current = Math.min(idx + 1, RECONNECT_BACKOFF_MS.length - 1);
      reconnectTimerRef.current = window.setTimeout(() => {
        reconnectTimerRef.current = undefined;
        if (!disposed) connect();
      }, delay);
    };

    const connect = () => {
      if (disposed) return;
      clearReconnectTimer();
      const prev = clientRef.current;
      if (prev) {
        clientRef.current = null;
        void prev.deactivate();
      }

      // Disable @stomp/stompjs built-in reconnect loop because v7 caches _nextReconnectDelay
      // internally at activate()/onConnect(); manage exponential backoff + jitter explicitly.
      const client = new Client({
        brokerURL,
        connectHeaders: {
          Authorization: `Bearer ${token}`,
        },
        reconnectDelay: 0,
        heartbeatIncoming: 15000,
        heartbeatOutgoing: 15000,
        debug: () => {
          // Silence verbose STOMP frame logs
        },
        onConnect: () => {
          if (disposed || clientRef.current !== client) return;
          clearReconnectTimer();
          reconnectAttemptRef.current = 0;
          disconnectNotifiedRef.current = false;
          reconnectPending.current = hasConnectedOnceRef.current;
          setConnected(true);
          hasConnectedOnceRef.current = true;
        },
        onDisconnect: () => {
          if (disposed || clientRef.current !== client) return;
          setConnected(false);
        },
        onWebSocketClose: () => {
          if (disposed || clientRef.current !== client) return;
          subscriptions.current.clear();
          setConnected(false);
          notifyDisconnected();
          scheduleReconnect();
        },
        onStompError: () => {
          if (disposed || clientRef.current !== client) return;
          subscriptions.current.clear();
          setConnected(false);
          notifyDisconnected();
          scheduleReconnect();
          try {
            void client.forceDisconnect();
          } catch {
            // Reconnect timer is already scheduled above.
          }
        },
      });

      clientRef.current = client;
      try {
        client.activate();
      } catch {
        if (clientRef.current === client) {
          setConnected(false);
          notifyDisconnected();
          scheduleReconnect();
        }
      }
    };

    connect();

    return () => {
      disposed = true;
      clearReconnectTimer();
      setConnected(false);
      subscriptions.current.clear();
      const current = clientRef.current;
      clientRef.current = null;
      void current?.deactivate();
    };
  }, [enabled, token]);

  // Effect 2: Topic subscription lifecycle (hot-swaps subscriptions without dropping WS connection)
  useEffect(() => {
    const client = clientRef.current;
    if (!connected || !client?.connected) return;

    // Preserve the queue subscription across ticket changes, including the first auto-selection.
    const wanted = new Set(topicsKey.split('|').filter(Boolean));
    const active = subscriptions.current;
    for (const [topic, subscription] of active) {
      if (wanted.has(topic)) continue;
      active.delete(topic);
      if (client.connected) subscription.unsubscribe();
    }
    for (const topic of wanted) {
      if (active.has(topic)) continue;
      const sub = client.subscribe(topic, (msg) => {
        if (active.get(topic) !== sub) return;
        let parsed: RealtimeFrame;
        try {
          parsed = JSON.parse(msg.body);
        } catch {
          return;
        }
        if (!parsed || typeof parsed.type !== 'string') return;
        const match = topic.match(/\/ticket\/(\d+)$/);
        if (match && parsed.ticketId !== Number(match[1])) return;
        onFrameRef.current(parsed);
      });
      active.set(topic, sub);
    }
    if (reconnectPending.current) {
      reconnectPending.current = false;
      onReconnectRef.current?.();
    }
  }, [connected, topicsKey]);

  return { connected };
}
