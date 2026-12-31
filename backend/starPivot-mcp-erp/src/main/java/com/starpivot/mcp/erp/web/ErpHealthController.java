package com.starpivot.mcp.erp.web;

import com.starpivot.mcp.erp.dal.ErpReadOnlyRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 健康检查：给启动脚本和运维看的，不走 MCP 协议。
 *
 * <p>故意把「连的是哪个库、用的哪个只读账号、三张核心表各有多少行」一并返回：
 * 端口被旧进程占用、连错库这类问题，看这一屏就能定位（D4/D7 都踩过）。
 */
@RestController
public class ErpHealthController {

    private static final List<String> TOOLS = List.of(
            "erp_query_sales_order", "erp_query_bom", "erp_query_material");

    private final ErpReadOnlyRepository repository;

    @Value("${spring.ai.mcp.server.name:starPivot-erp-mcp}")
    private String serverName;

    @Value("${spring.ai.mcp.server.version:1.0.0}")
    private String version;

    public ErpHealthController(ErpReadOnlyRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> database = new LinkedHashMap<>();
        String status = "UP";
        try {
            database.put("connected", true);
            database.put("schema", repository.describeSchema());
            database.put("account", repository.describeAccount());
            database.put("materials", repository.countMaterials());
            database.put("boms", repository.countBoms());
            database.put("salesOrders", repository.countSalesOrders());
            database.put("registeredDirtyRecords", repository.countDirtyLogs());
        } catch (RuntimeException ex) {
            status = "DEGRADED";
            database.put("connected", false);
            database.put("error", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("server", serverName);
        body.put("version", version);
        // FR-26：四个查询包统一引用同一映射源（starpivot_mdm_mock.mdm_source），sourceId 必须与 MDM-MCP 一致
        java.util.Map<String, Object> mappingSource = new LinkedHashMap<>();
        try {
            java.util.Map<String, Object> mdmRow = repository.mappingSource();
            mappingSource.put("sourceId", mdmRow.get("source_id"));
            mappingSource.put("version", mdmRow.get("version"));
            mappingSource.put("tableCount", mdmRow.get("table_count"));
            mappingSource.put("shared", true);
        } catch (RuntimeException e) {
            mappingSource.put("shared", false);
            mappingSource.put("error", e.getClass().getSimpleName());
        }
        database.put("mappingSource", mappingSource);
        body.put("database", database);
        body.put("toolCount", TOOLS.size());
        body.put("tools", TOOLS);
        return body;
    }

}
