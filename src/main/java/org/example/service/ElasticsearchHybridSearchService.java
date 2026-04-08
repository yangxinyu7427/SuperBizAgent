package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ElasticsearchProperties;
import org.example.dto.HybridSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;

/**
 * Elasticsearch 混合检索服务。
 * 通过 ES 词法检索 + ES KNN 检索，再在应用层使用 RRF 融合结果。
 */
@Service
public class ElasticsearchHybridSearchService {

    private static final Logger logger = LoggerFactory.getLogger(ElasticsearchHybridSearchService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties elasticsearchProperties;
    private final KnowledgeChunkStoreService knowledgeChunkStoreService;
    private final VectorEmbeddingService vectorEmbeddingService;

    @Value("${rag.hybrid.rrf-k:60}")
    private int rrfK;

    @Value("${rag.hybrid.vector-weight:1.0}")
    private double vectorWeight;

    @Value("${rag.hybrid.keyword-weight:0.2}")
    private double keywordWeight;

    public ElasticsearchHybridSearchService(RestClient.Builder restClientBuilder,
                                            ObjectMapper objectMapper,
                                            ElasticsearchProperties elasticsearchProperties,
                                            KnowledgeChunkStoreService knowledgeChunkStoreService,
                                            VectorEmbeddingService vectorEmbeddingService) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.objectMapper = objectMapper;
        this.elasticsearchProperties = elasticsearchProperties;
        this.knowledgeChunkStoreService = knowledgeChunkStoreService;
        this.vectorEmbeddingService = vectorEmbeddingService;
    }

