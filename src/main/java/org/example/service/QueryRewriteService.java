package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.ChatRequestContext;
import org.example.dto.LongTermMemoryRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class QueryRewriteService {

    private static final Logger logger = LoggerFactory.getLogger(QueryRewriteService.class);

    private final ObjectMapper objectMapper;

    @Value("${spring.ai.dashscope.api-key}")
    private String dashScopeApiKey;

    public QueryRewriteService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String rewriteForMemory(String question) {
        return rewriteForMemory(question, ChatRequestContext.empty());
    }

    public String rewriteForMemory(String question, ChatRequestContext requestContext) {
        String rewritten = rewrite(question, """
                你是一个查询改写器，负责把用户问题改写成更适合“用户画像/长期记忆召回”的短查询。
                要求：
                - 保留用户原意
                - 尽量提炼成简洁的事实查询
                - 优先输出画像字段词，如“默认地域”“项目代号”“常用环境”“偏好”
                - 不要补充编造信息
                - 输出 JSON：{"query":"..."}
                """, requestContext);
        return rewritten == null || rewritten.isBlank() ? question : rewritten;
    }

    public String rewriteForSearch(String question) {
        return rewriteForSearch(question, ChatRequestContext.empty());
    }

    public String rewriteForSearch(String question, ChatRequestContext requestContext) {
        String rewritten = rewrite(question, """
                你是一个查询改写器，负责把用户问题改写成更适合“文档检索/RAG召回”的搜索查询。
                要求：
                - 去掉口语化噪声词
                - 保留关键实体、错误码、术语、处理目标
                - 改写结果应更像搜索引擎查询，而不是完整问句
                - 不要补充编造信息
                - 输出 JSON：{"query":"..."}
                """, requestContext);
        return rewritten == null || rewritten.isBlank() ? question : rewritten;
    }

    private String rewrite(String question,
                           String systemPrompt,
                           ChatRequestContext requestContext) {
        if (question == null || question.isBlank()) {
            return question;
        }

        try {
            DashScopeApi dashScopeApi = DashScopeApi.builder()
                    .apiKey(dashScopeApiKey)
                    .build();
            DashScopeChatModel rewriteModel = DashScopeChatModel.builder()
                    .dashScopeApi(dashScopeApi)
                    .defaultOptions(DashScopeChatOptions.builder()
                            .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                            .withTemperature(0.1)
                            .withMaxToken(200)
                            .withTopP(0.8)
                            .build())
                    .build();

            String userPrompt = buildRewriteInput(question, requestContext);
            Prompt prompt = new Prompt(List.of(
                    new SystemMessage(systemPrompt),
                    new UserMessage(userPrompt)
            ));

            String rawContent = rewriteModel.call(prompt).getResult().getOutput().getText();
            QueryRewriteResult result = objectMapper.readValue(stripCodeFence(rawContent), QueryRewriteResult.class);
            String rewritten = result == null ? null : result.query;
            if (rewritten != null && !rewritten.isBlank()) {
                logger.info("查询改写完成: original={}, rewritten={}", question, rewritten);
            }
            return rewritten;
        } catch (Exception e) {
            logger.warn("查询改写失败，使用原始 query: {}, error={}", question, e.getMessage());
            return question;
        }
    }

    private String buildRewriteInput(String question,
                                     ChatRequestContext requestContext) {
        List<String> sections = new ArrayList<>();
        sections.add("当前问题:\n" + question.trim());

        String conversationSummary = requestContext == null ? "" : requestContext.getConversationSummary();
        if (conversationSummary != null && !conversationSummary.isBlank()) {
            sections.add("会话摘要:\n" + conversationSummary.trim());
        }

        List<Map<String, String>> history = requestContext == null ? List.of() : requestContext.getHistory();
        if (history != null && !history.isEmpty()) {
            StringBuilder historyText = new StringBuilder();
            historyText.append("最近对话历史:\n");
            int start = Math.max(0, history.size() - 6);
            for (int i = start; i < history.size(); i++) {
                Map<String, String> msg = history.get(i);
                String role = msg.getOrDefault("role", "");
                String content = msg.getOrDefault("content", "");
                if (!content.isBlank()) {
                    historyText.append("user".equals(role) ? "用户: " : "助手: ")
                            .append(content)
                            .append("\n");
                }
            }
            sections.add(historyText.toString().trim());
        }

        List<LongTermMemoryRecord> longTermMemories =
                requestContext == null ? List.of() : requestContext.getLongTermMemories();
        if (longTermMemories != null && !longTermMemories.isEmpty()) {
            StringBuilder memoryText = new StringBuilder();
            memoryText.append("相关长期记忆:\n");
            for (LongTermMemoryRecord memory : longTermMemories) {
                if (memory.getKey() != null && memory.getValue() != null
                        && !memory.getKey().isBlank() && !memory.getValue().isBlank()) {
                    memoryText.append(memory.getKey()).append(": ").append(memory.getValue()).append("\n");
                } else if (memory.getContent() != null && !memory.getContent().isBlank()) {
                    memoryText.append(memory.getContent()).append("\n");
                }
            }
            sections.add(memoryText.toString().trim());
        }

        sections.add("请只返回改写后的 query JSON。");
        return String.join("\n\n", sections);
    }

    private String stripCodeFence(String rawContent) {
        if (rawContent == null) {
            return "";
        }
        String trimmed = rawContent.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("^```(?:json)?\\s*", "");
            trimmed = trimmed.replaceFirst("\\s*```$", "");
        }
        return trimmed.trim();
    }

    private static class QueryRewriteResult {
        public String query;
    }
}
