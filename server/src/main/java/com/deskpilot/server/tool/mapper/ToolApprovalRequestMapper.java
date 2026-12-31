package com.deskpilot.server.tool.mapper;

import com.deskpilot.server.tool.domain.ToolApprovalRequest;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ToolApprovalRequestMapper {

    String BASE_SELECT = """
            SELECT a.id, a.tenant_id, a.ticket_id,
                   t.ticket_no, t.title AS ticket_title,
                   a.thread_id, a.tool_name,
                   a.args_json::text AS args_json,
                   a.risk_level, a.status, a.idempotency_key, a.requested_by,
                   a.reviewer_id, u.display_name AS reviewer_name,
                   a.review_comment, a.approval_token,
                   a.execution_result_json::text AS execution_result_json,
                   a.reviewed_at, a.executed_at, a.created_at, a.updated_at
            FROM tool_approval_request a
            JOIN tkt_ticket t ON t.id = a.ticket_id
            LEFT JOIN sys_user u ON u.id = a.reviewer_id
            """;

    @Insert("""
            INSERT INTO tool_approval_request (
                tenant_id, ticket_id, thread_id, tool_name, args_json, risk_level,
                status, idempotency_key, requested_by, created_at, updated_at
            ) VALUES (
                #{tenantId}, #{ticketId}, #{threadId}, #{toolName}, CAST(#{argsJson} AS jsonb), #{riskLevel},
                #{status}, #{idempotencyKey}, #{requestedBy}, NOW(), NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ToolApprovalRequest request);

    @Select(BASE_SELECT + " WHERE a.tenant_id = #{tenantId} AND a.id = #{id}")
    ToolApprovalRequest findByTenantAndId(@Param("tenantId") Long tenantId, @Param("id") Long id);

    @Select("""
            SELECT id, tenant_id, ticket_id, thread_id, tool_name,
                   args_json::text AS args_json, risk_level, status,
                   idempotency_key, requested_by, reviewer_id, review_comment,
                   approval_token, execution_result_json::text AS execution_result_json,
                   reviewed_at, executed_at, created_at, updated_at
            FROM tool_approval_request
            WHERE id = #{id} AND tenant_id = #{tenantId}
            FOR UPDATE
            """)
    ToolApprovalRequest findByTenantAndIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    @Select(BASE_SELECT + " WHERE a.tenant_id = #{tenantId} AND a.idempotency_key = #{idempotencyKey} LIMIT 1")
    ToolApprovalRequest findByIdempotencyKey(@Param("tenantId") Long tenantId, @Param("idempotencyKey") String idempotencyKey);

    @Select("""
            <script>
            SELECT a.id, a.tenant_id, a.ticket_id,
                   t.ticket_no, t.title AS ticket_title,
                   a.thread_id, a.tool_name,
                   a.args_json::text AS args_json,
                   a.risk_level, a.status, a.idempotency_key, a.requested_by,
                   a.reviewer_id, u.display_name AS reviewer_name,
                   a.review_comment, a.approval_token,
                   a.execution_result_json::text AS execution_result_json,
                   a.reviewed_at, a.executed_at, a.created_at, a.updated_at
            FROM tool_approval_request a
            JOIN tkt_ticket t ON t.id = a.ticket_id
            LEFT JOIN sys_user u ON u.id = a.reviewer_id
            WHERE a.tenant_id = #{tenantId}
            <if test="status != null and status != ''">
                AND a.status = #{status}
            </if>
            <if test="ticketId != null">
                AND a.ticket_id = #{ticketId}
            </if>
            ORDER BY a.created_at DESC, a.id DESC
            LIMIT 100
            </script>
            """)
    List<ToolApprovalRequest> listByTenant(
            @Param("tenantId") Long tenantId,
            @Param("status") String status,
            @Param("ticketId") Long ticketId
    );

    @Update("""
            UPDATE tool_approval_request
            SET status = 'APPROVED',
                reviewer_id = #{reviewerId},
                review_comment = #{reviewComment},
                approval_token = #{approvalToken},
                reviewed_at = NOW(),
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
              AND status = 'PENDING'
            """)
    int markApproved(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("reviewerId") Long reviewerId,
            @Param("reviewComment") String reviewComment,
            @Param("approvalToken") String approvalToken
    );

    @Update("""
            UPDATE tool_approval_request
            SET status = 'REJECTED',
                reviewer_id = #{reviewerId},
                review_comment = #{reviewComment},
                reviewed_at = NOW(),
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
              AND status = 'PENDING'
            """)
    int markRejected(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("reviewerId") Long reviewerId,
            @Param("reviewComment") String reviewComment
    );

    @Update("""
            UPDATE tool_approval_request
            SET status = 'EXECUTED',
                execution_result_json = CAST(#{executionResultJson} AS jsonb),
                executed_at = NOW(),
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
              AND status = 'APPROVED'
            """)
    int markExecuted(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("executionResultJson") String executionResultJson
    );
}
