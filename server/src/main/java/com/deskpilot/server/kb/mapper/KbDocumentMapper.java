package com.deskpilot.server.kb.mapper;

import com.deskpilot.server.kb.domain.KbDocument;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface KbDocumentMapper {

    @Select("""
            <script>
            SELECT id, tenant_id, doc_code, title, category, summary,
                   tags_json::text AS tags_json, status, version, source_type, created_by, created_at, updated_at
            FROM kb_document
            WHERE tenant_id = #{tenantId}
              AND status = 'PUBLISHED'
              <if test="category != null and category != ''">
                AND category = #{category}
              </if>
              <if test="keyword != null and keyword != ''">
                AND (
                  title ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR summary ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR content ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR doc_code ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                )
              </if>
            ORDER BY id ASC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<KbDocument> searchPublished(
            @Param("tenantId") Long tenantId,
            @Param("category") String category,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM kb_document
            WHERE tenant_id = #{tenantId}
              AND status = 'PUBLISHED'
              <if test="category != null and category != ''">
                AND category = #{category}
              </if>
              <if test="keyword != null and keyword != ''">
                AND (
                  title ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR summary ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR content ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR doc_code ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                )
              </if>
            </script>
            """)
    long countPublished(
            @Param("tenantId") Long tenantId,
            @Param("category") String category,
            @Param("keyword") String keyword
    );

    @Select("""
            SELECT id, tenant_id, doc_code, title, category, summary, content,
                   tags_json::text AS tags_json, status, version, source_type, created_by, created_at, updated_at
            FROM kb_document
            WHERE tenant_id = #{tenantId}
              AND id = #{docId}
              AND status = 'PUBLISHED'
            """)
    KbDocument findPublishedById(@Param("tenantId") Long tenantId, @Param("docId") Long docId);

    @Select("""
            SELECT DISTINCT category
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND status = 'PUBLISHED'
            ORDER BY category ASC
            """)
    List<String> listCategories(@Param("tenantId") Long tenantId);

    @Select("""
            <script>
            SELECT id, tenant_id, doc_code, title, category, summary, content,
                   tags_json::text AS tags_json, status, version, source_type, created_by, created_at, updated_at
            FROM kb_document
            WHERE tenant_id = #{tenantId}
              <if test="category != null and category != ''">
                AND category = #{category}
              </if>
              <if test="status != null and status != ''">
                AND status = #{status}
              </if>
              <if test="sourceType != null and sourceType != ''">
                AND source_type = #{sourceType}
              </if>
              <if test="keyword != null and keyword != ''">
                AND (
                  title ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR summary ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR content ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR doc_code ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                )
              </if>
            ORDER BY updated_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<KbDocument> searchAdmin(
            @Param("tenantId") Long tenantId,
            @Param("category") String category,
            @Param("keyword") String keyword,
            @Param("status") String status,
            @Param("sourceType") String sourceType,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM kb_document
            WHERE tenant_id = #{tenantId}
              <if test="category != null and category != ''">
                AND category = #{category}
              </if>
              <if test="status != null and status != ''">
                AND status = #{status}
              </if>
              <if test="sourceType != null and sourceType != ''">
                AND source_type = #{sourceType}
              </if>
              <if test="keyword != null and keyword != ''">
                AND (
                  title ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR summary ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR content ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                  OR doc_code ILIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                )
              </if>
            </script>
            """)
    long countAdmin(
            @Param("tenantId") Long tenantId,
            @Param("category") String category,
            @Param("keyword") String keyword,
            @Param("status") String status,
            @Param("sourceType") String sourceType
    );

    @Select("""
            SELECT id, tenant_id, doc_code, title, category, summary, content,
                   tags_json::text AS tags_json, status, version, source_type, created_by, created_at, updated_at
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND id = #{docId}
            """)
    KbDocument findByTenantAndId(@Param("tenantId") Long tenantId, @Param("docId") Long docId);

    @Select("SELECT nextval('kb_doc_code_seq')")
    long nextDocCodeSeq();

    @Select("""
            SELECT COUNT(*)
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND doc_code = #{docCode}
            """)
    int countByTenantAndDocCode(@Param("tenantId") Long tenantId, @Param("docCode") String docCode);

    @Select("""
            SELECT COUNT(*)
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND doc_code LIKE CONCAT(#{prefix}, '%')
            """)
    int countByTenantAndDocCodePrefix(@Param("tenantId") Long tenantId, @Param("prefix") String prefix);

    @Insert("""
            INSERT INTO kb_document (
                tenant_id, doc_code, title, category, summary, content,
                tags_json, status, version, source_type, created_by, created_at, updated_at
            ) VALUES (
                #{tenantId}, #{docCode}, #{title}, #{category}, #{summary}, #{content},
                CAST(#{tagsJson} AS jsonb), #{status}, #{version}, #{sourceType}, #{createdBy}, NOW(), NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(KbDocument doc);

    @Update("""
            UPDATE kb_document
            SET title = #{title},
                category = #{category},
                summary = #{summary},
                content = #{content},
                tags_json = CAST(#{tagsJson} AS jsonb),
                version = version + 1,
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{id}
            """)
    int updateContent(KbDocument doc);

    @Update("""
            UPDATE kb_document
            SET status = #{status},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{docId}
            """)
    int updateStatus(
            @Param("tenantId") Long tenantId,
            @Param("docId") Long docId,
            @Param("status") String status
    );
}
