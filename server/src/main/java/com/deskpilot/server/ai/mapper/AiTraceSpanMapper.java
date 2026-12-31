package com.deskpilot.server.ai.mapper;

import com.deskpilot.server.ai.domain.AiTraceSpan;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface AiTraceSpanMapper {

    @Select("""
            SELECT id, tenant_id, ticket_id, trace_id, span_name, graph_name, status,
                   latency_ms, input_tokens, output_tokens,
                   metadata_json::text AS metadata_json, created_at
            FROM ai_trace_spans
            WHERE tenant_id = #{tenantId} AND ticket_id = #{ticketId}
            ORDER BY created_at ASC, id ASC
            """)
    List<AiTraceSpan> findByTenantAndTicket(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId
    );
}
