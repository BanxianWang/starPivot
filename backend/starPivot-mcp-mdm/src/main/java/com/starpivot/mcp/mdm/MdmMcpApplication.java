package com.starpivot.mcp.mdm;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 共享主数据映射（MDM）服务端启动类。
 *
 * <p>独立进程运行，是 starPivot 全局唯一的只读映射源：双编码、单位别名与换算、批号格式、
 * 检验单契约、映射冲突登记。四个查询包不各自维护映射表，统一引用这里读的同一库（FR-26）。
 */
@SpringBootApplication
public class MdmMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(MdmMcpApplication.class, args);
    }

}
