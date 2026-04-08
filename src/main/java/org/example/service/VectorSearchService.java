package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;
import org.example.config.ElasticsearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 向量搜索服务
 * 负责从 Elasticsearch dense_vector 字段中搜索相似向量。
 */
@Service
public class VectorSearchService {

    private static final Logger logger = LoggerFactory.getLogger(VectorSearchService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties elasticsearchProperties;
    private final VectorEmbeddingService embeddingService;

    public VectorSearchService(RestClient.Builder restClientBuilder,
                               ObjectMapper objectMapper,
                               ElasticsearchProperties elasticsearchProperties,
                               VectorEmbeddingService embeddingService) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.objectMapper = objectMapper;
        this.elasticsearchProperties = elasticsearchProperties;
        this.embeddingService = embeddingService;
    }

    public List<SearchResult> searchSimilarDocuments(String query, int topK) {
        try {
            logger.info("开始 Elasticsearch 向量搜索, 查询: {}, topK: {}", query, topK);
            List<Float> queryVector = embeddingService.generateQueryVector(query);

            Map<String, Object> response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(objectMapper.writeValueAsString(Map.of(
                            "size", topK,
                            "track_total_hits", false,
                            "_source", List.of("id", "content", "metadata"),
                            "knn", Map.of(
                                    "field", "content_vector",
                                    "query_vector", queryVector,
                                    "k", topK,
                                    "num_candidates", Math.max(topK * 4, 20)
                            )
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);

            List<SearchResult> results = parseSearchResults(response);
            logger.info("Elasticsearch 向量搜索完成, 找到 {} 个相似文档", results.size());
            return results;
        } catch (Exception e) {
            logger.error("Elasticsearch 向量搜索失败", e);
            throw new RuntimeException("搜索失败: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private List<SearchResult> parseSearchResults(Map<String, Object> response) {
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

        List<SearchResult> results = new ArrayList<>();
        for (Object hitObject : hitList) {
            if (!(hitObject instanceof Map<?, ?> hit)) {
                continue;
            }

            Map<String, Object> source = (Map<String, Object>) hit.get("_source");
            if (source == null) {
                continue;
            }

            SearchResult result = new SearchResult();
            result.setId(String.valueOf(hit.get("_id")));
            result.setContent(String.valueOf(source.getOrDefault("content", "")));
            Object score = hit.get("_score");
            result.setScore(score instanceof Number number ? number.floatValue() : 0.0f);
            Object metadataObj = source.get("metadata");
            if (metadataObj instanceof Map<?, ?> metadataMap) {
                result.setMetadata(serializeMetadata(metadataMap));
            }
            results.add(result);
        }

        return results;
    }

    private String serializeMetadata(Map<?, ?> metadataMap) {
        try {
            return objectMapper.writeValueAsString(objectMapper.convertValue(metadataMap, new TypeReference<>() {}));
        } catch (Exception e) {
            logger.warn("序列化 Elasticsearch metadata 失败: {}", e.getMessage());
            return "{}";
        }
    }

    @Setter
    @Getter
    public static class SearchResult {
        private String id;
        private String content;
        private float score;
        private String metadata;
    }
}
