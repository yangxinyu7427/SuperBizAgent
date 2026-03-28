package org.example.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 长期记忆记录
 */
@Getter
@Setter
public class LongTermMemoryRecord {
    private String id;
    private String sessionId;
    private String key;
    private String value;
    private String content;
    private double score;
}
