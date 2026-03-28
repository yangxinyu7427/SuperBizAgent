package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.IntentRoutingResult;
import org.example.dto.IntentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class IntentRoutingService {

    private static final Logger logger = LoggerFactory.getLogger(IntentRoutingService.class);

    private final ChatService chatService;
    private final ObjectMapper objectMapper;

    @Value("${intent-routing.aiops-threshold:0.8}")
    private double aiOpsThreshold;

    public IntentRoutingService(ChatService chatService, ObjectMapper objectMapper) {
        this.chatService = chatService;
        this.objectMapper = objectMapper;
    }

    public IntentRoutingResult identify(String question) {
        if (question == null || question.isBlank()) {
            return fallback();
        }

        try {
            DashScopeApi dashScopeApi = chatService.createDashScopeApi();
            DashScopeChatModel routingModel = DashScopeChatModel.builder()
                    .dashScopeApi(dashScopeApi)
                    .defaultOptions(DashScopeChatOptions.builder()
                            .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                            .withTemperature(0.1)
                            .withMaxToken(300)
                            .withTopP(0.8)
                            .build())
                    .build();

            String systemPrompt = """
                    你是一个请求路由分类器。你必须在两个意图中二选一：
                    1. GENERAL_CHAT：普通问答、知识库检索、工具调用、日志查询、告警查询、解释说明、处理建议。
                    2. AIOPS_ANALYSIS：明确要求执行完整智能运维分析流程，例如自动分析告警、定位根因、生成完整运维报告、执行多阶段智能运维排查。
                    
                    规则：
                    - 如果用户只是问某个告警、日志、指标、处理办法，优先判为 GENERAL_CHAT。
                    - 只有当用户明确要求完整分析、根因定位、自动化排查、告警分析报告、多步骤智能运维流程时，才判为 AIOPS_ANALYSIS。
                    - 输出必须是 JSON，格式固定：
                      {"intent":"GENERAL_CHAT|AIOPS_ANALYSIS","confidence":0.0,"reason":"..."}
                    - 不要输出任何额外文字。
                    """;

            Prompt prompt = new Prompt(List.of(
                    new SystemMessage(systemPrompt),
                    new UserMessage(question.trim())
            ));

            String rawContent = routingModel.call(prompt).getResult().getOutput().getText();
            IntentRoutingResult result = parse(rawContent);
            logger.info("意图识别结果: intent={}, confidence={}, reason={}",
                    result.getIntent(), result.getConfidence(), result.getReason());
            return result;
        } catch (Exception e) {
            logger.warn("意图识别失败，降级为普通对话: {}", e.getMessage());
            return fallback();
        }
    }

    public boolean shouldRouteToAiOps(IntentRoutingResult result) {
        return result != null
                && result.getIntent() == IntentType.AIOPS_ANALYSIS
                && result.getConfidence() >= aiOpsThreshold;
    }

    private IntentRoutingResult parse(String rawContent) {
        try {
            String json = stripCodeFence(rawContent);
            IntentRoutingResult result = objectMapper.readValue(json, IntentRoutingResult.class);
            if (result.getIntent() == null) {
                return fallback();
            }
            return result;
        } catch (Exception e) {
            logger.warn("解析意图识别结果失败: content={}, error={}", rawContent, e.getMessage());
            return fallback();
        }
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

    private IntentRoutingResult fallback() {
        IntentRoutingResult result = new IntentRoutingResult();
        result.setIntent(IntentType.GENERAL_CHAT);
        result.setConfidence(0.0);
        result.setReason("fallback");
        return result;
    }
}
