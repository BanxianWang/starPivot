package com.starpivot.mcp.mdm.config;

import com.starpivot.mcp.mdm.tool.MdmQueryTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工具注册：工具名统一「mdm_动词_对象」全下划线小写（网关拒绝带点的工具名，见 D7 记录）。
 */
@Configuration(proxyBeanMethods = false)
public class MdmMcpConfiguration {

    @Bean
    public ToolCallbackProvider mdmToolCallbackProvider(MdmQueryTools mdmQueryTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(mdmQueryTools)
                .build();
    }

}
