package com.starpivot.mcp.mdm.web;

import com.starpivot.mcp.mdm.dal.MdmReadOnlyRepository;
import com.starpivot.mcp.mdm.dal.Rows;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 健康检查：映射源标识/版本/行数 + 工具清单 + 映射源可达性。
 * 四个查询包的 /health.mappingSource 读的是同一行，sourceId 必须与本服务一致。
 */
@RestController
@RequestMapping("/health")
public class MdmHealthController {

    private static final List<String> TOOLS = List.of(
            "mdm_get_source",
            "mdm_resolve_material",
            "mdm_resolve_unit",
            "mdm_resolve_batch_no",
            "mdm_resolve_inspection_no");

    private final MdmReadOnlyRepository repository;

    public MdmHealthController(MdmReadOnlyRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("server", "starPivot-mcp-mdm");
        body.put("version", "1.0.0");

        Map<String, Object> database = new LinkedHashMap<>();
        try {
            database.put("schema", repository.describeSchema());
            database.put("account", repository.describeAccount());
            database.put("counts", repository.counts());
            Optional<Rows.SourceRow> source = repository.findSource();
            Map<String, Object> mappingSource = new LinkedHashMap<>();
            mappingSource.put("sourceId", source.map(Rows.SourceRow::sourceId).orElse(null));
            mappingSource.put("version", source.map(Rows.SourceRow::version).orElse(null));
            mappingSource.put("builtAt", source.map(Rows.SourceRow::builtAt).orElse(null));
            mappingSource.put("tableCount", source.map(Rows.SourceRow::tableCount).orElse(0));
            database.put("mappingSource", mappingSource);
            database.put("connected", true);
        } catch (RuntimeException e) {
            database.put("connected", false);
            database.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        body.put("database", database);
        body.put("toolCount", TOOLS.size());
        body.put("tools", TOOLS);
        body.put("checkedAt", OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        return body;
    }

}
