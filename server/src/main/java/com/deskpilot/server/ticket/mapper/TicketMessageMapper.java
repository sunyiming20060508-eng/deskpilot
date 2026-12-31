package com.deskpilot.server.ticket.mapper;

import com.deskpilot.server.ticket.domain.TicketMessage;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TicketMessageMapper {

    @Select("SELECT COALESCE(MAX(msg_seq), 0) FROM tkt_message WHERE ticket_id = #{ticketId}")
    long findMaxMsgSeq(@Param("ticketId") Long ticketId);

    @Insert("""
            INSERT INTO tkt_message (
                tenant_id, ticket_id, msg_seq, sender_type, sender_id,
                visibility, content, citations_json, metadata_json, created_at
            ) VALUES (
                #{tenantId}, #{ticketId}, #{msgSeq}, #{senderType}, #{senderId},
                #{visibility}, #{content},
                CAST(#{citationsJson} AS jsonb),
                CAST(#{metadataJson} AS jsonb),
                NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketMessage message);

    @Select("""
            SELECT COUNT(*)
            FROM tkt_message
            WHERE tenant_id = #{tenantId}
              AND ticket_id = #{ticketId}
              AND visibility = 'PUBLIC'
              AND metadata_json->>'approvalRequestId' = #{approvalRequestId}
              AND metadata_json->>'approvalDecision' = #{approvalDecision}
            """)
    int countApprovalDecisionMessage(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("approvalRequestId") String approvalRequestId,
            @Param("approvalDecision") String approvalDecision
    );

    @Select("""
            SELECT m.id, m.tenant_id, m.ticket_id, m.msg_seq, m.sender_type, m.sender_id,
                   COALESCE(u.display_name, m.sender_type) AS sender_name,
                   m.visibility, m.content,
                   m.citations_json::text AS citations_json,
                   m.metadata_json::text AS metadata_json,
                   m.created_at
            FROM tkt_message m
            LEFT JOIN sys_user u ON u.id = m.sender_id
            WHERE m.tenant_id = #{tenantId}
              AND m.ticket_id = #{ticketId}
              AND m.visibility = 'PUBLIC'
              AND m.msg_seq > #{afterSeq}
            ORDER BY m.msg_seq ASC
            """)
    List<TicketMessage> findPublicAfterSeq(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("afterSeq") long afterSeq
    );

    @Select("""
            SELECT m.id, m.tenant_id, m.ticket_id, m.msg_seq, m.sender_type, m.sender_id,
                   COALESCE(u.display_name, m.sender_type) AS sender_name,
                   m.visibility, m.content,
                   m.citations_json::text AS citations_json,
                   m.metadata_json::text AS metadata_json,
                   m.created_at
            FROM tkt_message m
            LEFT JOIN sys_user u ON u.id = m.sender_id
            WHERE m.tenant_id = #{tenantId}
              AND m.ticket_id = #{ticketId}
              AND m.visibility = 'PUBLIC'
              ORDER BY m.msg_seq DESC
            LIMIT #{limit}
            """)
    List<TicketMessage> findRecentPublicMessages(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("limit") int limit
    );

    @Select("""
            SELECT m.id, m.tenant_id, m.ticket_id, m.msg_seq, m.sender_type, m.sender_id,
                   COALESCE(u.display_name, m.sender_type) AS sender_name,
                   m.visibility, m.content,
                   m.citations_json::text AS citations_json,
                   m.metadata_json::text AS metadata_json,
                   m.created_at
            FROM tkt_message m
            LEFT JOIN sys_user u ON u.id = m.sender_id
            WHERE m.tenant_id = #{tenantId}
              AND m.ticket_id = #{ticketId}
              AND m.msg_seq > #{afterSeq}
            ORDER BY m.msg_seq ASC
            """)
    List<TicketMessage> findAllAfterSeq(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("afterSeq") long afterSeq
    );

    @Select("""
            SELECT m.id, m.tenant_id, m.ticket_id, m.msg_seq, m.sender_type, m.sender_id,
                   COALESCE(u.display_name, m.sender_type) AS sender_name,
                   m.visibility, m.content,
                   m.citations_json::text AS citations_json,
                   m.metadata_json::text AS metadata_json,
                   m.created_at
            FROM tkt_message m
            LEFT JOIN sys_user u ON u.id = m.sender_id
            WHERE m.id = #{id}
            """)
    TicketMessage findById(@Param("id") Long id);
}
