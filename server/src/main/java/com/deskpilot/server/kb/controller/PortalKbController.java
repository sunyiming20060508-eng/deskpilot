package com.deskpilot.server.kb.controller;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.kb.domain.KbDocument;
import com.deskpilot.server.kb.service.KbService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portal/kb")
public class PortalKbController {

    private final KbService kbService;

    public PortalKbController(KbService kbService) {
        this.kbService = kbService;
    }

    @GetMapping("/articles")
    public ApiResponse<KbService.KbArticlePageResponse> listArticles(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(kbService.listPublishedArticles(category, keyword, page, size));
    }

    @GetMapping("/articles/{id}")
    public ApiResponse<KbDocument> getArticle(@PathVariable Long id) {
        return ApiResponse.ok(kbService.getPublishedArticle(id));
    }
}
