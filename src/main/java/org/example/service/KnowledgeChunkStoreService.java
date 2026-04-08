package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.example.config.ElasticsearchProperties;
import org.example.dto.DocumentChunk;
import org.example.dto.HybridSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 知识分片持久化服务
 * 将文档分片写入 Elasticsearch，供关键词检索使用。
 */
@Service
public class KnowledgeChunkStoreService {

    private static final Logger logger = LoggerFactory.getLogger(KnowledgeChunkStoreService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);
    private static final MediaType APPLICATION_NDJSON_UTF8 = new MediaType("application", "x-ndjson", StandardCharsets.UTF_8);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties elasticsearchProperties;

    public KnowledgeChunkStoreService(RestClient.Builder restClientBuilder,
                                      ObjectMapper objectMapper,
                                      ElasticsearchProperties elasticsearchProperties) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.objectMapper = objectMapper;
        this.elasticsearchProperties = elasticsearchProperties;
    }

    @PostConstruct
    public void ensureIndex() {
        try {
            if (indexExists()) {
                ensureVectorFieldMapping();
                return;
            }

            restClient.put()
                    .uri("/{index}", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(buildIndexDefinition().getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity();

            logger.info("已创建 Elasticsearch 索引: {}", elasticsearchProperties.getIndex());
        } catch (Exception e) {
            throw new IllegalStateException("初始化 Elasticsearch 索引失败", e);
        }
    }

    public void replaceChunks(String filePath, List<DocumentChunk> chunks, List<Map<String, Object>> metadataList) {
        replaceChunks(filePath, chunks, metadataList, List.of());
    }

    public void replaceChunks(String filePath,
                              List<DocumentChunk> chunks,
                              List<Map<String, Object>> metadataList,
                              List<List<Float>> vectorList) {
        String normalizedPath = normalizePath(filePath);
        deleteBySource(normalizedPath);
        if (chunks.isEmpty()) {
            return;
        }

        String now = Instant.now().toString();
        StringBuilder bulkRequest = new StringBuilder();

        for (int i = 0; i < chunks.size(); i++) {
            DocumentChunk chunk = chunks.get(i);
            Map<String, Object> metadata = i < metadataList.size() ? metadataList.get(i) : new HashMap<>();
            String id = buildChunkId(normalizedPath, chunk.getChunkIndex());
            String fileName = extractFileName(normalizedPath);
            String title = chunk.getTitle() == null ? "" : chunk.getTitle();
            String content = chunk.getContent() == null ? "" : chunk.getContent();

            bulkRequest.append(writeJson(Map.of(
                    "index", Map.of(
                            "_index", elasticsearchProperties.getIndex(),
                            "_id", id
                    )
            ))).append('\n');
            Map<String, Object> sourceDocument = new LinkedHashMap<>();
            sourceDocument.put("id", id);
            sourceDocument.put("document_name", fileName);
            sourceDocument.put("title", title);
            sourceDocument.put("content", content);
            sourceDocument.put("source_type", "internal_doc");
            sourceDocument.put("metadata", metadata);
            sourceDocument.put("source_path", normalizedPath);
            sourceDocument.put("document_name_raw", fileName.toLowerCase(Locale.ROOT));
            sourceDocument.put("title_raw", title.toLowerCase(Locale.ROOT));
            sourceDocument.put("content_raw", content.toLowerCase(Locale.ROOT));
            if (i < vectorList.size() && vectorList.get(i) != null && !vectorList.get(i).isEmpty()) {
                sourceDocument.put("content_vector", vectorList.get(i));
            }
            sourceDocument.put("updated_at", now);
            bulkRequest.append(writeJson(sourceDocument)).append('\n');
        }

        Map<String, Object> response = restClient.post()
                .uri("/_bulk?refresh=true")
                .contentType(APPLICATION_NDJSON_UTF8)
                .body(bulkRequest.toString().getBytes(StandardCharsets.UTF_8))
                .retrieve()
                .body(Map.class);

        if (response != null && Boolean.TRUE.equals(response.get("errors"))) {
            throw new IllegalStateException("Elasticsearch bulk 写入失败: " + response);
        }

        logger.info("已写入 Elasticsearch 关键词索引: source={}, chunks={}", normalizedPath, chunks.size());
    }

    public void deleteBySource(String normalizedPath) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/{index}/_delete_by_query?refresh=true&conflicts=proceed", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(writeJson(Map.of(
                            "query", Map.of(
                                    "term", Map.of("source_path", normalizedPath)
                            )
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);

            Object deleted = response == null ? null : response.get("deleted");
            logger.info("已删除 Elasticsearch 中旧分片: source={}, count={}", normalizedPath, deleted);
        } catch (Exception e) {
            logger.warn("删除 Elasticsearch 旧分片失败: source={}, error={}", normalizedPath, e.getMessage());
        }
    }

    public Map<String, Object> parseMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }

        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            logger.warn("解析 metadata 失败，将返回空对象");
            return Map.of();
        }
    }

    public HybridSearchResult mapKeywordResult(String id, String documentName, String title, String content,
                                               Map<String, Object> metadata, double keywordScore) {
        HybridSearchResult result = new HybridSearchResult();
        result.setId(id);
        result.setDocumentName(documentName);
        result.setTitle(title);
        result.setContent(content);
        result.setMetadata(metadata == null ? Map.of() : metadata);
        result.setKeywordScore(keywordScore);
        result.setRetrievalSource("keyword");
        result.setFusedScore(0.0);
        return result;
    }

    public String normalizePath(String filePath) {
        Path path = Paths.get(filePath).normalize();
        return path.toString().replace(File.separator, "/");
    }

    public String buildChunkId(String normalizedPath, int chunkIndex) {
        return UUID.nameUUIDFromBytes((normalizedPath + "_" + chunkIndex).getBytes()).toString();
    }

    private String extractFileName(String normalizedPath) {
        Path fileName = Paths.get(normalizedPath).getFileName();
        return fileName == null ? normalizedPath : fileName.toString();
    }

    private String writeJson(Map<String, Object> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (Exception e) {
            throw new RuntimeException("序列化 metadata 失败", e);
        }
    }

    private boolean indexExists() {
        Integer status = restClient.head()
                .uri("/{index}", elasticsearchProperties.getIndex())
                .exchange((request, response) -> response.getStatusCode().value());
        return status != null && status >= 200 && status < 300;
    }

    private void ensureVectorFieldMapping() {
        try {
            restClient.put()
                    .uri("/{index}/_mapping", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(writeJson(Map.of(
                            "properties", Map.of(
                                    "content_vector", Map.of(
                                            "type", "dense_vector",
                                            "dims", elasticsearchProperties.getVectorDimensions(),
                                            "index", true,
                                            "similarity", "cosine"
                                    )
                            )
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            logger.warn("补充 Elasticsearch 向量字段映射失败: {}", e.getMessage());
        }
    }

    private String buildIndexDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("id", Map.of("type", "keyword"));
        properties.put("document_name", Map.of("type", "text"));
        properties.put("document_name_raw", Map.of("type", "keyword"));
        properties.put("title", Map.of("type", "text"));
        properties.put("title_raw", Map.of("type", "keyword"));
        properties.put("content", Map.of("type", "text"));
        properties.put("content_raw", Map.of("type", "keyword"));
        properties.put("source_type", Map.of("type", "keyword"));
        properties.put("source_path", Map.of("type", "keyword"));
        properties.put("updated_at", Map.of("type", "date"));
        properties.put("content_vector", Map.of(
                "type", "dense_vector",
                "dims", elasticsearchProperties.getVectorDimensions(),
                "index", true,
                "similarity", "cosine"
        ));
        properties.put("metadata", Map.of(
                "type", "object",
                "dynamic", true
        ));

        return writeJson(Map.of(
                "mappings", Map.of(
                        "properties", properties
                )
        ));
    }
}
