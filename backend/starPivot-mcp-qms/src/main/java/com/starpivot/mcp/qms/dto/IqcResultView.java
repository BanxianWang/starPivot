package com.starpivot.mcp.qms.dto;

import com.starpivot.mcp.qms.dto.QmsCommonView.CodeValue;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.Quantity;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.dto.QmsCommonView.Source;
import com.starpivot.mcp.qms.dto.QmsCommonView.TimeField;

import java.util.List;

/**
 * {@code qms_get_iqc_result} 的返回结构。
 *
 * <p>硬口径：判定结论与实测值只回显源值；「待定」归一 PENDING 但保留原值；
 * 检验员 / 检验时间 / 抽样数缺失一律 null，不按相邻记录或生产记录推算。
 */
public final class IqcResultView {

    private IqcResultView() {
    }

    public record Result(boolean found, String batchNo, String message, Detail detail) {
    }

    public record Detail(String batchNo, List<Inspection> inspections, int inspectionCount,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         List<ConflictEntry> conflicts, Source source) {
    }

    /** 一张来料检验单。items 为该检验单的全部检验项目。 */
    public record Inspection(String inspectionNo, String inspectionType, String batchNo,
                             String materialCode, String supplierCode, String workOrderNo,
                             Integer stepNo, Quantity lotQty, Quantity sampleQty, CodeValue judgment,
                             String inspector, TimeField inspectionTime, String sourceDocType,
                             String sourceDocNo, String remark, String remarkLanguage,
                             boolean inKeyContract, String keyContractNote, List<Item> items) {
    }

    /**
     * 检验项目。
     *
     * <p>measured_value 是源表字符串（可能形如「10.02」「≤0.05」），本包不转数字、不做单位换算。
     */
    public record Item(String itemId, int seq, String itemName, String specText, String measuredValue,
                       String measuredUnit, String measuredUnitNormalized, CodeValue itemResult,
                       String judgedBy, TimeField itemTime) {
    }

}
