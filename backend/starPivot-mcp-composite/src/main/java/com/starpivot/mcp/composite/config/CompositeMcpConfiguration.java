package com.starpivot.mcp.composite.config;

import com.starpivot.mcp.composite.tool.CompositeQueryTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工具注册：工具名统一「composite_动作_对象」全下划线小写。
 */
@Configuration(proxyBeanMethods = false)
public class CompositeMcpConfiguration {

    @Bean
    public ToolCallbackProvider compositeToolCallbackProvider(CompositeQueryTools compositeQueryTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(compositeQueryTools)
                .build();
    }

}
