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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Elasticsearch 关键词检索服务
 */
@Service
public class KeywordSearchService {

    private static final Logger logger = LoggerFactory.getLogger(KeywordSearchService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties elasticsearchProperties;
    private final KnowledgeChunkStoreService knowledgeChunkStoreService;

    public KeywordSearchService(RestClient.Builder restClientBuilder,
                                ObjectMapper objectMapper,
                                ElasticsearchProperties elasticsearchProperties,
                                KnowledgeChunkStoreService knowledgeChunkStoreService) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.objectMapper = objectMapper;
        this.elasticsearchProperties = elasticsearchProperties;
        this.knowledgeChunkStoreService = knowledgeChunkStoreService;
    }

    public List<HybridSearchResult> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        String normalizedQuery = query.trim();
        logger.info("ES multi_match 检索: query='{}'", normalizedQuery);

        Map<String, Object> response;
        try {
            response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(objectMapper.writeValueAsString(buildSearchRequest(normalizedQuery, limit))
                            .getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);
        } catch (Exception e) {
            logger.warn("Elasticsearch 关键词检索失败: query={}, error={}", normalizedQuery, e.getMessage());
            return List.of();
        }

        List<HybridSearchResult> results = parseSearchResults(response);

        logger.info("Elasticsearch 关键词检索完成: query={}, count={}", normalizedQuery, results.size());
        return results;
    }

    private Map<String, Object> buildSearchRequest(String normalizedQuery, int limit) {
        Map<String, Object> query = Map.of(
                "multi_match", Map.of(
                        "query", normalizedQuery,
                        "fields", List.of("title^4.0", "document_name^3.0", "content^1.0"),
                        "type", "best_fields",
                        "operator", "and"
                )
        );

        Map<String, Object> request = new HashMap<>();
        request.put("size", limit);
        request.put("track_total_hits", false);
        request.put("query", query);
        request.put("sort", List.of(
                Map.of("_score", "desc"),
                Map.of("updated_at", "desc")
        ));
        return request;
    }

    @SuppressWarnings("unchecked")
    private List<HybridSearchResult> parseSearchResults(Map<String, Object> response) {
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
            double keywordScore = hit.get("_score") instanceof Number number ? number.doubleValue() : 0.0;

            results.add(knowledgeChunkStoreService.mapKeywordResult(
                    id,
                    documentName,
                    title,
                    content,
                    metadata,
                    keywordScore
            ));
        }

        return results;
    }

    private String readString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
