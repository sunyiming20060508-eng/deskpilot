package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

@Component
public class TicketStateMachine {

    public static final String NEW = "NEW";
    public static final String AI_HANDLING = "AI_HANDLING";
    public static final String QUEUED = "QUEUED";
    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String WAITING_CUSTOMER = "WAITING_CUSTOMER";
    public static final String WAITING_APPROVAL = "WAITING_APPROVAL";
    public static final String RESOLVED = "RESOLVED";
    public static final String CLOSED = "CLOSED";

    public static final Set<String> VALID_STATUSES = Set.of(
            NEW, AI_HANDLING, QUEUED, IN_PROGRESS,
            WAITING_CUSTOMER, WAITING_APPROVAL, RESOLVED, CLOSED
    );

    public static final Set<String> ACTIVE_WORKLOAD_STATUSES = Set.of(
            IN_PROGRESS, WAITING_CUSTOMER, WAITING_APPROVAL
    );

    private static final Map<String, Set<String>> ALLOWED_TRANSITIONS = Map.of(
            NEW, Set.of(AI_HANDLING, QUEUED, IN_PROGRESS),
            AI_HANDLING, Set.of(QUEUED, IN_PROGRESS, WAITING_CUSTOMER, WAITING_APPROVAL, RESOLVED),
            QUEUED, Set.of(IN_PROGRESS, CLOSED),
            IN_PROGRESS, Set.of(WAITING_CUSTOMER, WAITING_APPROVAL, RESOLVED, QUEUED),
            WAITING_CUSTOMER, Set.of(IN_PROGRESS, AI_HANDLING, QUEUED, RESOLVED, CLOSED),
            WAITING_APPROVAL, Set.of(IN_PROGRESS, AI_HANDLING, QUEUED, WAITING_CUSTOMER, RESOLVED),
            RESOLVED, Set.of(IN_PROGRESS, QUEUED, AI_HANDLING, CLOSED),
            CLOSED, Set.of()
    );

    public boolean canTransition(String fromStatus, String toStatus) {
        if (fromStatus == null || toStatus == null) {
            return false;
        }
        Set<String> allowed = ALLOWED_TRANSITIONS.get(fromStatus);
        return allowed != null && allowed.contains(toStatus);
    }

    public void validateTransition(String fromStatus, String toStatus) {
        if (!VALID_STATUSES.contains(fromStatus) || !VALID_STATUSES.contains(toStatus)) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "非法工单状态: " + fromStatus + " -> " + toStatus
            );
        }
        if (CLOSED.equals(fromStatus)) {
            throw new BusinessException(ErrorCode.CONFLICT, "工单已关闭，禁止任何状态变更");
        }
        if (!canTransition(fromStatus, toStatus)) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "不允许的工单状态流转: " + fromStatus + " -> " + toStatus
            );
        }
    }

    public void assertNotClosed(String status) {
        if (CLOSED.equals(status)) {
            throw new BusinessException(ErrorCode.CONFLICT, "工单已关闭，禁止修改或发送消息");
        }
    }

    public boolean isTerminal(String status) {
        return RESOLVED.equals(status) || CLOSED.equals(status);
    }
}
