package com.deskpilot.server.tool.domain;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;

public enum ToolDefinition {

    QUERY_ORDER("query_order", "L1_READ"),
    QUERY_API_QUOTA("query_api_quota", "L1_READ"),
    REFUND_ORDER("refund_order", "L2_HIGH_WRITE"),
    RESET_API_KEY("reset_api_key", "L2_HIGH_WRITE"),
    UPGRADE_API_QUOTA("upgrade_api_quota", "L2_HIGH_WRITE");

    private final String toolName;
    private final String riskLevel;

    ToolDefinition(String toolName, String riskLevel) {
        this.toolName = toolName;
        this.riskLevel = riskLevel;
    }

    public String getToolName() {
        return toolName;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public boolean isReadOnly() {
        return "L1_READ".equals(riskLevel);
    }

    public boolean isHighWrite() {
        return "L2_HIGH_WRITE".equals(riskLevel);
    }

    public static ToolDefinition fromName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "工具名称不能为空");
        }
        String normalized = rawName.trim().toLowerCase();
        for (ToolDefinition def : values()) {
            if (def.toolName.equals(normalized)) {
                return def;
            }
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "未在安全白名单中的工具: " + rawName);
    }
}
