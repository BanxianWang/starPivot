package com.starpivot.mcp.erp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ERP-MCP 服务端启动类
 *
 * <p>独立进程运行，不依赖 starPivot-boot 基座。基座作为 MCP 客户端通过 Streamable HTTP 连接本服务。
 */
@SpringBootApplication
public class ErpMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(ErpMcpApplication.class, args);
    }

}
