package com.starpivot.mcp.qms.web;

import com.starpivot.mcp.qms.dal.QmsReadOnlyRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 健康检查：只读账号、库名、八张表的行数、工具数。
 *
 * <p>挂基座前用它确认「连的是 QMS mock 库，用的是只读账号」，避免把 MES/WMS 的库当成 QMS。
 */
@RestController
public class QmsHealthController {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final QmsReadOnlyRepository repository;

    public QmsHealthController(QmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> database = new LinkedHashMap<>();
        database.put("schema", repository.describeSchema());
        database.put("account", repository.describeAccount());

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("inspection", repository.countInspections());
        counts.put("inspectionItem", repository.countInspectionItems());
        counts.put("processDefect", repository.countProcessDefects());
        counts.put("ncr", repository.countNcrs());
        counts.put("capa", repository.countCapas());
        counts.put("conflictCatalog", repository.countConflictCatalog());
        counts.put("dirtyLog", repository.countDirtyLogs());
        counts.put("keyContract", repository.countKeyContracts());
        database.put("counts", counts);
        database.put("tables", QmsReadOnlyRepository.tables());

        List<String> tools = List.of("qms_get_iqc_result", "qms_get_process_defect", "qms_get_ncr");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("server", "starPivot-qms-mcp");
        body.put("version", "1.0.0");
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
        body.put("toolCount", tools.size());
        body.put("tools", tools);
        body.put("checkedAt", OffsetDateTime.now(ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        return body;
    }

}
