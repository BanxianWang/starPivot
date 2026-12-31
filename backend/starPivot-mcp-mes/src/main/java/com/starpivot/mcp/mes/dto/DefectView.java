package com.starpivot.mcp.mes.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code mes.get_wo_defect} 的返回结构：一张工单的不良记录明细与汇总。
 *
 * <p>口径约定：
 * <ul>
 *   <li>缺失一律返回 null，不补 0、不补空串；</li>
 *   <li>时间统一为带偏移的 ISO8601（+08:00），由裸时间推断而来的值同时给出原值并置 inferred 标记；</li>
 *   <li>处置结论只有源系统已写入的值，PENDING 原样返回，不推断为返工或报废；</li>
 *   <li>批次号只做格式识别，识别不了就原样返回并进告警，不做任何猜测或映射。</li>
 * </ul>
 */
public final class DefectView {

    private DefectView() {
    }

    /** 查询结果外壳。工单不存在或参数为空时 found=false，message 说明原因，detail 为 null。 */
    public record Result(
            boolean found,
            String workOrderNo,
            String message,
            Defect detail
    ) {
    }

    /** 一张工单的不良汇总。 */
    public record Defect(
            /**
             * 工单号（大写归一后）。
             */
            String workOrderNo,
            /**
             * 工单主数据里的物料编码，便于回答时把不良挂到具体物料上；源值为空时为 null。
             */
            String materialCode,
            /**
             * 物料描述，原样返回（可能只有中文或只有英文）。
             */
            String materialDescription,
            /**
             * 不良记录条数（= records.size()）。
             */
            int defectRecordCount,
            /**
             * 不良数量合计，只累加非空值；全部为空时为 null。这个数是「不良记录件次」，
             * 不是唯一不良品数，不能直接当作报废或返工数量。
             */
            BigDecimal defectQuantity,
            /**
             * 归一后的计量单位；本工单出现多种单位时为 null 并触发 UNIT_MIXED。
             */
            String quantityUnit,
            /**
             * defect_qty 为 NULL 的记录条数，这些记录未计入合计。
             */
            int quantityMissingCount,
            /**
             * 处置结论为 PENDING 的记录条数。
             */
            int pendingDispositionCount,
            /**
             * 最早一条不良的发现时间（带时区）。
             */
            String firstFoundTime,
            /**
             * 最晚一条不良的发现时间（带时区）。
             */
            String lastFoundTime,
            /**
             * 按不良代码聚合，便于回答「哪类不良最多」。
             */
            List<CodeBucket> codeDistribution,
            /**
             * 按处置结论聚合，PENDING 单独成组。
             */
            List<DispositionBucket> dispositionDistribution,
            /**
             * 逐条不良记录，按 defect_id 升序。
             */
            List<DefectEntry> records,
            /**
             * 代码按规则实时检测出的数据质量问题，必须转述。
             */
            List<WorkOrderView.DataQualityWarning> warnings,
            /**
             * mes_dirty_log 中针对这些不良记录的人工登记项，属已确认的口径缺陷。
             */
            List<WorkOrderView.RegisteredIssue> registeredIssues,
            /**
             * 本次查询的来源信息。
             */
            WorkOrderView.Source source
    ) {
    }

    /** 不良代码维度的小计。 */
    public record CodeBucket(
            String defectCode,
            String defectDescription,
            int recordCount,
            BigDecimal quantity
    ) {
    }

    /** 处置结论维度的小计。 */
    public record DispositionBucket(
            String disposition,
            int recordCount,
            BigDecimal quantity
    ) {
    }

    /** 单条不良记录。 */
    public record DefectEntry(
            String defectId,
            Integer stepNo,
            String operationCode,
            String operationName,
            String workCenter,
            String defectCode,
            String defectDescription,
            /**
             * 不良数量；源值为 NULL 时为 null（不是 0）。
             */
            BigDecimal defectQuantity,
            /**
             * 归一后的单位（件/个/pcs → PCS）；源值为空时为 null。
             */
            String quantityUnit,
            /**
             * 归一前的原始单位，仅在与归一值写法不同时给出，否则为 null。
             */
            String quantityUnitRaw,
            /**
             * 带时区的发现时间；无法解析时原样返回。
             */
            String foundTime,
            /**
             * 推断前的原始时间，仅当由裸时间推断而来时给出。
             */
            String foundTimeRaw,
            /**
             * 时间为按工厂默认时区推断所得。
             */
            boolean foundTimeInferred,
            /**
             * 源系统记录的批次号，原样返回；为空时为 null。
             */
            String batchNo,
            /**
             * 批次号格式识别结果：RECOGNIZED / UNEXPECTED_FORMAT / MISSING / NOT_APPLICABLE。
             */
            String batchNoFormat,
            /**
             * 未关联 QMS 检验单时为 null；此时 inspectionLinked=false。
             */
            String inspectionNo,
            /**
             * 是否已关联检验单（inspection_no 非空）。
             */
            boolean inspectionLinked,
            /**
             * 处置结论，原样返回；源值为空时为 null。
             */
            String disposition,
            /**
             * 处置结论为 PENDING（待定）。
             */
            boolean dispositionPending,
            /**
             * 责任部门，原样返回。
             */
            String ownerDept
    ) {
    }
}
