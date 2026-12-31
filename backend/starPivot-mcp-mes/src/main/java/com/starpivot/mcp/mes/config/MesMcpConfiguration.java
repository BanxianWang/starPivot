package com.starpivot.mcp.mes.config;

import com.starpivot.mcp.mes.tool.MesQueryTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工具注册。
 *
 * <p>Spring AI 的 {@code ToolCallbackConverterAutoConfiguration} 会自动收集容器里的
 * {@link ToolCallbackProvider}，转成 MCP 的 SyncToolSpecification 暴露给客户端，
 * 因此这里只需声明一个 provider bean，无需手工写注册代码。
 */
@Configuration(proxyBeanMethods = false)
public class MesMcpConfiguration {

    @Bean
    public ToolCallbackProvider mesToolCallbackProvider(MesQueryTools mesQueryTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(mesQueryTools)
                .build();
    }

}
