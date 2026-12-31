package com.deskpilot.server.common.idempotency;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface IdempotencyKeyMapper {

    @Select("""
            SELECT request_hash, target_id
            FROM sys_idempotency_key
            WHERE tenant_id = #{tenantId}
              AND user_id = #{userId}
              AND operation = #{operation}
              AND client_request_id = #{clientRequestId}
            LIMIT 1
            """)
    IdempotencyRecord findOne(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId,
            @Param("operation") String operation,
            @Param("clientRequestId") String clientRequestId
    );

    @Insert("""
            INSERT INTO sys_idempotency_key (
                tenant_id, user_id, operation, client_request_id, request_hash, target_id, created_at
            ) VALUES (
                #{tenantId}, #{userId}, #{operation}, #{clientRequestId}, #{requestHash}, #{targetId}, NOW()
            )
            """)
    int insert(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId,
            @Param("operation") String operation,
            @Param("clientRequestId") String clientRequestId,
            @Param("requestHash") String requestHash,
            @Param("targetId") Long targetId
    );

    record IdempotencyRecord(String requestHash, Long targetId) {
    }
}
