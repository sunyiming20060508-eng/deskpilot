package com.deskpilot.server.tool.mapper;

import com.deskpilot.server.tool.domain.MockApiQuota;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface BizMockApiQuotaMapper {

    String BASE_COLUMNS = """
            id, tenant_id, customer_id, app_id, plan_tier, daily_limit, daily_used,
            qps_limit, api_key_masked, key_version, status, updated_at
            """;

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_api_quota
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
              AND app_id = #{appId}
            LIMIT 1
            """)
    MockApiQuota findByTenantCustomerAndAppId(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("appId") String appId
    );

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_api_quota
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
            ORDER BY id ASC
            """)
    List<MockApiQuota> findAllByTenantAndCustomer(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId
    );

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_api_quota
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
              AND app_id = #{appId}
            FOR UPDATE
            """)
    MockApiQuota findByTenantCustomerAndAppIdForUpdate(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("appId") String appId
    );

    @Update("""
            UPDATE biz_mock_api_quota
            SET key_version = key_version + 1,
                api_key_masked = #{newMaskedKey},
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
            """)
    int resetApiKey(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("newMaskedKey") String newMaskedKey
    );

    @Update("""
            UPDATE biz_mock_api_quota
            SET daily_limit = daily_limit + #{addDailyLimit},
                qps_limit = qps_limit + #{addQpsLimit},
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
            """)
    int upgradeQuota(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("addDailyLimit") int addDailyLimit,
            @Param("addQpsLimit") int addQpsLimit
    );
}
