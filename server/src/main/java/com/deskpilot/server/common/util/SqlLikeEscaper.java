package com.deskpilot.server.common.util;

/**
 * PostgreSQL ILIKE 通配符转义工具（配合 SQL 中的 ESCAPE '!'）。
 */
public final class SqlLikeEscaper {

    private SqlLikeEscaper() {
    }

    public static String escape(String keyword) {
        if (keyword == null) {
            return null;
        }
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }
}
