package com.starpivot.module.ai.service.mcp;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时加载已启用的 MCP 客户端
 *
 * 必须异步且单条容错：某一个 MCP server 没起来，不能让整个基座起不来（FR-39）。
 */
@Slf4j
@Component
public class McpClientBootstrap implements ApplicationRunner {

    @Resource
    private AiMcpClientService mcpClientService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            mcpClientService.loadEnabledClients();
        } catch (Throwable e) {
            log.warn("[run][启用中的 MCP 客户端加载失败，不影响启动]", e);
        }
    }

}