    public List<HybridSearchResult> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        String normalizedQuery = query.trim();
        List<Float> queryVector = vectorEmbeddingService.generateQueryVector(normalizedQuery);
        return searchWithClientSideRrf(normalizedQuery, queryVector, limit);
    }

    private Map<String, Object> buildLexicalQuery(String normalizedQuery) {
        List<Object> shouldClauses = new ArrayList<>();
        shouldClauses.add(Map.of(
                "multi_match", Map.of(
                        "query", normalizedQuery,
                        "fields", List.of("title^4.0", "document_name^3.0", "content^1.0"),
                        "type", "best_fields",
                        "operator", "or",
                        "minimum_should_match", "60%"
                )
        ));
        shouldClauses.add(Map.of(
                "multi_match", Map.of(
                        "query", normalizedQuery,
                        "fields", List.of("title^6.0", "document_name^4.0", "content^2.0"),
                        "type", "phrase",
                        "slop", 1,
                        "boost", 2.0
                )
        ));

        return Map.of(
                "bool", Map.of(
                        "should", shouldClauses,
                        "minimum_should_match", 1
                )
        );
    }

    private List<HybridSearchResult> searchWithClientSideRrf(String normalizedQuery, List<Float> queryVector, int limit) {
        int rankWindowSize = Math.max(limit * 4, 20);
        List<HybridSearchResult> lexicalResults = executeStandardSearch(normalizedQuery, rankWindowSize);
        List<HybridSearchResult> knnResults = executeKnnSearch(queryVector, rankWindowSize);

        Map<String, HybridSearchResult> merged = new LinkedHashMap<>();
        for (int i = 0; i < lexicalResults.size(); i++) {
            HybridSearchResult lexicalResult = lexicalResults.get(i);
            HybridSearchResult mergedResult = merged.computeIfAbsent(lexicalResult.getId(), id -> lexicalResult);
            mergedResult.setKeywordScore(lexicalResult.getKeywordScore());
            mergedResult.setFusedScore(defaultScore(mergedResult.getFusedScore()) + weightedRrfScore(i + 1, keywordWeight));
            mergedResult.setRetrievalSource(updateRetrievalSource(mergedResult.getRetrievalSource(), "keyword"));
        }

        for (int i = 0; i < knnResults.size(); i++) {
            HybridSearchResult knnResult = knnResults.get(i);
            HybridSearchResult mergedResult = merged.computeIfAbsent(knnResult.getId(), id -> knnResult);
            mergedResult.setVectorScore(knnResult.getVectorScore());
            mergedResult.setFusedScore(defaultScore(mergedResult.getFusedScore()) + weightedRrfScore(i + 1, vectorWeight));
            mergedResult.setRetrievalSource(updateRetrievalSource(mergedResult.getRetrievalSource(), "vector"));
            if (mergedResult.getDocumentName() == null) {
                mergedResult.setDocumentName(knnResult.getDocumentName());
            }
            if (mergedResult.getTitle() == null) {
                mergedResult.setTitle(knnResult.getTitle());
            }
            if (mergedResult.getContent() == null) {
                mergedResult.setContent(knnResult.getContent());
            }
            if (mergedResult.getMetadata() == null || mergedResult.getMetadata().isEmpty()) {
                mergedResult.setMetadata(knnResult.getMetadata());
            }
        }

        List<HybridSearchResult> fusedResults = new ArrayList<>(merged.values());
        fusedResults.sort((left, right) -> Double.compare(defaultScore(right.getFusedScore()), defaultScore(left.getFusedScore())));
        if (fusedResults.size() > limit) {
            fusedResults = new ArrayList<>(fusedResults.subList(0, limit));
        }
        logger.info("Elasticsearch 应用层 RRF 检索完成: query={}, lexicalCount={}, knnCount={}, finalCount={}",
                normalizedQuery, lexicalResults.size(), knnResults.size(), fusedResults.size());
        return fusedResults;
    }

    private List<HybridSearchResult> executeStandardSearch(String normalizedQuery, int limit) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(objectMapper.writeValueAsString(Map.of(
                            "size", limit,
                            "track_total_hits", false,
                            "_source", List.of("id", "document_name", "title", "content", "metadata", "source_path", "updated_at"),
                            "query", buildLexicalQuery(normalizedQuery)
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);
            return parseSearchResults(response, "keyword");
        } catch (Exception e) {
            logger.warn("Elasticsearch 词法检索失败: query={}, error={}", normalizedQuery, e.getMessage());
            return List.of();
        }
    }

    private List<HybridSearchResult> executeKnnSearch(List<Float> queryVector, int limit) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(objectMapper.writeValueAsString(Map.of(
                            "size", limit,
                            "track_total_hits", false,
                            "_source", List.of("id", "document_name", "title", "content", "metadata", "source_path", "updated_at"),
                            "knn", Map.of(
                                    "field", "content_vector",
                                    "query_vector", queryVector,
                                    "k", limit,
                                    "num_candidates", Math.max(limit * 2, 20)
                            )
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);
            return parseSearchResults(response, "vector");
        } catch (Exception e) {
            logger.warn("Elasticsearch KNN 检索失败: error={}", e.getMessage());
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<HybridSearchResult> parseSearchResults(Map<String, Object> response, String retrievalSource) {
        if (response == null) {
            return List.of();
        }

        Object hitsObject = response.get("hits");
        if (!(hitsObject instanceof Map<?, ?> hitsMap)) {
            return List.of();
        }

        Object hitListObject = hitsMap.get("hits");
        if (!(hitListObject instanceof List<?> hitList)) {
            return List.of();
        }

        List<HybridSearchResult> results = new ArrayList<>();
        for (Object hitObject : hitList) {
            if (!(hitObject instanceof Map<?, ?> hit)) {
                continue;
            }

            Map<String, Object> source = (Map<String, Object>) hit.get("_source");
            if (source == null) {
                continue;
            }

            String id = readString(hit.get("_id"));
            String documentName = readString(source.get("document_name"));
            String title = readString(source.get("title"));
            String content = readString(source.get("content"));
            Map<String, Object> metadata = source.get("metadata") instanceof Map<?, ?> metadataMap
                    ? objectMapper.convertValue(metadataMap, new TypeReference<>() {})
                    : Map.of();
            double score = hit.get("_score") instanceof Number number ? number.doubleValue() : 0.0;

            HybridSearchResult result = knowledgeChunkStoreService.mapKeywordResult(
                    id,
                    documentName,
                    title,
                    content,
                    metadata,
                    score
            );
            if ("vector".equals(retrievalSource)) {
                result.setVectorScore(score);
            } else {
                result.setKeywordScore(score);
            }
            result.setFusedScore(0.0);
            result.setRetrievalSource(retrievalSource);
            results.add(result);
        }

        return results;
    }

    private double weightedRrfScore(int rank, double weight) {
        return weight * (1.0 / (rrfK + rank));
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

    private String readString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
