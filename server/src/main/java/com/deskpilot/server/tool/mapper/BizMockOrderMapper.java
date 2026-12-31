package com.deskpilot.server.tool.mapper;

import com.deskpilot.server.tool.domain.MockOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface BizMockOrderMapper {

    String BASE_COLUMNS = """
            id, tenant_id, order_no, customer_id, product_name, amount_cents, currency,
            status, invoice_no, refund_amount_cents, extra_json::text AS extra_json,
            created_at, updated_at
            """;

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_order
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
              AND order_no = #{orderNo}
            LIMIT 1
            """)
    MockOrder findByTenantCustomerAndOrderNo(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("orderNo") String orderNo
    );

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_order
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit}
            """)
    List<MockOrder> findRecentByTenantAndCustomer(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("limit") int limit
    );

    @Select("SELECT " + BASE_COLUMNS + """
            FROM biz_mock_order
            WHERE tenant_id = #{tenantId}
              AND customer_id = #{customerId}
              AND order_no = #{orderNo}
            FOR UPDATE
            """)
    MockOrder findByTenantCustomerAndOrderNoForUpdate(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("orderNo") String orderNo
    );

    @Update("""
            UPDATE biz_mock_order
            SET refund_amount_cents = refund_amount_cents + #{addAmountCents},
                status = #{nextStatus},
                updated_at = NOW()
            WHERE id = #{id}
              AND tenant_id = #{tenantId}
            """)
    int applyRefund(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("addAmountCents") long addAmountCents,
            @Param("nextStatus") String nextStatus
    );
}
