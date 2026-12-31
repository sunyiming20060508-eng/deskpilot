package com.deskpilot.server.security;

public enum Role {
    CUSTOMER,
    AGENT,
    SUPERVISOR,
    ADMIN;

    public String asAuthority() {
        return "ROLE_" + name();
    }
}
