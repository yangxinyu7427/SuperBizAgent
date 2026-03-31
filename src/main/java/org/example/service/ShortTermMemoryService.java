package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.MemoryMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 短期记忆服务，使用 Redis 存储最近会话窗口。
 */
@Service
public class ShortTermMemoryService {

    private static final Logger logger = LoggerFactory.getLogger(ShortTermMemoryService.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ConversationSummaryService conversationSummaryService;

    @Value("${memory.short-term.max-window-size:6}")
    private int maxWindowSize;

    @Value("${memory.short-term.ttl-hours:24}")
    private long ttlHours;

    public ShortTermMemoryService(StringRedisTemplate redisTemplate,
                                  ObjectMapper objectMapper,
                                  ConversationSummaryService conversationSummaryService) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.conversationSummaryService = conversationSummaryService;
    }

    public List<Map<String, String>> getHistory(String sessionId) {
        List<String> values = redisTemplate.opsForList().range(messagesKey(sessionId), 0, -1);
        refreshTtl(sessionId);

        if (values == null || values.isEmpty()) {
            return List.of();
        }

        List<Map<String, String>> history = new ArrayList<>();
        for (String value : values) {
            try {
                history.add(objectMapper.readValue(value, new TypeReference<>() {}));
            } catch (Exception e) {
                logger.warn("解析短期记忆消息失败: sessionId={}, error={}", sessionId, e.getMessage());
            }
        }
        return history;
    }

    public void appendTurn(String sessionId, String userQuestion, String aiAnswer) {
        try {
            String messagesKey = messagesKey(sessionId);
            redisTemplate.opsForList().rightPush(messagesKey, writeMessage("user", userQuestion));
            redisTemplate.opsForList().rightPush(messagesKey, writeMessage("assistant", aiAnswer));

            compressHistoryIfNeeded(sessionId, messagesKey);
            redisTemplate.opsForList().trim(messagesKey, -maxWindowSize * 2L, -1);

            String metaKey = metaKey(sessionId);
            long now = System.currentTimeMillis();
            redisTemplate.opsForHash().putIfAbsent(metaKey, "createdAt", String.valueOf(now));
            redisTemplate.opsForHash().put(metaKey, "updatedAt", String.valueOf(now));
            long messageCount = redisTemplate.opsForList().size(messagesKey) == null ? 0L : redisTemplate.opsForList().size(messagesKey);
            redisTemplate.opsForHash().put(metaKey, "messagePairCount", String.valueOf(messageCount / 2));

            refreshTtl(sessionId);
        } catch (Exception e) {
            throw new RuntimeException("写入 Redis 短期记忆失败", e);
        }
    }

    public void clear(String sessionId) {
        redisTemplate.delete(List.of(messagesKey(sessionId), metaKey(sessionId)));
        conversationSummaryService.clear(sessionId);
    }

    public String getConversationSummary(String sessionId) {
        return conversationSummaryService.getSummary(sessionId);
    }

    public SessionMeta getSessionMeta(String sessionId) {
        Map<Object, Object> meta = redisTemplate.opsForHash().entries(metaKey(sessionId));
        if (meta == null || meta.isEmpty()) {
            return null;
        }

        refreshTtl(sessionId);

        SessionMeta sessionMeta = new SessionMeta();
        sessionMeta.setSessionId(sessionId);
        sessionMeta.setCreateTime(parseLong(meta.get("createdAt")));
        sessionMeta.setUpdatedTime(parseLong(meta.get("updatedAt")));
        sessionMeta.setMessagePairCount((int) parseLong(meta.get("messagePairCount")));
        return sessionMeta;
    }

    private void refreshTtl(String sessionId) {
        Duration ttl = Duration.ofHours(ttlHours);
        redisTemplate.expire(messagesKey(sessionId), ttl);
        redisTemplate.expire(metaKey(sessionId), ttl);
    }

    private void compressHistoryIfNeeded(String sessionId, String messagesKey) {
        List<String> values = redisTemplate.opsForList().range(messagesKey, 0, -1);
        if (values == null) {
            return;
        }

        int maxMessageCount = maxWindowSize * 2;
        if (values.size() <= maxMessageCount) {
            return;
        }

        int messagesToCompress = values.size() - maxMessageCount;
        if (messagesToCompress % 2 != 0) {
            messagesToCompress--;
        }
        if (messagesToCompress <= 0) {
            return;
        }

        List<Map<String, String>> messages = new ArrayList<>();
        for (int i = 0; i < messagesToCompress; i++) {
            try {
                messages.add(objectMapper.readValue(values.get(i), new TypeReference<>() {}));
            } catch (Exception e) {
                logger.warn("解析待压缩短期记忆失败: sessionId={}, error={}", sessionId, e.getMessage());
            }
        }

        if (!messages.isEmpty()) {
            conversationSummaryService.updateSummary(sessionId, messages);
        }
    }

    private String writeMessage(String role, String content) throws Exception {
        MemoryMessage message = new MemoryMessage();
        message.setRole(role);
        message.setContent(content);
        return objectMapper.writeValueAsString(message);
    }

    private long parseLong(Object value) {
        if (value == null) {
            return 0L;
        }
        return Long.parseLong(String.valueOf(value));
    }

    private String messagesKey(String sessionId) {
        return "chat:session:" + sessionId + ":messages";
    }

    private String metaKey(String sessionId) {
        return "chat:session:" + sessionId + ":meta";
    }

    @lombok.Getter
    @lombok.Setter
    public static class SessionMeta {
        private String sessionId;
        private long createTime;
        private long updatedTime;
        private int messagePairCount;
    }
}
