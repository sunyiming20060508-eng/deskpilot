package com.deskpilot.server.tenant.mapper;

import com.deskpilot.server.tenant.domain.UserAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface UserMapper {

    @Select("""
            SELECT u.role FROM sys_user u
            JOIN sys_tenant t ON t.id = u.tenant_id AND t.status = 'ACTIVE'
            WHERE u.tenant_id = #{tenantId} AND u.id = #{userId}
              AND u.active AND u.session_version = #{sessionVersion}
            """)
    String findSessionRole(@Param("tenantId") Long tenantId, @Param("userId") Long userId,
                           @Param("sessionVersion") long sessionVersion);

    @Select("""
            SELECT id, tenant_id, username, email, display_name, password_hash, role, session_version,
                   agent_status, max_concurrent_tickets, active, created_at
            FROM sys_user
            WHERE tenant_id = #{tenantId}
              AND (username = #{identifier} OR email = #{identifier})
              AND active = TRUE
            LIMIT 1
            """)
    UserAccount findActiveByTenantAndIdentifier(
            @Param("tenantId") Long tenantId,
            @Param("identifier") String identifier
    );

    @Select("""
            SELECT id, tenant_id, username, email, display_name, password_hash, role,
                   agent_status, max_concurrent_tickets, active, created_at
            FROM sys_user
            WHERE tenant_id = #{tenantId} AND id = #{userId}
            """)
    UserAccount findByTenantAndId(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Select("""
            SELECT id, tenant_id, username, email, display_name, role,
                   effective_agent_status(agent_status, agent_seen_at) AS agent_status,
                   max_concurrent_tickets, active, created_at
            FROM sys_user
            WHERE tenant_id = #{tenantId} AND role IN ('AGENT', 'SUPERVISOR', 'ADMIN')
            ORDER BY role DESC, id ASC
            """)
    List<UserAccount> findStaffByTenant(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT effective_agent_status(agent_status, agent_seen_at)
            FROM sys_user WHERE tenant_id = #{tenantId} AND id = #{userId} AND active
            FOR UPDATE
            """)
    String lockPresence(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Select(value = """
            UPDATE sys_user SET agent_seen_at = statement_timestamp()
            WHERE tenant_id = #{tenantId} AND id = #{userId} AND active
            RETURNING agent_status
            """, affectData = true)
    String renewPresence(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Update("""
            UPDATE sys_user
            SET agent_status = #{agentStatus}, agent_seen_at = statement_timestamp(), updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{userId}
            """)
    int updateAgentStatus(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId,
            @Param("agentStatus") String agentStatus
    );
}
