package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.ChatRequestContext;
import org.example.dto.HybridSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合检索服务
 * 融合 Milvus 语义检索与 PostgreSQL 关键词检索。
 */
@Service
public class HybridSearchService {

    private static final Logger logger = LoggerFactory.getLogger(HybridSearchService.class);

    private final VectorSearchService vectorSearchService;
    private final KeywordSearchService keywordSearchService;
    private final ObjectMapper objectMapper;
    private final QueryRewriteService queryRewriteService;

    @Value("${rag.hybrid.vector-top-k:10}")
    private int vectorTopK;

    @Value("${rag.hybrid.keyword-top-k:10}")
    private int keywordTopK;

    @Value("${rag.hybrid.rrf-k:60}")
    private int rrfK;

    public HybridSearchService(VectorSearchService vectorSearchService,
                               KeywordSearchService keywordSearchService,
                               ObjectMapper objectMapper,
                               QueryRewriteService queryRewriteService) {
        this.vectorSearchService = vectorSearchService;
        this.keywordSearchService = keywordSearchService;
        this.objectMapper = objectMapper;
        this.queryRewriteService = queryRewriteService;
    }

    public List<HybridSearchResult> search(String query, int finalTopK) {
        return search(query, finalTopK, ChatRequestContext.empty());
    }

    public List<HybridSearchResult> search(String query,
                                           int finalTopK,
                                           ChatRequestContext requestContext) {
        String rewrittenQuery = queryRewriteService.rewriteForSearch(query, requestContext);
        List<VectorSearchService.SearchResult> vectorResults =
                vectorSearchService.searchSimilarDocuments(rewrittenQuery, Math.max(finalTopK, vectorTopK));
        List<HybridSearchResult> keywordResults =
                keywordSearchService.search(rewrittenQuery, Math.max(finalTopK, keywordTopK));

        Map<String, HybridSearchResult> merged = new LinkedHashMap<>();

        for (int i = 0; i < vectorResults.size(); i++) {
            VectorSearchService.SearchResult vectorResult = vectorResults.get(i);
            HybridSearchResult mergedResult = merged.computeIfAbsent(vectorResult.getId(), id -> convertVectorResult(vectorResult));
            mergedResult.setVectorScore((double) vectorResult.getScore());
            mergedResult.setFusedScore(defaultScore(mergedResult.getFusedScore()) + rrfScore(i + 1));
            mergedResult.setRetrievalSource(updateRetrievalSource(mergedResult.getRetrievalSource(), "vector"));
        }

        for (int i = 0; i < keywordResults.size(); i++) {
            HybridSearchResult keywordResult = keywordResults.get(i);
            HybridSearchResult mergedResult = merged.computeIfAbsent(keywordResult.getId(), id -> keywordResult);
            mergedResult.setKeywordScore(keywordResult.getKeywordScore());
            mergedResult.setFusedScore(defaultScore(mergedResult.getFusedScore()) + rrfScore(i + 1));
            mergedResult.setRetrievalSource(updateRetrievalSource(mergedResult.getRetrievalSource(), "keyword"));

            if (mergedResult.getDocumentName() == null) {
                mergedResult.setDocumentName(keywordResult.getDocumentName());
            }
            if (mergedResult.getTitle() == null) {
                mergedResult.setTitle(keywordResult.getTitle());
            }
            if (mergedResult.getContent() == null) {
                mergedResult.setContent(keywordResult.getContent());
            }
            if (mergedResult.getMetadata() == null || mergedResult.getMetadata().isEmpty()) {
                mergedResult.setMetadata(keywordResult.getMetadata());
            }
        }

        List<HybridSearchResult> fusedResults = new ArrayList<>(merged.values());
        fusedResults.sort((left, right) -> Double.compare(defaultScore(right.getFusedScore()), defaultScore(left.getFusedScore())));

        if (fusedResults.size() > finalTopK) {
            fusedResults = new ArrayList<>(fusedResults.subList(0, finalTopK));
        }

        logger.info("混合检索完成: query={}, vectorCount={}, keywordCount={}, finalCount={}",
                rewrittenQuery, vectorResults.size(), keywordResults.size(), fusedResults.size());
        return fusedResults;
    }

    private HybridSearchResult convertVectorResult(VectorSearchService.SearchResult vectorResult) {
        HybridSearchResult result = new HybridSearchResult();
        result.setId(vectorResult.getId());
        result.setContent(vectorResult.getContent());
        result.setVectorScore((double) vectorResult.getScore());
        result.setFusedScore(0.0);
        result.setRetrievalSource("vector");

        Map<String, Object> metadata = parseMetadata(vectorResult.getMetadata());
        result.setMetadata(metadata);
        result.setDocumentName(readString(metadata, "_file_name"));
        result.setTitle(readString(metadata, "title"));
        return result;
    }

    private Map<String, Object> parseMetadata(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return Map.of();
        }

        try {
            return objectMapper.readValue(metadataJson, new TypeReference<>() {});
        } catch (Exception e) {
            logger.warn("解析 Milvus metadata 失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private String readString(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private double rrfScore(int rank) {
        return 1.0 / (rrfK + rank);
    }

    private double defaultScore(Double score) {
        return score == null ? 0.0 : score;
    }

    private String updateRetrievalSource(String current, String next) {
        if (current == null || current.isBlank()) {
            return next;
        }
        if (current.equals(next) || "hybrid".equals(current)) {
            return current;
        }
        return "hybrid";
    }
}
