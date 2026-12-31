package com.starpivot.mcp.composite;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * composite-mcp：领域服务层的第五个查询包（FR-23）。
 *
 * <p>本进程只做两件事：作为 MCP 服务端暴露复合视图；作为 MCP 客户端调用前四个查询包代取数据。
 * 明确不连接任何业务数据库（架构约束：不直接连数据源），也不做语言理解。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class CompositeMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(CompositeMcpApplication.class, args);
    }

}
