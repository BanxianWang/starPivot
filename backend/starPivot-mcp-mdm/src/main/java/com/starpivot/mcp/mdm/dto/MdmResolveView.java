package com.starpivot.mcp.mdm.dto;

import com.starpivot.mcp.mdm.dto.MdmCommonView.Conflict;
import com.starpivot.mcp.mdm.dto.MdmCommonView.DataQualityWarning;
import com.starpivot.mcp.mdm.dto.MdmCommonView.Source;

import java.math.BigDecimal;
import java.util.List;

/**
 * 四个解析工具的返回结构。
 *
 * <p>统一信封：tool / status / query / found / message + 本工具的 detail + conflicts + warnings + source。
 * 关键约定：找到就 RESOLVED 并给 canonical 值；两值并存就 CONFLICT 且 conflicts 非空；
 * 找不到就 NOT_FOUND；越界就 OUT_OF_CONTRACT。任何情况下都不返回「默认值」。
 */
public final class MdmResolveView {

    private MdmResolveView() {
    }

    /** 映射源自述（mdm_get_source）。 */
    public record SourceResult(String status, String message, SourceRow detail, List<DataQualityWarning> warnings,
                               Source source) {
    }

    public record SourceRow(String sourceId, String version, String builtAt, int tableCount, String note,
                            java.util.Map<String, Integer> counts) {
    }

    public record MaterialResult(String status, String query, boolean found, String message,
                                 MaterialRow detail, List<Conflict> conflicts,
                                 List<DataQualityWarning> warnings, Source source) {
    }

    /** @param status ACTIVE / DUAL_CODE */
    public record MaterialRow(String materialCode, String materialName, String canonicalUnit, String status,
                              String aliasOf, String sourceSystem, String sourceKey, String note) {
    }

    public record UnitResult(String status, String query, boolean found, String message,
                             UnitRow detail, List<Conflict> conflicts,
                             List<DataQualityWarning> warnings, Source source) {
    }

    /** @param kind CANONICAL / ALIAS / CONVERSION；converted=true 表示数量必须按 factor 换算后才是 canonical 值 */
    public record UnitRow(String unitRaw, String canonicalUnit, String kind, BigDecimal factor,
                          boolean converted, String materialCode, String note) {
    }

    public record BatchResult(String status, String query, boolean found, String message,
                              BatchRow detail, List<Conflict> conflicts,
                              List<DataQualityWarning> warnings, Source source) {
    }

    /** @param formatStatus REGULAR / UNFORMATTED（异形批号原样使用，不做格式归一） */
    public record BatchRow(String batchNo, String materialCode, String formatStatus, String sourceSystem,
                           String sourceKey, String note) {
    }

    public record InspectionResult(String status, String query, boolean found, String message,
                                   InspectionRow detail, List<Conflict> conflicts,
                                   List<DataQualityWarning> warnings, Source source) {
    }

    /** @param contractStatus IN_CONTRACT / OUT_OF_CONTRACT */
    public record InspectionRow(String inspectionNo, String keyType, String ownerSystem, String batchNo,
                                String contractStatus, int present, String note) {
    }

}
