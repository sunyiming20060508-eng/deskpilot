package com.deskpilot.server.common.util;

import com.deskpilot.server.kb.domain.KbDocument;
import com.deskpilot.server.kb.mapper.KbDocumentMapper;
import com.deskpilot.server.kb.service.AdminKbService;
import com.deskpilot.server.kb.service.KbService;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.service.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SqlLikeSearchIntegrationTest {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private KbService kbService;

    @Autowired
    private AdminKbService adminKbService;

    @Autowired
    private KbDocumentMapper kbDocumentMapper;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTicketIds = new ArrayList<>();
    private final List<Long> createdDocIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        for (Long docId : createdDocIds) {
            jdbcTemplate.update("DELETE FROM kb_document WHERE id = ?", docId);
        }
        createdTicketIds.clear();
        createdDocIds.clear();
    }

    @Test
    void specialCharactersInTicketAndKbSearchShouldMatchLiterallyInPostgres() {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket tExact = ticketService.createPortalTicket("REVIEW_QPS 100% !alert \\path", "测试下划线与特殊字符", "API_INTEGRATION", "P2", false);
        Ticket tWildcardDecoy = ticketService.createPortalTicket("REVIEWXQPS 干扰工单", "不应被下划线通配命中", "API_INTEGRATION", "P2", false);
        createdTicketIds.add(tExact.getId());
        createdTicketIds.add(tWildcardDecoy.getId());

        KbDocument docExact = new KbDocument();
        docExact.setTenantId(1L);
        docExact.setDocCode("A05-EXACT-" + System.nanoTime());
        docExact.setTitle("REVIEW_QPS 100% !doc \\backslash");
        docExact.setCategory("API_INTEGRATION");
        docExact.setSummary("包含特殊字符 REVIEW_QPS");
        docExact.setContent("正文 REVIEW_QPS 100% !alert \\path 中文检索");
        docExact.setTagsJson("[]");
        docExact.setStatus("PUBLISHED");
        docExact.setVersion(1);
        docExact.setSourceType("MANUAL");
        docExact.setCreatedBy(106L);
        kbDocumentMapper.insert(docExact);
        createdDocIds.add(docExact.getId());

        KbDocument docDecoy = new KbDocument();
        docDecoy.setTenantId(1L);
        docDecoy.setDocCode("A05-DECOY-" + System.nanoTime());
        docDecoy.setTitle("REVIEWXQPS 干扰文档");
        docDecoy.setCategory("API_INTEGRATION");
        docDecoy.setSummary("不应被下划线通配命中");
        docDecoy.setContent("正文 REVIEWXQPS");
        docDecoy.setTagsJson("[]");
        docDecoy.setStatus("PUBLISHED");
        docDecoy.setVersion(1);
        docDecoy.setSourceType("MANUAL");
        docDecoy.setCreatedBy(106L);
        kbDocumentMapper.insert(docDecoy);
        createdDocIds.add(docDecoy.getId());

        // 1. Agent ticket queue search
        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        var tResUnderscore = ticketService.listAgentTickets("ALL", null, null, "REVIEW_QPS", 1, 20);
        assertThat(tResUnderscore.total()).isEqualTo(1);
        assertThat(tResUnderscore.items()).extracting(Ticket::getId).containsExactly(tExact.getId());

        assertThat(ticketService.listAgentTickets("ALL", null, null, "100%", 1, 20).items())
                .extracting(Ticket::getId).contains(tExact.getId()).doesNotContain(tWildcardDecoy.getId());
        assertThat(ticketService.listAgentTickets("ALL", null, null, "!alert", 1, 20).items())
                .extracting(Ticket::getId).containsExactly(tExact.getId());
        assertThat(ticketService.listAgentTickets("ALL", null, null, "\\path", 1, 20).items())
                .extracting(Ticket::getId).containsExactly(tExact.getId());

        // 2. Portal KB search
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        var portalKb = kbService.listPublishedArticles(null, "REVIEW_QPS", 1, 20);
        assertThat(portalKb.total()).isEqualTo(1);
        assertThat(portalKb.items()).extracting(KbDocument::getId).containsExactly(docExact.getId());
        assertThat(kbService.listPublishedArticles(null, "!doc", 1, 20).total()).isEqualTo(1);
        assertThat(kbService.listPublishedArticles(null, "\\backslash", 1, 20).total()).isEqualTo(1);
        assertThat(kbService.listPublishedArticles(null, "中文检索", 1, 20).items())
                .extracting(KbDocument::getId).contains(docExact.getId());
        assertThat(kbService.listPublishedArticles(null, "   ", 1, 20).total()).isGreaterThanOrEqualTo(2);

        // 3. Admin KB search
        TenantContext.set(new TenantPrincipal(106L, 1L, "yunfan", "supervisor_xu", "许嘉宁", Role.SUPERVISOR));
        var adminKb = adminKbService.listDocuments(null, "REVIEW_QPS", null, null, 1, 20);
        assertThat(adminKb.total()).isEqualTo(1);
        assertThat(adminKb.items()).extracting(KbDocument::getId).containsExactly(docExact.getId());
    }
}
