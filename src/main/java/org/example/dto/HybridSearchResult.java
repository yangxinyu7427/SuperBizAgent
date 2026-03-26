package org.example.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.Map;

/**
 * 混合检索统一结果
 */
@Getter
@Setter
public class HybridSearchResult {

    private String id;
    private String documentName;
    private String title;
    private String content;
    private Map<String, Object> metadata;
    private Double vectorScore;
    private Double keywordScore;
    private Double fusedScore;
    private String retrievalSource;
}
