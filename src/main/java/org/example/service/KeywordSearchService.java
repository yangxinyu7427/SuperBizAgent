package org.example.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ElasticsearchProperties;
import org.example.dto.HybridSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Elasticsearch 关键词检索服务
 */
@Service
public class KeywordSearchService {

    private static final Logger logger = LoggerFactory.getLogger(KeywordSearchService.class);
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType("application", "json", StandardCharsets.UTF_8);
    private static final Pattern LATIN_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{2,}");
    private static final Pattern HAN_TOKEN_PATTERN = Pattern.compile("[\\p{IsHan}]{2,}");
    private static final Set<String> LOW_VALUE_TERMS = Set.of(
            "什么", "请", "基于", "回答", "一下", "一下子", "一下吧", "一下吗", "如何", "怎么", "的", "了", "呢"
    );

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties elasticsearchProperties;
    private final KnowledgeChunkStoreService knowledgeChunkStoreService;

    public KeywordSearchService(RestClient.Builder restClientBuilder,
                                ObjectMapper objectMapper,
                                ElasticsearchProperties elasticsearchProperties,
                                KnowledgeChunkStoreService knowledgeChunkStoreService) {
        this.restClient = restClientBuilder.baseUrl(elasticsearchProperties.getUrl()).build();
        this.objectMapper = objectMapper;
        this.elasticsearchProperties = elasticsearchProperties;
        this.knowledgeChunkStoreService = knowledgeChunkStoreService;
    }

    public List<HybridSearchResult> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        String normalizedQuery = query.trim();
        String ftsQuery = buildFullTextQuery(normalizedQuery);
        List<String> searchTerms = buildSearchTerms(normalizedQuery);

        logger.info("关键词检索拆词: query='{}', ftsQuery='{}', searchTerms={}",
                normalizedQuery, ftsQuery, searchTerms);

        Map<String, Object> response;
        try {
            response = restClient.post()
                    .uri("/{index}/_search", elasticsearchProperties.getIndex())
                    .contentType(APPLICATION_JSON_UTF8)
                    .body(objectMapper.writeValueAsString(buildSearchRequest(normalizedQuery, ftsQuery, searchTerms, limit))
                            .getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(Map.class);
        } catch (Exception e) {
            logger.warn("Elasticsearch 关键词检索失败: query={}, error={}", normalizedQuery, e.getMessage());
            return List.of();
        }

        List<HybridSearchResult> results = parseSearchResults(response);

        logger.info("Elasticsearch 关键词检索完成: query={}, count={}", normalizedQuery, results.size());
        return results;
    }

    private String buildFullTextQuery(String query) {
        String normalized = query.replaceAll("[^\\p{L}\\p{N}\\s]+", " ").trim();
        if (normalized.isBlank()) {
            return "";
        }

        return normalized.replaceAll("\\s+", " ");
    }

    private List<String> buildSearchTerms(String query) {
        String normalized = query.trim().toLowerCase(Locale.ROOT);
        LinkedHashSet<String> terms = new LinkedHashSet<>();

        addLatinTerms(terms, normalized);
        addHanTerms(terms, normalized);

        return new ArrayList<>(terms);
    }

