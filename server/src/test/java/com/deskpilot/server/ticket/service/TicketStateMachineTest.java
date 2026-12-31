package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketStateMachineTest {

    private final TicketStateMachine fsm = new TicketStateMachine();

    @Test
    void shouldAllowAllWhitelistedTransitions() {
        assertThatCode(() -> fsm.validateTransition("NEW", "AI_HANDLING")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("NEW", "QUEUED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("NEW", "IN_PROGRESS")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("AI_HANDLING", "QUEUED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("AI_HANDLING", "IN_PROGRESS")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("AI_HANDLING", "WAITING_CUSTOMER")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("AI_HANDLING", "WAITING_APPROVAL")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("AI_HANDLING", "RESOLVED")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("QUEUED", "IN_PROGRESS")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("QUEUED", "CLOSED")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("IN_PROGRESS", "WAITING_CUSTOMER")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("IN_PROGRESS", "WAITING_APPROVAL")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("IN_PROGRESS", "RESOLVED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("IN_PROGRESS", "QUEUED")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("WAITING_CUSTOMER", "IN_PROGRESS")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_CUSTOMER", "RESOLVED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_CUSTOMER", "CLOSED")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("WAITING_APPROVAL", "IN_PROGRESS")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_APPROVAL", "AI_HANDLING")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_APPROVAL", "QUEUED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_APPROVAL", "WAITING_CUSTOMER")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("WAITING_APPROVAL", "RESOLVED")).doesNotThrowAnyException();

        assertThatCode(() -> fsm.validateTransition("RESOLVED", "IN_PROGRESS")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("RESOLVED", "QUEUED")).doesNotThrowAnyException();
        assertThatCode(() -> fsm.validateTransition("RESOLVED", "CLOSED")).doesNotThrowAnyException();
    }

    @Test
    void shouldRejectIllegalAndTerminalTransitionsWithConflict() {
        assertConflict("NEW", "RESOLVED");
        assertConflict("NEW", "CLOSED");
        assertConflict("QUEUED", "RESOLVED");
        assertConflict("IN_PROGRESS", "CLOSED");
        assertConflict("RESOLVED", "WAITING_APPROVAL");
        assertConflict("CLOSED", "IN_PROGRESS");
        assertConflict("CLOSED", "RESOLVED");
        assertConflict("UNKNOWN", "IN_PROGRESS");

        assertThatThrownBy(() -> fsm.assertNotClosed("CLOSED"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONFLICT);
    }

    private void assertConflict(String from, String to) {
        assertThat(fsm.canTransition(from, to)).isFalse();
        assertThatThrownBy(() -> fsm.validateTransition(from, to))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONFLICT);
    }
}
