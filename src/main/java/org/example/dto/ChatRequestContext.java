package org.example.dto;

import lombok.Getter;

import java.util.List;
import java.util.Map;

@Getter
public class ChatRequestContext {

    private final String sessionId;
    private final String conversationSummary;
    private final List<Map<String, String>> history;
    private final List<LongTermMemoryRecord> longTermMemories;

    public ChatRequestContext(String sessionId,
                              String conversationSummary,
                              List<Map<String, String>> history,
                              List<LongTermMemoryRecord> longTermMemories) {
        this.sessionId = sessionId;
        this.conversationSummary = conversationSummary == null ? "" : conversationSummary;
        this.history = history == null ? List.of() : List.copyOf(history);
        this.longTermMemories = longTermMemories == null ? List.of() : List.copyOf(longTermMemories);
    }

    public static ChatRequestContext empty() {
        return new ChatRequestContext(null, "", List.of(), List.of());
    }
}
