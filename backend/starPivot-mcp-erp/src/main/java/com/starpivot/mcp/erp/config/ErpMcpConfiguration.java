package com.starpivot.mcp.erp.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.mcp.erp.tool.ErpQueryTools;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.ServerRequest;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 工具注册。
 *
 * <p>Spring AI 的 {@code ToolCallbackConverterAutoConfiguration} 会自动收集容器里的
 * {@link ToolCallbackProvider}，转成 MCP 的 SyncToolSpecification 暴露给客户端，
 * 因此这里只需声明一个 provider bean，无需手工写注册代码。
 *
 * <p>工具名由 {@code @Tool(name=...)} 决定，不用方法名兜底：方法名带驼峰，而网关侧
 * 对带点的工具名会拒绝（D7 踩坑记录），本包统一使用「系统_动作_对象」全下划线小写。
 */
@Configuration(proxyBeanMethods = false)
public class ErpMcpConfiguration {

    @Bean
    public ToolCallbackProvider erpToolCallbackProvider(ErpQueryTools erpQueryTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(erpQueryTools)
                .build();
    }

    /**
     * T26 / FR-27：覆盖 Spring AI 自动装配的 Streamable HTTP 传输 Bean
     * （自动装配的 bean 带 {@code @ConditionalOnMissingBean}，由本 bean 接管），仅多挂一个
     * contextExtractor：把请求中 {@code X-StarPivot-*} 身份/权限头提取进 McpTransportContext，
     * 工具方法再从 ToolContext → McpSyncServerExchange.transportContext() 读回并做字段级裁剪。
     *
     * <p>其余构造参数与自动装配逐项一致（jsonMapper / mcpEndpoint / keepAliveInterval /
     * disallowDelete），不改变 MCP 协议行为。
     */
    @Bean
    public WebMvcStreamableServerTransportProvider webMvcStreamableServerTransportProvider(
            @Qualifier("mcpServerObjectMapper") ObjectMapper objectMapper,
            McpServerStreamableHttpProperties properties) {
        return WebMvcStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                .mcpEndpoint(properties.getMcpEndpoint())
                .keepAliveInterval(properties.getKeepAliveInterval())
                .disallowDelete(properties.isDisallowDelete())
                .contextExtractor(ErpMcpConfiguration::extractStarPivotHeaders)
                .build();
    }

    /** 只提取 X-StarPivot- 前缀的请求头，键统一小写；无此类头时返回空上下文（工具侧默认拒绝）。 */
    private static McpTransportContext extractStarPivotHeaders(ServerRequest request) {
        Map<String, Object> headers = new HashMap<>();
        request.headers().asHttpHeaders().forEach((name, values) -> {
            if (name != null && name.toLowerCase(Locale.ROOT).startsWith("x-starpivot-")) {
                headers.put(name.toLowerCase(Locale.ROOT), String.join(",", values));
            }
        });
        return McpTransportContext.create(headers);
    }

}
