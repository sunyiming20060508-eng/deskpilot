package com.deskpilot.server.security;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;

public final class TenantContext {

    private static final ThreadLocal<TenantPrincipal> HOLDER = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(TenantPrincipal principal) {
        HOLDER.set(principal);
    }

    public static TenantPrincipal get() {
        return HOLDER.get();
    }

    public static TenantPrincipal require() {
        TenantPrincipal principal = HOLDER.get();
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少多租户认证上下文");
        }
        return principal;
    }

    public static Long requireTenantId() {
        return require().tenantId();
    }

    public static Long requireUserId() {
        return require().userId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
