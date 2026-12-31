package com.starpivot.mcp.qms.config;

import com.starpivot.mcp.qms.tool.QmsQueryTools;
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
 *
 * <p>工具名由 {@code @Tool(name=...)} 决定，统一「系统_动作_对象」全下划线小写，
 * 避免驼峰与点号在网关侧被拒（D7 踩坑记录）。
 */
@Configuration(proxyBeanMethods = false)
public class QmsMcpConfiguration {

    @Bean
    public ToolCallbackProvider qmsToolCallbackProvider(QmsQueryTools qmsQueryTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(qmsQueryTools)
                .build();
    }

}
