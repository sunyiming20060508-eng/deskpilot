package com.deskpilot.server.kb.controller;

import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.kb.domain.KbFaqDraft;
import com.deskpilot.server.kb.service.AdminKbService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/kb")
public class AdminKbController {

    private final AdminKbService adminKbService;

    public AdminKbController(AdminKbService adminKbService) {
        this.adminKbService = adminKbService;
    }

    @GetMapping("/documents")
    public ApiResponse<AdminKbService.AdminKbDocPage> listDocuments(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sourceType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(adminKbService.listDocuments(category, keyword, status, sourceType, page, size));
    }

    @PostMapping("/documents")
    public ApiResponse<AdminKbService.KbDocMutationResult> createDocument(
            @Valid @RequestBody CreateKbDocRequest body
    ) {
        return ApiResponse.ok(adminKbService.createDocument(
                body.docCode(),
                body.title(),
                body.category(),
                body.summary(),
                body.content(),
                body.tags(),
                body.status()
        ));
    }

    @PutMapping("/documents/{id}")
    public ApiResponse<AdminKbService.KbDocMutationResult> updateDocument(
            @PathVariable Long id,
            @Valid @RequestBody UpdateKbDocRequest body
    ) {
        return ApiResponse.ok(adminKbService.updateDocument(
                id,
                body.title(),
                body.category(),
                body.summary(),
                body.content(),
                body.tags()
        ));
    }

    @PatchMapping("/documents/{id}/status")
    public ApiResponse<AdminKbService.KbDocMutationResult> updateDocumentStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateDocStatusRequest body
    ) {
        return ApiResponse.ok(adminKbService.updateDocumentStatus(id, body.status()));
    }

    @PostMapping("/sync")
    public ApiResponse<AiEngineInternalClient.KbSyncResult> syncTenantKb() {
        return ApiResponse.ok(adminKbService.syncTenantKb());
    }

    @GetMapping("/faq-drafts")
    public ApiResponse<List<KbFaqDraft>> listFaqDrafts(
            @RequestParam(required = false) String status
    ) {
        return ApiResponse.ok(adminKbService.listFaqDrafts(status));
    }

    @PostMapping("/faq-drafts/{id}/approve")
    public ApiResponse<AdminKbService.ApproveFaqDraftResult> approveFaqDraft(
            @PathVariable Long id,
            @RequestBody(required = false) ApproveFaqDraftRequest body
    ) {
        return ApiResponse.ok(adminKbService.approveFaqDraft(
                id,
                body == null ? null : body.title(),
                body == null ? null : body.category(),
                body == null ? null : body.answer()
        ));
    }

    @PostMapping("/faq-drafts/{id}/reject")
    public ApiResponse<KbFaqDraft> rejectFaqDraft(@PathVariable Long id) {
        return ApiResponse.ok(adminKbService.rejectFaqDraft(id));
    }

    public record CreateKbDocRequest(
            @Size(max = 64, message = "文档编码不能超过 64 字符") String docCode,
            @NotBlank(message = "标题不能为空") @Size(max = 200, message = "标题不能超过 200 字符") String title,
            @NotBlank(message = "分类不能为空") @Size(max = 64, message = "分类不能超过 64 字符") String category,
            @Size(max = 500, message = "摘要不能超过 500 字符") String summary,
            @NotBlank(message = "正文不能为空") @Size(max = 20000, message = "正文不能超过 20000 字符") String content,
            List<String> tags,
            @Size(max = 32, message = "状态长度非法") String status
    ) {
    }

    public record UpdateKbDocRequest(
            @NotBlank(message = "标题不能为空") @Size(max = 200, message = "标题不能超过 200 字符") String title,
            @NotBlank(message = "分类不能为空") @Size(max = 64, message = "分类不能超过 64 字符") String category,
            @Size(max = 500, message = "摘要不能超过 500 字符") String summary,
            @NotBlank(message = "正文不能为空") @Size(max = 20000, message = "正文不能超过 20000 字符") String content,
            List<String> tags
    ) {
    }

    public record UpdateDocStatusRequest(
            @NotBlank(message = "状态不能为空") @Size(max = 32, message = "状态长度非法") String status
    ) {
    }

    public record ApproveFaqDraftRequest(
            @Size(max = 200, message = "标题不能超过 200 字符") String title,
            @Size(max = 64, message = "分类不能超过 64 字符") String category,
            @Size(max = 20000, message = "解答正文不能超过 20000 字符") String answer
    ) {
    }
}
