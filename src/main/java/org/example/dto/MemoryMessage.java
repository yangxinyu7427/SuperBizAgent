package org.example.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 短期记忆消息
 */
@Getter
@Setter
public class MemoryMessage {
    private String role;
    private String content;
}