    private void addLatinTerms(Set<String> terms, String normalizedQuery) {
        Matcher matcher = LATIN_TOKEN_PATTERN.matcher(normalizedQuery);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            addTerm(terms, token);

            if (token.contains("_")) {
                for (String part : token.split("_+")) {
                    addTerm(terms, part);
                }
            }

            if (token.contains("-")) {
                for (String part : token.split("-+")) {
                    addTerm(terms, part);
                }
            }
        }
    }

    private void addHanTerms(Set<String> terms, String normalizedQuery) {
        Matcher matcher = HAN_TOKEN_PATTERN.matcher(normalizedQuery);
        while (matcher.find()) {
            String token = matcher.group();
            addTerm(terms, token);

            int maxGram = Math.min(4, token.length());
            for (int gram = 2; gram <= maxGram; gram++) {
                for (int i = 0; i <= token.length() - gram; i++) {
                    addTerm(terms, token.substring(i, i + gram));
                }
            }
        }
    }

    private void addTerm(Set<String> terms, String token) {
        if (token == null) {
            return;
        }

        String normalized = token.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() < 2 || LOW_VALUE_TERMS.contains(normalized)) {
            return;
        }

        terms.add(normalized);
    }

    private Map<String, Object> buildSearchRequest(String normalizedQuery,
                                                   String ftsQuery,
                                                   List<String> searchTerms,
                                                   int limit) {
        String lowerQuery = normalizedQuery.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> shouldClauses = new ArrayList<>();

        addWildcardClauses(shouldClauses, lowerQuery, 4.0, 3.5, 2.0);
        addMatchPhraseClauses(shouldClauses, normalizedQuery, 4.0, 3.5, 2.0);

        if (!ftsQuery.isBlank()) {
            shouldClauses.add(Map.of(
                    "simple_query_string", Map.of(
                            "query", ftsQuery,
                            "fields", List.of("title^1.8", "document_name^1.4", "content^0.8"),
                            "default_operator", "and"
                    )
            ));
        }

        for (String term : searchTerms) {
            addWildcardClauses(shouldClauses, term, 1.8, 1.4, 0.8);
        }

        Map<String, Object> query = Map.of(
                "script_score", Map.of(
                        "query", Map.of(
                                "bool", Map.of(
                                        "should", shouldClauses,
                                        "minimum_should_match", 1
                                )
                        ),
                        "script", Map.of(
                                "source", """
                                        double score = _score;
                                        String query = params.query;
                                        String title = doc.containsKey('title_raw') && doc['title_raw'].size() != 0 ? doc['title_raw'].value : '';
                                        String documentName = doc.containsKey('document_name_raw') && doc['document_name_raw'].size() != 0 ? doc['document_name_raw'].value : '';
                                        String content = doc.containsKey('content_raw') && doc['content_raw'].size() != 0 ? doc['content_raw'].value : '';

                                        if (!query.isEmpty()) {
                                            if (!title.isEmpty() && title.contains(query)) { score += 4.0; }
                                            if (!documentName.isEmpty() && documentName.contains(query)) { score += 3.5; }
                                            if (!content.isEmpty() && content.contains(query)) { score += 2.0; }
                                        }

                                        for (def term : params.terms) {
                                            if (!title.isEmpty() && title.contains(term)) { score += 1.8; }
                                            if (!documentName.isEmpty() && documentName.contains(term)) { score += 1.4; }
                                            if (!content.isEmpty() && content.contains(term)) { score += 0.8; }
                                        }

                                        return score;
                                        """,
                                "params", Map.of(
                                        "query", lowerQuery,
                                        "terms", searchTerms
                                )
                        )
                )
        );

        Map<String, Object> request = new HashMap<>();
        request.put("size", limit);
        request.put("track_total_hits", false);
        request.put("query", query);
        request.put("sort", List.of(
                Map.of("_score", "desc"),
                Map.of("updated_at", "desc")
        ));
        return request;
    }

    private void addWildcardClauses(List<Map<String, Object>> shouldClauses,
                                    String value,
                                    double titleBoost,
                                    double documentBoost,
                                    double contentBoost) {
        if (value == null || value.isBlank()) {
            return;
        }

        shouldClauses.add(Map.of("wildcard", Map.of(
                "title_raw", Map.of(
                        "value", "*" + value + "*",
                        "boost", titleBoost
                )
        )));
        shouldClauses.add(Map.of("wildcard", Map.of(
                "document_name_raw", Map.of(
                        "value", "*" + value + "*",
                        "boost", documentBoost
                )
        )));
        shouldClauses.add(Map.of("wildcard", Map.of(
                "content_raw", Map.of(
                        "value", "*" + value + "*",
                        "boost", contentBoost
                )
        )));
    }

    private void addMatchPhraseClauses(List<Map<String, Object>> shouldClauses,
                                       String query,
                                       double titleBoost,
                                       double documentBoost,
                                       double contentBoost) {
        if (query == null || query.isBlank()) {
            return;
        }

        shouldClauses.add(Map.of("match_phrase", Map.of(
                "title", Map.of(
                        "query", query,
                        "boost", titleBoost
                )
        )));
        shouldClauses.add(Map.of("match_phrase", Map.of(
                "document_name", Map.of(
                        "query", query,
                        "boost", documentBoost
                )
        )));
        shouldClauses.add(Map.of("match_phrase", Map.of(
                "content", Map.of(
                        "query", query,
                        "boost", contentBoost
                )
        )));
    }

    @SuppressWarnings("unchecked")
    private List<HybridSearchResult> parseSearchResults(Map<String, Object> response) {
        if (response == null) {
            return List.of();
        }

        Object hitsObject = response.get("hits");
        if (!(hitsObject instanceof Map<?, ?> hitsMap)) {
            return List.of();
        }

        Object hitListObject = hitsMap.get("hits");
        if (!(hitListObject instanceof List<?> hitList)) {
            return List.of();
        }

        List<HybridSearchResult> results = new ArrayList<>();
        for (Object hitObject : hitList) {
            if (!(hitObject instanceof Map<?, ?> hit)) {
                continue;
            }

            Map<String, Object> source = (Map<String, Object>) hit.get("_source");
            if (source == null) {
                continue;
            }

            String id = readString(hit.get("_id"));
            String documentName = readString(source.get("document_name"));
            String title = readString(source.get("title"));
            String content = readString(source.get("content"));
            Map<String, Object> metadata = source.get("metadata") instanceof Map<?, ?> metadataMap
                    ? objectMapper.convertValue(metadataMap, new TypeReference<>() {})
                    : Map.of();
            double keywordScore = hit.get("_score") instanceof Number number ? number.doubleValue() : 0.0;

            results.add(knowledgeChunkStoreService.mapKeywordResult(
                    id,
                    documentName,
                    title,
                    content,
                    metadata,
                    keywordScore
            ));
        }

        return results;
    }

    private String readString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
