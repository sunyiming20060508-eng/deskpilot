package com.deskpilot.server.tenant.mapper;

import com.deskpilot.server.tenant.domain.Tenant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TenantMapper {

    @Select("""
            SELECT id, tenant_code, name, industry, description, status, created_at
            FROM sys_tenant
            WHERE status = 'ACTIVE'
            ORDER BY id ASC
            """)
    List<Tenant> findAllActive();

    @Select("""
            SELECT id, tenant_code, name, industry, description, status, created_at
            FROM sys_tenant
            WHERE tenant_code = #{tenantCode} AND status = 'ACTIVE'
            """)
    Tenant findActiveByCode(@Param("tenantCode") String tenantCode);

    @Select("""
            SELECT id, tenant_code, name, industry, description, status, created_at
            FROM sys_tenant
            WHERE id = #{id}
            """)
    Tenant findById(@Param("id") Long id);
}
