package com.starpivot.mcp.mes.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量健康检查。用于 start-all.ps1 之类的脚本判断进程是否真正就绪，
 * 同时把「连的是哪个库、只读账号是谁、工具是否注册」一次性暴露出来，避免连错库还浑然不知。
 */
@RestController
public class MesHealthController {

    private final JdbcTemplate jdbcTemplate;
    private final String serverName;
    private final String serverVersion;

    public MesHealthController(JdbcTemplate jdbcTemplate,
                               @Value("${spring.ai.mcp.server.name:starPivot-mes-mcp}") String serverName,
                               @Value("${spring.ai.mcp.server.version:unknown}") String serverVersion) {
        this.jdbcTemplate = jdbcTemplate;
        this.serverName = serverName;
        this.serverVersion = serverVersion;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("server", serverName);
        body.put("version", serverVersion);

        Map<String, Object> database = new LinkedHashMap<>();
        try {
            String schema = jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
            String account = jdbcTemplate.queryForObject("SELECT CURRENT_USER()", String.class);
            Integer workOrders = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mes_work_order", Integer.class);
            database.put("connected", true);
            database.put("schema", schema);
            database.put("account", account);
            database.put("mesWorkOrderRows", workOrders);
        } catch (RuntimeException e) {
            database.put("connected", false);
            database.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        // FR-26：四个查询包统一引用同一映射源（starpivot_mdm_mock.mdm_source），sourceId 必须与 MDM-MCP 一致
        java.util.Map<String, Object> mappingSource = new LinkedHashMap<>();
        try {
            java.util.Map<String, Object> mdmRow = jdbcTemplate.queryForMap(
                    "SELECT source_id, version, table_count FROM starpivot_mdm_mock.mdm_source LIMIT 1");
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
        // 工具名与 MesQueryTools 的 @Tool(name) 保持一致：网关拒绝带点的工具名（见 D7 记录）
        // D9：新增 mes_list_work_orders（工单候选枚举），工具共 5 个。
        List<String> tools = List.of(
                "mes_list_work_orders",
                "mes_get_work_order",
                "mes_get_wo_routing",
                "mes_get_wo_report",
                "mes_get_wo_defect");
        body.put("toolCount", tools.size());
        body.put("tools", tools);
        return body;
    }

}
