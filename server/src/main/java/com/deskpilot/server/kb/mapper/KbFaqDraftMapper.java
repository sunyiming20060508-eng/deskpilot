package com.deskpilot.server.kb.mapper;

import com.deskpilot.server.kb.domain.KbFaqDraft;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;

@Mapper
public interface KbFaqDraftMapper {

    @Select("""
            <script>
            SELECT d.id, d.tenant_id, d.source_ticket_id,
                   t.ticket_no AS source_ticket_no,
                   d.title, d.category, d.question, d.answer,
                   d.similarity_score, d.status,
                   d.reviewer_id, r.display_name AS reviewer_name,
                   d.published_doc_id, k.doc_code AS published_doc_code,
                   d.created_at, d.updated_at
            FROM kb_faq_draft d
            LEFT JOIN tkt_ticket t ON t.id = d.source_ticket_id
            LEFT JOIN sys_user r ON r.id = d.reviewer_id
            LEFT JOIN kb_document k ON k.id = d.published_doc_id
            WHERE d.tenant_id = #{tenantId}
              <if test="status != null and status != ''">
                AND d.status = #{status}
              </if>
            ORDER BY d.created_at DESC, d.id DESC
            </script>
            """)
    List<KbFaqDraft> findByTenant(
            @Param("tenantId") Long tenantId,
            @Param("status") String status
    );

    @Select("""
            SELECT d.id, d.tenant_id, d.source_ticket_id,
                   t.ticket_no AS source_ticket_no,
                   d.title, d.category, d.question, d.answer,
                   d.similarity_score, d.status,
                   d.reviewer_id, r.display_name AS reviewer_name,
                   d.published_doc_id, k.doc_code AS published_doc_code,
                   d.created_at, d.updated_at
            FROM kb_faq_draft d
            LEFT JOIN tkt_ticket t ON t.id = d.source_ticket_id
            LEFT JOIN sys_user r ON r.id = d.reviewer_id
            LEFT JOIN kb_document k ON k.id = d.published_doc_id
            WHERE d.tenant_id = #{tenantId} AND d.id = #{draftId}
            """)
    KbFaqDraft findByTenantAndId(@Param("tenantId") Long tenantId, @Param("draftId") Long draftId);

    @Select("""
            SELECT id
            FROM kb_faq_draft
            WHERE tenant_id = #{tenantId} AND id = #{draftId}
            FOR UPDATE
            """)
    Long lockByTenantAndId(@Param("tenantId") Long tenantId, @Param("draftId") Long draftId);

    @Select("""
            SELECT id, tenant_id, source_ticket_id, title, category, question, answer,
                   similarity_score, status, reviewer_id, published_doc_id, created_at, updated_at
            FROM kb_faq_draft
            WHERE tenant_id = #{tenantId} AND source_ticket_id = #{sourceTicketId}
            LIMIT 1
            """)
    KbFaqDraft findByTenantAndSourceTicket(
            @Param("tenantId") Long tenantId,
            @Param("sourceTicketId") Long sourceTicketId
    );

    @Insert("""
            INSERT INTO kb_faq_draft (
                tenant_id, source_ticket_id, title, category, question, answer,
                similarity_score, status, created_at, updated_at
            ) VALUES (
                #{tenantId}, #{sourceTicketId}, #{title}, #{category}, #{question}, #{answer},
                #{similarityScore}, #{status}, NOW(), NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(KbFaqDraft draft);

    @Update("""
            UPDATE kb_faq_draft
            SET title = #{title},
                category = #{category},
                question = #{question},
                answer = #{answer},
                similarity_score = #{similarityScore},
                status = #{status},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{id}
            """)
    int updateFromCallback(
            @Param("tenantId") Long tenantId,
            @Param("id") Long id,
            @Param("title") String title,
            @Param("category") String category,
            @Param("question") String question,
            @Param("answer") String answer,
            @Param("similarityScore") BigDecimal similarityScore,
            @Param("status") String status
    );

    @Update("""
            UPDATE kb_faq_draft
            SET title = #{title},
                category = #{category},
                answer = #{answer},
                status = 'APPROVED',
                reviewer_id = #{reviewerId},
                published_doc_id = #{publishedDocId},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{draftId}
            """)
    int markApproved(
            @Param("tenantId") Long tenantId,
            @Param("draftId") Long draftId,
            @Param("title") String title,
            @Param("category") String category,
            @Param("answer") String answer,
            @Param("reviewerId") Long reviewerId,
            @Param("publishedDocId") Long publishedDocId
    );

    @Update("""
            UPDATE kb_faq_draft
            SET status = 'REJECTED',
                reviewer_id = #{reviewerId},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{draftId}
            """)
    int markRejected(
            @Param("tenantId") Long tenantId,
            @Param("draftId") Long draftId,
            @Param("reviewerId") Long reviewerId
    );
}
