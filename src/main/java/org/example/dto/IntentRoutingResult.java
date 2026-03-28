package org.example.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class IntentRoutingResult {
    private IntentType intent = IntentType.GENERAL_CHAT;
    private double confidence = 0.0;
    private String reason = "";
}
