package org.example.config;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 工具配置
 * 在未启用 MCP 或未注册外部工具时，提供空的 ToolCallbackProvider，
 * 保证应用仍可使用本地 methodTools 正常启动。
 */
@Configuration
public class ToolConfig {

    @Bean
    @Primary
    public ToolCallbackProvider toolCallbackProvider() {
        return () -> new ToolCallback[0];
    }
}
