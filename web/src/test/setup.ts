import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach, vi } from 'vitest';
import { useAuthStore } from '../store/authStore';

afterEach(() => {
  cleanup();
  useAuthStore.getState().clearSession();
  localStorage.clear();
  vi.restoreAllMocks();
});
