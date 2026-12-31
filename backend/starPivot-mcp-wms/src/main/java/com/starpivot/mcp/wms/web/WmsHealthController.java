package com.starpivot.mcp.wms.web;

import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 健康检查：给挂载方（基座 / 脚本）一个不经过 MCP 协议的自检入口。
 */
@RestController
@RequestMapping("/health")
public class WmsHealthController {

    private static final List<String> TOOLS = List.of(
            "wms_get_batch_stock",
            "wms_get_batch_history",
            "wms_get_batch_quality_state",
            "wms_query_material_stock");

    private final WmsReadOnlyRepository repository;

    public WmsHealthController(WmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("server", "starPivot-wms-mcp");
        body.put("version", "1.0.0");

        Map<String, Object> database = new LinkedHashMap<>();
        database.put("schema", repository.describeSchema());
        database.put("account", repository.describeAccount());
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("wms_batch", repository.countBatches());
        counts.put("wms_batch_stock", repository.countStocks());
        counts.put("wms_batch_history", repository.countAllHistory());
        counts.put("wms_freeze_record", repository.countFreezes());
        counts.put("wms_key_contract", repository.countKeyContracts());
        counts.put("wms_dirty_log", repository.countDirtyLogs());
        database.put("counts", counts);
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
        body.put("checkedAt", OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        return body;
    }

}
