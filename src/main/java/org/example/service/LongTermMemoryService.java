package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.MutationResult;
import io.milvus.grpc.SearchResults;
import io.milvus.grpc.FlushResponse;
import io.milvus.param.R;
import io.milvus.param.dml.DeleteParam;
import io.milvus.param.dml.InsertParam;
import io.milvus.param.dml.SearchParam;
import io.milvus.param.collection.FlushParam;
import io.milvus.response.SearchResultsWrapper;
import org.example.constant.MilvusConstants;
import org.example.dto.LongTermMemoryRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 长期记忆服务，使用 Milvus 存储可召回记忆。
 */
@Service
public class LongTermMemoryService {

    private static final Logger logger = LoggerFactory.getLogger(LongTermMemoryService.class);

    private final MilvusServiceClient milvusClient;
    private final VectorEmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
    private final ChatService chatService;

    @Value("${memory.long-term.top-k:3}")
    private int topK;

    public LongTermMemoryService(MilvusServiceClient milvusClient,
                                 VectorEmbeddingService embeddingService,
                                 ObjectMapper objectMapper,
                                 ChatService chatService) {
        this.milvusClient = milvusClient;
        this.embeddingService = embeddingService;
        this.objectMapper = objectMapper;
        this.chatService = chatService;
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
            SearchParam searchParam = SearchParam.newBuilder()
                    .withCollectionName(MilvusConstants.LONG_TERM_MEMORY_COLLECTION_NAME)
                    .withVectorFieldName("vector")
                    .withVectors(Collections.singletonList(queryVector))
                    .withTopK(candidateLimit)
                    .withMetricType(io.milvus.param.MetricType.L2)
                    .withOutFields(List.of("id", "content", "metadata"))
                    .withParams("{\"nprobe\":10}")
                    .build();

            R<SearchResults> searchResponse = milvusClient.search(searchParam);
            if (searchResponse.getStatus() != 0) {
                throw new RuntimeException(searchResponse.getMessage());
            }

            SearchResultsWrapper wrapper = new SearchResultsWrapper(searchResponse.getData().getResults());
            List<LongTermMemoryRecord> results = new ArrayList<>();
            Set<String> seenKeys = new HashSet<>();
            for (int i = 0; i < wrapper.getRowRecords(0).size(); i++) {
                String metadataJson = String.valueOf(wrapper.getFieldData("metadata", 0).get(i));
                Map<String, Object> metadata = parseMetadata(metadataJson);
                String ownerSessionId = String.valueOf(metadata.get("sessionId"));
                if (!sessionId.equals(ownerSessionId)) {
                    continue;
                }

                String key = String.valueOf(metadata.getOrDefault("profileKey", ""));
                if (!key.isBlank() && !seenKeys.add(key)) {
                    continue;
                }

                LongTermMemoryRecord record = new LongTermMemoryRecord();
                record.setId((String) wrapper.getIDScore(0).get(i).get("id"));
                record.setSessionId(ownerSessionId);
                record.setKey(key);
                record.setValue(String.valueOf(metadata.getOrDefault("profileValue", "")));
                record.setContent((String) wrapper.getFieldData("content", 0).get(i));
                record.setScore(wrapper.getIDScore(0).get(i).getScore());
                results.add(record);
            }
            results.sort(Comparator.comparingDouble(LongTermMemoryRecord::getScore).reversed());
            return results.stream().limit(topK).toList();
        } catch (Exception e) {
            logger.warn("查询长期记忆失败: sessionId={}, error={}", sessionId, e.getMessage());
            return List.of();
        }
    }

    private void upsertProfileFact(String sessionId, ProfileFact fact) {
        deleteExistingFact(sessionId, fact.key());

        String memoryContent = fact.summary();
        List<Float> vector = embeddingService.generateEmbedding(memoryContent);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("sessionId", sessionId);
        metadata.put("createdAt", Instant.now().toString());
        metadata.put("memoryType", "profile_fact");
        metadata.put("profileKey", fact.key());
        metadata.put("profileValue", fact.value());

        List<InsertParam.Field> fields = new ArrayList<>();
        fields.add(new InsertParam.Field("id", Collections.singletonList(UUID.randomUUID().toString())));
        fields.add(new InsertParam.Field("vector", Collections.singletonList(vector)));
        fields.add(new InsertParam.Field("content", Collections.singletonList(memoryContent)));
        com.google.gson.Gson gson = new com.google.gson.Gson();
        fields.add(new InsertParam.Field("metadata",
                Collections.singletonList(gson.toJsonTree(metadata).getAsJsonObject())));

        InsertParam insertParam = InsertParam.newBuilder()
                .withCollectionName(MilvusConstants.LONG_TERM_MEMORY_COLLECTION_NAME)
                .withFields(fields)
                .build();

        R<MutationResult> response = milvusClient.insert(insertParam);
        if (response.getStatus() != 0) {
            throw new RuntimeException(response.getMessage());
        }

        R<FlushResponse> flushResponse = milvusClient.flush(FlushParam.newBuilder()
                .withCollectionNames(List.of(MilvusConstants.LONG_TERM_MEMORY_COLLECTION_NAME))
                .build());
        if (flushResponse.getStatus() != 0) {
            throw new RuntimeException(flushResponse.getMessage());
        }
    }

    private void deleteExistingFact(String sessionId, String profileKey) {
        String expr = String.format("metadata[\"sessionId\"] == \"%s\" && metadata[\"profileKey\"] == \"%s\"",
                escapeExprValue(sessionId), escapeExprValue(profileKey));

        R<MutationResult> response = milvusClient.delete(DeleteParam.newBuilder()
                .withCollectionName(MilvusConstants.LONG_TERM_MEMORY_COLLECTION_NAME)
                .withExpr(expr)
                .build());
        if (response.getStatus() != 0) {
            throw new RuntimeException(response.getMessage());
        }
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

    private String escapeExprValue(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private Map<String, Object> parseMetadata(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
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
