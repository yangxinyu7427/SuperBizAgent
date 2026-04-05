package org.example.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;
import org.example.dto.ChatRequestContext;
import org.example.dto.HybridSearchResult;
import org.example.service.HybridSearchService;
import org.example.service.KeywordSearchService;
import org.example.service.VectorSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 检索评测接口。
 * 仅返回召回结果，不触发生成模型回答，便于离线评测 Recall/MRR。
 */
@RestController
@RequestMapping("/api/retrieval")
public class RetrievalEvalController {

    private static final Logger logger = LoggerFactory.getLogger(RetrievalEvalController.class);

    private final HybridSearchService hybridSearchService;
    private final VectorSearchService vectorSearchService;
    private final KeywordSearchService keywordSearchService;
    private final ObjectMapper objectMapper;

    public RetrievalEvalController(HybridSearchService hybridSearchService,
                                   VectorSearchService vectorSearchService,
                                   KeywordSearchService keywordSearchService,
                                   ObjectMapper objectMapper) {
        this.hybridSearchService = hybridSearchService;
        this.vectorSearchService = vectorSearchService;
        this.keywordSearchService = keywordSearchService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/search")
    public ResponseEntity<SearchResponse> search(@RequestBody SearchRequest request) {
        if (request.getQuery() == null || request.getQuery().isBlank()) {
            return ResponseEntity.badRequest().body(SearchResponse.error("query 不能为空"));
        }

        String mode = normalizeMode(request.getMode());
        int topK = request.getTopK() == null || request.getTopK() <= 0 ? 10 : request.getTopK();
        boolean rewrite = request.getRewrite() == null || request.getRewrite();
        ChatRequestContext requestContext = ChatRequestContext.empty();

        logger.info("收到检索评测请求: mode={}, topK={}, rewrite={}, query={}", mode, topK, rewrite, request.getQuery());

        List<HybridSearchResult> results = switch (mode) {
            case "vector" -> mapVectorResults(vectorSearchService.searchSimilarDocuments(request.getQuery(), topK));
            case "keyword" -> keywordSearchService.search(request.getQuery(), topK);
            case "hybrid" -> hybridSearchService.search(request.getQuery(), topK, requestContext, rewrite);
            default -> throw new IllegalArgumentException("不支持的 mode: " + mode);
        };

        SearchResponse response = SearchResponse.success();
        response.setMode(mode);
        response.setTopK(topK);
        response.setRewriteApplied(rewrite && "hybrid".equals(mode));
        response.setQuery(request.getQuery());
        response.setResults(results);
        return ResponseEntity.ok(response);
    }

    private List<HybridSearchResult> mapVectorResults(List<VectorSearchService.SearchResult> vectorResults) {
        return vectorResults.stream().map(result -> {
            HybridSearchResult mapped = new HybridSearchResult();
            mapped.setId(result.getId());
            mapped.setContent(result.getContent());
            mapped.setVectorScore((double) result.getScore());
            mapped.setRetrievalSource("vector");
            Map<String, Object> metadata = parseMetadata(result.getMetadata());
            mapped.setMetadata(metadata);
            mapped.setDocumentName(readString(metadata, "_file_name"));
            mapped.setTitle(readString(metadata, "title"));
            return mapped;
        }).toList();
    }

    private Map<String, Object> parseMetadata(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(metadataJson, new TypeReference<>() {});
        } catch (Exception e) {
            logger.warn("解析 metadata 失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private String readString(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return "hybrid";
        }
        return mode.trim().toLowerCase();
    }

    @Getter
    @Setter
    public static class SearchRequest {
        private String query;
        private Integer topK;
        private String mode;
        private Boolean rewrite;
    }

    @Getter
    @Setter
    public static class SearchResponse {
        private int code;
        private String message;
        private String query;
        private String mode;
        private int topK;
        private boolean rewriteApplied;
        private List<HybridSearchResult> results;

        static SearchResponse success() {
            SearchResponse response = new SearchResponse();
            response.setCode(200);
            response.setMessage("success");
            return response;
        }

        static SearchResponse error(String message) {
            SearchResponse response = new SearchResponse();
            response.setCode(400);
            response.setMessage(message);
            response.setResults(List.of());
            return response;
        }
    }
}
