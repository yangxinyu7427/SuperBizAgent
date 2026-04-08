package org.example.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Elasticsearch 配置
 */
@Component
@ConfigurationProperties(prefix = "elasticsearch")
public class ElasticsearchProperties {

    private String url = "http://localhost:9200";
    private String index = "knowledge_chunk";
    private String memoryIndex = "user_memory";
    private int vectorDimensions = 1024;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getIndex() {
        return index;
    }

    public void setIndex(String index) {
        this.index = index;
    }

    public String getMemoryIndex() {
        return memoryIndex;
    }

    public void setMemoryIndex(String memoryIndex) {
        this.memoryIndex = memoryIndex;
    }

    public int getVectorDimensions() {
        return vectorDimensions;
    }

    public void setVectorDimensions(int vectorDimensions) {
        this.vectorDimensions = vectorDimensions;
    }
}
