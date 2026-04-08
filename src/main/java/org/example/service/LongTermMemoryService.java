package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.example.config.ElasticsearchProperties;
import org.example.dto.LongTermMemoryRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 长期记忆服务，使用 Elasticsearch 存储可召回记忆。
 */
@Service
public class LongTermMemoryService {

    private static final Logger logger = LoggerFactory.getLogger(LongTermMemoryService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);

    private final RestClient restClient;
    private final ElasticsearchProperties elasticsearchProperties;
    private final VectorEmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
    private final ChatService chatService;

    @Value("${memory.long-term.top-k:3}")
    private int topK;

    public LongTermMemoryService(RestClient.Builder restClientBuilder,
                                 ElasticsearchProperties elasticsearchProperties,
                                 VectorEmbeddingService embeddingService,
                                 ObjectMapper objectMapper,
                                 ChatService chatService) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.elasticsearchProperties = elasticsearchProperties;
        this.embeddingService = embeddingService;
        this.objectMapper = objectMapper;
        this.chatService = chatService;
    }

    @PostConstruct
    public void ensureMemoryIndex() {
        try {
            if (memoryIndexExists()) {
                return;
            }

            restClient.put()
                    .uri("/{index}", elasticsearchProperties.getMemoryIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(writeJson(buildMemoryIndexDefinition()).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity();
            logger.info("已创建长期记忆索引: {}", elasticsearchProperties.getMemoryIndex());
        } catch (Exception e) {
            throw new IllegalStateException("初始化长期记忆索引失败", e);
        }
    }

    @Async("memoryTaskExecutor")
    public void saveMemory(String sessionId, String userQuestion, String aiAnswer) {
        try {
            logger.info("开始异步抽取长期记忆: sessionId={}", sessionId);
            List<ProfileFact> facts = extractProfileFactsWithModel(userQuestion, aiAnswer);
            if (facts.isEmpty()) {
                logger.info("未提取到可持久化的长期记忆: sessionId={}", sessionId);
                return;
            }

            for (ProfileFact fact : facts) {
                upsertProfileFact(sessionId, fact);
            }
            logger.info("长期记忆异步抽取完成: sessionId={}, factCount={}", sessionId, facts.size());
        } catch (Exception e) {
            logger.warn("写入长期记忆失败: sessionId={}, error={}", sessionId, e.getMessage());
        }
    }

    public List<LongTermMemoryRecord> searchRelevantMemories(String sessionId, String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        try {
            List<Float> queryVector = embeddingService.generateQueryVector(query);
            int candidateLimit = Math.max(topK * 10, 50);
            Map<String, Object> response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getMemoryIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(writeJson(Map.of(
                            "size", topK,
                            "track_total_hits", false,
                            "_source", List.of("session_id", "profile_key", "profile_value", "content"),
                            "knn", Map.of(
                                    "field", "memory_vector",
                                    "query_vector", queryVector,
                                    "k", topK,
                                    "num_candidates", candidateLimit,
                                    "filter", Map.of(
                                            "term", Map.of("session_id", sessionId)
                                    )
                            )
                    )).getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);

            List<LongTermMemoryRecord> results = new ArrayList<>();
            Object hitsObject = response == null ? null : response.get("hits");
            if (!(hitsObject instanceof Map<?, ?> hitsMap)) {
                return List.of();
            }

            Object hitListObject = hitsMap.get("hits");
            if (!(hitListObject instanceof List<?> hitList)) {
                return List.of();
            }

            for (Object hitObject : hitList) {
                if (!(hitObject instanceof Map<?, ?> hit)) {
                    continue;
                }
                Object sourceObject = hit.get("_source");
                if (!(sourceObject instanceof Map<?, ?> source)) {
                    continue;
                }

                LongTermMemoryRecord record = new LongTermMemoryRecord();
                record.setId(String.valueOf(hit.get("_id")));
                record.setSessionId(readString(source, "session_id"));
                record.setKey(readString(source, "profile_key"));
                record.setValue(readString(source, "profile_value"));
                record.setContent(readString(source, "content"));
                Object score = hit.get("_score");
                record.setScore(score instanceof Number number ? number.doubleValue() : 0.0);
                results.add(record);
            }
            return results;
        } catch (Exception e) {
            logger.warn("查询长期记忆失败: sessionId={}, error={}", sessionId, e.getMessage());
            return List.of();
        }
    }

    private void upsertProfileFact(String sessionId, ProfileFact fact) {
        String memoryContent = fact.summary();
        List<Float> vector = embeddingService.generateEmbedding(memoryContent);
        String now = Instant.now().toString();
        String documentId = buildMemoryDocumentId(sessionId, fact.key());

        Map<String, Object> sourceDocument = new LinkedHashMap<>();
        sourceDocument.put("id", documentId);
        sourceDocument.put("session_id", sessionId);
        sourceDocument.put("memory_type", "profile_fact");
        sourceDocument.put("profile_key", fact.key());
        sourceDocument.put("profile_value", fact.value());
        sourceDocument.put("content", memoryContent);
        sourceDocument.put("memory_vector", vector);
        sourceDocument.put("created_at", now);
        sourceDocument.put("updated_at", now);

        restClient.put()
                .uri("/{index}/_doc/{id}?refresh=true", elasticsearchProperties.getMemoryIndex(), documentId)
                .contentType(APPLICATION_JSON_UTF8)
                .body(writeJson(sourceDocument).getBytes(StandardCharsets.UTF_8))
                .retrieve()
                .toBodilessEntity();
    }

    private List<ProfileFact> extractProfileFactsWithModel(String userQuestion, String aiAnswer) {
        if ((userQuestion == null || userQuestion.isBlank())
                && (aiAnswer == null || aiAnswer.isBlank())) {
            return List.of();
        }

        try {
            DashScopeApi dashScopeApi = chatService.createDashScopeApi();
            DashScopeChatModel memoryModel = DashScopeChatModel.builder()
                    .dashScopeApi(dashScopeApi)
                    .defaultOptions(DashScopeChatOptions.builder()
                            .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                            .withTemperature(0.1)
                            .withMaxToken(800)
                            .withTopP(0.8)
                            .build())
                    .build();

            String systemPrompt = """
                    你是一个长期记忆抽取器。你的任务是从对话中提取“适合长期保存的用户画像事实”。
                    只提取用户明确表达、且未来多轮对话中仍然有价值的信息，例如：
                    - 默认地域
                    - 项目代号
                    - 常用环境
                    - 稳定偏好
                    - 个人身份或团队背景
                    
                    不要提取：
                    - 临时任务
                    - 一次性问题
                    - 助手自己的推断
                    - 公司通用默认值
                    - 没有明确归属于用户本人的信息
                    
                    输出必须是 JSON，对象结构如下：
                    {"memories":[{"key":"...","value":"...","summary":"..."}]}
                    
                    要求：
                    - 如果没有可保存的长期记忆，返回 {"memories":[]}
                    - key 要简短稳定，例如“项目代号”“默认地域”
                    - value 只保留事实值
                    - summary 用一句自然语言总结，例如“用户项目代号是 cedar-hawk-119”
                    - 不要输出 Markdown，不要输出额外解释
                    """;

            String userPrompt = "用户问题:\n"
                    + safeText(userQuestion)
                    + "\n\n助手回答:\n"
                    + safeText(aiAnswer);

            Prompt prompt = new Prompt(List.of(
                    new SystemMessage(systemPrompt),
                    new UserMessage(userPrompt)
            ));

            String rawContent = memoryModel.call(prompt).getResult().getOutput().getText();
            return parseProfileFacts(rawContent);
        } catch (Exception e) {
            logger.warn("模型抽取长期记忆失败: error={}", e.getMessage());
            return List.of();
        }
    }

    private List<ProfileFact> parseProfileFacts(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return List.of();
        }

        String json = stripCodeFence(rawContent);
        try {
            ModelMemoryResponse response = objectMapper.readValue(json, ModelMemoryResponse.class);
            if (response.memories == null || response.memories.isEmpty()) {
                return List.of();
            }

            List<ProfileFact> facts = new ArrayList<>();
            for (ModelMemoryItem item : response.memories) {
                addFactIfValid(facts, normalizeFactKey(item.key), normalizeFactValue(item.value), normalizeSummary(item.summary));
            }
            deduplicateFacts(facts);
            return facts;
        } catch (Exception e) {
            logger.warn("解析长期记忆 JSON 失败: content={}, error={}", rawContent, e.getMessage());
            return List.of();
        }
    }

    private void addFactIfValid(List<ProfileFact> facts, String key, String value, String summary) {
        if (key.isBlank() || value.isBlank() || summary.isBlank()) {
            return;
        }
        facts.add(new ProfileFact(key, value, summary));
    }

    private void deduplicateFacts(List<ProfileFact> facts) {
        Map<String, ProfileFact> latestFacts = new LinkedHashMap<>();
        for (ProfileFact fact : facts) {
            latestFacts.put(fact.key(), fact);
        }
        facts.clear();
        facts.addAll(latestFacts.values());
    }

    private String normalizeFactKey(String rawKey) {
        return rawKey == null ? "" : rawKey.replaceAll("[\\s`\"'“”‘’]+", "").trim();
    }

    private String normalizeFactValue(String rawValue) {
        if (rawValue == null) {
            return "";
        }
        return rawValue
                .replaceAll("[。；;]+$", "")
                .replaceAll("^(就是|为|是)", "")
                .replaceAll("^[：:]", "")
                .trim();
    }

    private String normalizeSummary(String rawSummary) {
        if (rawSummary == null) {
            return "";
        }
        return rawSummary
                .replaceAll("[\\r\\n]+", " ")
                .replaceAll("\\s+", " ")
                .replaceAll("[。；;]+$", "")
                .trim();
    }

    private String stripCodeFence(String rawContent) {
        String trimmed = rawContent.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("^```(?:json)?\\s*", "");
            trimmed = trimmed.replaceFirst("\\s*```$", "");
        }
        return trimmed.trim();
    }

    private String safeText(String text) {
        return text == null ? "" : text.trim();
    }

    private String buildMemoryDocumentId(String sessionId, String profileKey) {
        return UUID.nameUUIDFromBytes((sessionId + "::" + profileKey).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private boolean memoryIndexExists() {
        Integer status = restClient.head()
                .uri("/{index}", elasticsearchProperties.getMemoryIndex())
                .exchange((request, response) -> response.getStatusCode().value());
        return status != null && status >= 200 && status < 300;
    }

    private Map<String, Object> buildMemoryIndexDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("id", Map.of("type", "keyword"));
        properties.put("session_id", Map.of("type", "keyword"));
        properties.put("memory_type", Map.of("type", "keyword"));
        properties.put("profile_key", Map.of("type", "keyword"));
        properties.put("profile_value", Map.of("type", "keyword"));
        properties.put("content", Map.of("type", "text"));
        properties.put("created_at", Map.of("type", "date"));
        properties.put("updated_at", Map.of("type", "date"));
        properties.put("memory_vector", Map.of(
                "type", "dense_vector",
                "dims", elasticsearchProperties.getVectorDimensions(),
                "index", true,
                "similarity", "cosine"
        ));
        return Map.of(
                "settings", Map.of(
                        "number_of_shards", 1,
                        "number_of_replicas", 0
                ),
                "mappings", Map.of("properties", properties)
        );
    }

    private String writeJson(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new RuntimeException("序列化长期记忆文档失败", e);
        }
    }

    private String readString(Map<?, ?> source, String key) {
        Object value = source.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private record ProfileFact(String key, String value, String summary) {
    }

    private static class ModelMemoryResponse {
        public List<ModelMemoryItem> memories;
    }

    private static class ModelMemoryItem {
        public String key;
        public String value;
        public String summary;
    }
}
