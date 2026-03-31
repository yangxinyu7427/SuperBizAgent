package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 会话摘要服务。
 * 将超过短期窗口的历史对话压缩为滚动摘要，避免上下文无限膨胀。
 */
@Service
public class ConversationSummaryService {

    private static final Logger logger = LoggerFactory.getLogger(ConversationSummaryService.class);

    private final StringRedisTemplate redisTemplate;
    private final ChatService chatService;

    @Value("${memory.short-term.ttl-hours:24}")
    private long ttlHours;

    @Value("${memory.summary.max-length:800}")
    private int maxSummaryLength;

    public ConversationSummaryService(StringRedisTemplate redisTemplate, ChatService chatService) {
        this.redisTemplate = redisTemplate;
        this.chatService = chatService;
    }

    public String getSummary(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return "";
        }

        String summary = redisTemplate.opsForValue().get(summaryKey(sessionId));
        refreshTtl(sessionId);
        return summary == null ? "" : summary;
    }

    public void updateSummary(String sessionId, List<Map<String, String>> messagesToCompress) {
        if (sessionId == null || sessionId.isBlank() || messagesToCompress == null || messagesToCompress.isEmpty()) {
            return;
        }

        try {
            String currentSummary = getSummary(sessionId);
            DashScopeApi dashScopeApi = chatService.createDashScopeApi();
            DashScopeChatModel summaryModel = DashScopeChatModel.builder()
                    .dashScopeApi(dashScopeApi)
                    .defaultOptions(DashScopeChatOptions.builder()
                            .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                            .withTemperature(0.1)
                            .withMaxToken(1000)
                            .withTopP(0.8)
                            .build())
                    .build();

            String systemPrompt = """
                    你是一个会话摘要器。请把旧对话压缩成后续继续对话所需的最小上下文。
                    只保留以下信息：
                    - 用户当前稳定目标或任务背景
                    - 已确认的事实、约束、偏好
                    - 已完成的重要步骤及结果
                    - 仍未解决的问题或待办

                    不要保留：
                    - 寒暄、重复表述、礼貌套话
                    - 一次性无关问题
                    - 未证实的猜测

                    输出要求：
                    - 直接输出纯文本摘要，不要 Markdown
                    - 语言简洁，尽量结构清楚
                    - 长度控制在 %d 字以内
                    """.formatted(maxSummaryLength);

            String userPrompt = buildSummaryInput(currentSummary, messagesToCompress);
            Prompt prompt = new Prompt(List.of(
                    new SystemMessage(systemPrompt),
                    new UserMessage(userPrompt)
            ));

            String summary = summaryModel.call(prompt).getResult().getOutput().getText();
            if (summary == null || summary.isBlank()) {
                return;
            }

            String normalized = normalizeSummary(summary);
            redisTemplate.opsForValue().set(summaryKey(sessionId), normalized, Duration.ofHours(ttlHours));
            logger.info("会话摘要已更新: sessionId={}, length={}", sessionId, normalized.length());
        } catch (Exception e) {
            logger.warn("更新会话摘要失败: sessionId={}, error={}", sessionId, e.getMessage());
        }
    }

    public void clear(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        redisTemplate.delete(summaryKey(sessionId));
    }

    private String buildSummaryInput(String currentSummary, List<Map<String, String>> messagesToCompress) {
        StringBuilder builder = new StringBuilder();
        builder.append("已有摘要:\n");
        builder.append(currentSummary == null || currentSummary.isBlank() ? "无" : currentSummary.trim());
        builder.append("\n\n需要并入的新对话:\n");

        for (Map<String, String> message : messagesToCompress) {
            String role = message.getOrDefault("role", "");
            String content = message.getOrDefault("content", "").trim();
            if (content.isBlank()) {
                continue;
            }
            if ("user".equals(role)) {
                builder.append("用户: ");
            } else if ("assistant".equals(role)) {
                builder.append("助手: ");
            } else {
                builder.append("消息: ");
            }
            builder.append(content).append("\n");
        }

        builder.append("\n请输出更新后的会话摘要。");
        return builder.toString();
    }

    private String normalizeSummary(String summary) {
        String normalized = summary
                .replaceAll("(?s)^```(?:text|markdown)?\\s*", "")
                .replaceAll("\\s*```\\s*$", "")
                .replaceAll("[\\r\\n]{3,}", "\n\n")
                .trim();

        if (normalized.length() <= maxSummaryLength) {
            return normalized;
        }
        return normalized.substring(0, maxSummaryLength).trim();
    }

    private void refreshTtl(String sessionId) {
        redisTemplate.expire(summaryKey(sessionId), Duration.ofHours(ttlHours));
    }

    private String summaryKey(String sessionId) {
        return "chat:session:" + sessionId + ":summary";
    }
}
