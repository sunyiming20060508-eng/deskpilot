package com.deskpilot.server.outbox.mapper;

import com.deskpilot.server.outbox.domain.OutboxEvent;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.OffsetDateTime;
import java.util.List;

@Mapper
public interface OutboxEventMapper {

    @Insert("""
            INSERT INTO outbox_event (
                event_id, tenant_id, aggregate_type, aggregate_id, event_type,
                payload_json, status, retry_count, created_at
            ) VALUES (
                #{eventId}, #{tenantId}, #{aggregateType}, #{aggregateId}, #{eventType},
                CAST(#{payloadJson} AS jsonb), 'PENDING', 0, NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(OutboxEvent event);

    @Select("""
            SELECT id, event_id, tenant_id, aggregate_type, aggregate_id, event_type,
                   payload_json::text AS payload_json, status, retry_count, next_retry_at,
                   published_at, stream_message_id, last_error, created_at
            FROM outbox_event
            WHERE status = 'PENDING'
              AND (next_retry_at IS NULL OR next_retry_at <= NOW())
            ORDER BY id ASC
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<OutboxEvent> lockPendingBatch(@Param("limit") int limit);

    @Update("""
            UPDATE outbox_event
            SET status = 'PUBLISHED',
                published_at = NOW(),
                stream_message_id = #{streamMessageId},
                last_error = NULL
            WHERE id = #{id}
            """)
    int markPublished(@Param("id") Long id, @Param("streamMessageId") String streamMessageId);

    @Update("""
            UPDATE outbox_event
            SET status = #{status},
                retry_count = #{retryCount},
                next_retry_at = #{nextRetryAt},
                last_error = #{lastError}
            WHERE id = #{id}
            """)
    int markRetryOrFailed(
            @Param("id") Long id,
            @Param("status") String status,
            @Param("retryCount") int retryCount,
            @Param("nextRetryAt") OffsetDateTime nextRetryAt,
            @Param("lastError") String lastError
    );

    @Select("""
            SELECT id, event_id, tenant_id, aggregate_type, aggregate_id, event_type,
                   payload_json::text AS payload_json, status, retry_count, next_retry_at,
                   published_at, stream_message_id, last_error, created_at
            FROM outbox_event
            WHERE event_id = #{eventId}
            """)
    OutboxEvent findByEventId(@Param("eventId") String eventId);

    @Select("""
            <script>
            SELECT id, event_id, tenant_id, aggregate_type, aggregate_id, event_type,
                   payload_json::text AS payload_json, status, retry_count, next_retry_at,
                   published_at, stream_message_id, last_error, created_at
            FROM outbox_event
            WHERE 1 = 1
            <if test="eventIds != null and !eventIds.isEmpty()">
              AND event_id IN
              <foreach item="eid" collection="eventIds" open="(" separator="," close=")">
                #{eid}
              </foreach>
            </if>
            <if test="fromTime != null">
              AND created_at &gt;= #{fromTime}
            </if>
            <if test="toTime != null">
              AND created_at &lt;= #{toTime}
            </if>
            ORDER BY id ASC
            LIMIT #{limit}
            </script>
            """)
    List<OutboxEvent> findForReplay(
            @Param("eventIds") List<String> eventIds,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime,
            @Param("limit") int limit
    );

    @Delete("""
            DELETE FROM outbox_event
            WHERE status = 'PUBLISHED'
              AND published_at < NOW() - (#{retentionDays} * INTERVAL '1 day')
            """)
    int deletePublishedOlderThanDays(@Param("retentionDays") int retentionDays);

    @Delete("""
            DELETE FROM outbox_event
            WHERE status = 'PUBLISHED'
              AND published_at < NOW() - INTERVAL '7 days'
            """)
    int deletePublishedOlderThan7Days();

    @Delete("""
            DELETE FROM ai_trace_spans
            WHERE created_at < NOW() - INTERVAL '30 days'
            """)
    int deleteTraceSpansOlderThan30Days();
    @Select("SELECT to_regclass('public.checkpoints') IS NOT NULL AND to_regclass('public.checkpoint_writes') IS NOT NULL AND to_regclass('public.checkpoint_blobs') IS NOT NULL")
    boolean checkpointTablesExist();

    @Delete("""
            WITH expired AS (
                SELECT thread_id FROM tool_approval_request
                GROUP BY thread_id
                HAVING BOOL_AND(status IN ('EXECUTED', 'REJECTED', 'FAILED'))
                   AND MAX(updated_at) < NOW() - INTERVAL '30 days'
            ), del_w AS (
                DELETE FROM checkpoint_writes w USING expired e WHERE w.thread_id = e.thread_id
            ), del_b AS (
                DELETE FROM checkpoint_blobs b USING expired e WHERE b.thread_id = e.thread_id
            )
            DELETE FROM checkpoints c USING expired e WHERE c.thread_id = e.thread_id
            """)
    int deleteExpiredCheckpoints();
}
