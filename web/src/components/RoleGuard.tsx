import type { ReactNode } from 'react';
import { Navigate } from 'react-router-dom';
import { canAccessRoute, getDefaultRouteForRole, useAuthStore } from '../store/authStore';

interface RoleGuardProps {
  target: '/portal' | '/agent' | '/admin';
  children: ReactNode;
}

export function RoleGuard({ target, children }: RoleGuardProps) {
  const { token, user } = useAuthStore();

  if (!token || !user) {
    return <Navigate to="/login" replace />;
  }

  if (!canAccessRoute(user.role, target)) {
    return <Navigate to={getDefaultRouteForRole(user.role)} replace />;
  }

  return <>{children}</>;
}
