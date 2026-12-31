package com.deskpilot.server.ticket.mapper;

import com.deskpilot.server.ticket.domain.TicketEventLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TicketEventLogMapper {

    @Insert("""
            INSERT INTO tkt_event_log (
                tenant_id, ticket_id, event_type, actor_type, actor_id, payload_json, created_at
            ) VALUES (
                #{tenantId}, #{ticketId}, #{eventType}, #{actorType}, #{actorId},
                CAST(#{payloadJson} AS jsonb), NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketEventLog log);

    @Select("""
            SELECT e.id, e.tenant_id, e.ticket_id, e.event_type, e.actor_type, e.actor_id,
                   COALESCE(u.display_name, e.actor_type) AS actor_name,
                   e.payload_json::text AS payload_json,
                   e.created_at
            FROM tkt_event_log e
            LEFT JOIN sys_user u ON u.id = e.actor_id
            WHERE e.tenant_id = #{tenantId}
              AND e.ticket_id = #{ticketId}
            ORDER BY e.created_at DESC, e.id DESC
            LIMIT #{limit}
            """)
    List<TicketEventLog> findByTicket(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("limit") int limit
    );
}
