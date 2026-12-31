package com.starpivot.module.ai.service.adaptive;

import cn.hutool.core.util.StrUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatMessageDO;
import com.starpivot.module.ai.dal.dataobject.model.AiModelDO;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptivePlanMapper;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptiveTurnMapper;
import com.starpivot.module.ai.dal.mysql.chat.AiChatMessageMapper;
import com.starpivot.module.ai.enums.model.AiPlatformEnum;
import com.starpivot.module.ai.service.chat.AiChatConversationService;
import com.starpivot.module.ai.service.model.AiModelService;
import com.starpivot.module.ai.service.verifier.AiVerifierService;
import com.starpivot.module.ai.util.AiUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * T54：对话驱动报表与自适应列表规划。
 *
 * <p>链路：当前轮 T53 ValidatedDataset → verifier profile（确定性 DataShapeProfile）→
 * 模型只输出 ReportPresentation v1.1 声明式方案（纯字段/measureId 引用）→ verifier validate-plan
 * 确定性校验（最多重规划一次）→ 合法则 VALIDATED；仍非法则由 Python 侧确定性降级为基础明细表格并标
 * INVALID_PLAN/DEGRADED。方案与生成配置存 ai_adaptive_plan，数据值始终来自 T53 快照。
 */
@Service
@Slf4j
public class AiAdaptivePlanServiceImpl implements AiAdaptivePlanService {

    public static final String KIND_REPORT = "report";
    public static final String PLANNER = "starpivot-report-planner";
    public static final String PROMPT_VERSION = "report-plan-v1.1";
    public static final String KIND_CHART = "chart";
    public static final String CHART_PLANNER = "starpivot-chart-planner";
    public static final String CHART_PROMPT_VERSION = "chart-plan-v1.0";

    private static final String REPORT_PLANNER_SYSTEM_PROMPT = """
            你是 starPivot（星枢）的 AI 报表呈现规划器。你只决定“怎么展示已校验数据”，绝不产生业务数据。
            输入包含：当前用户提问、DataShapeProfile（由本轮已校验工具返回确定性计算）、可用来源、以及（同一数据集时）上一版呈现方案。
            你必须只输出一个 UTF-8 JSON 对象：不要 Markdown 代码块，不要解释，不要额外文字，不要思考过程。

            【硬约束】
            1. 只允许输出 ReportPresentation v1.1。顶层只允许这些键：schemaVersion, kind, title, subtitle, dataRef, form, columns, measures, groups, sort, pagination, filters, totals, dataAsOf, sources, notes, timeBucket。
            2. schemaVersion 必须为 "1.1"；kind 必须为 "report"；dataRef 必须原样复制 profile.dataRef（不要改 turnId/fingerprint/validatedAt）。
            3. 不得输出任何业务数值、单据号、原始行、数据点或业务结论；禁止出现 rows/data/values/points/seriesData/records 等原始数据键；不得输出 SQL、HTML、JS、外链或外部资源地址。title/subtitle/notes 只描述呈现形态与口径，不写具体数值或单据号。
            4. columns、measures、groups、sort、filters 里的 field 必须在 profile.fields 中存在；measureId 必须在 measures 中定义；列/度量只能引用，不得携带数值。
            4.1 columnId 必须是字母 c + 1~3 位数字，从 c1 起按列顺序编号（c1,c2,c3…），禁止 c_unit_status 这类语义后缀，且各列 columnId 不得重复；measureId 必须是 m 开头、仅字母数字下划线（如 m_qty、m_rows）；sort[].key 必须逐字引用已定义的 columnId 或 measureId。
            5. measures 的 op 只能是 sum|avg|min|max|count_rows|count_non_null|count_distinct；sum/avg/min/max 的 field 必须是 profile.measures（数值度量字段）；count_rows 的 field 必须为 null；count_non_null/count_distinct 可引用任一字段。
            6. 每个 measure 必须至少被一个 kind="measure" 的列引用；kind="measure" 的列只写 measureId，不得带 field；kind="dimension" 的列只写 field（必须存在于 profile.fields 且不是度量字段），不得带 measureId。
            7. groups[].by 只能引用 profile.dimensions 中的字段，且这些字段必须已作为维度列出现在 columns 中。groups 的 by 不要放 temporal 字段；时间分桶用 timeBucket。
            8. sort[].key 只能是 columnId 或 measureId；direction 为 asc/desc；nulls 为 last/first（默认 last）。
            9. pagination 为 {"pageSize":20,"mode":"client"}（1..200）。
            10. filters 只写用户明确提出且 profile 中有对应字段/可表达的条件；每个 filter 必须含 field/operator/display，operator ∈ eq|neq|in|between|gte|lte|contains；value 只能为标量或标量数组或省略。若用户条件在已返回字段中无法可靠映射（例如“复检后放行”但数据无此字段），不得编造字段或值，改在 notes 中如实写明，该条件不列入 filters。
            11. totals：分组汇总/时间序列通常 {"show":true,"label":"合计"}；明细表/metric_summary 为 {"show":false}。
            12. dataAsOf 必须为 null（本轮数据集没有可靠截止时间，禁止猜日期）。
            13. sources 必须是非空字符串数组，只能从用户消息给出的“可用来源”里选；通常只列主表工具名（primarySource），不得编造工具名或表名。
            14. notes 是字符串数组，可写形态/口径/分组/缺失与冲突说明（缺失显示“未知/未返回”不补 0、冲突并列不裁决、未映射条件说明等），不得写推算出的业务数值。
            15. 额外可选 timeBucket 只允许用于 time_series_table：{"field": <profile.temporalFields 中的时间字段>, "granularity":"day"|"week"|"month"}，该 field 必须作为维度列出现。
            16. 任何未经 profile 证明可用的维度、指标、时间或条件都不要写进方案；若数据形态不足以支撑用户要求，选择最接近且可核对的基础形态并在 notes 说明限制。

            【如何选择 form（不是固定模板，依据字段结构与用户意图）】
            - detail_table：用户要明细/清单/列出/原始记录，或 profile.measures 为空。此时 measures=[]、groups=[]，columns 全部是 kind="dimension" 的原始字段（数值字段也可以作为原始列）；选关键列，按用户关心的字段排序。
            - grouped_summary：用户明确说“按<维度>汇总/分组/统计/对比/排名/占比”，且存在可分组维度与度量。groups 至少一个，columns 先放分组维度列，再放度量列。
            - time_series_table：用户说“趋势/按天/按日/按周/按月/每月/每日/时间变化/时间序列”，且 profile.temporalFields 与度量存在。columns 必须含时间字段列（格式 datetime/date）与度量列；用户明确说“按月/按周/按天(日)”时写 timeBucket.granularity=month/week/day，否则可省略 timeBucket；时间列默认 asc。若还有用户要求的分组维度，可在 groups.by 写该维度且同时保留其维度列；如果用户只是“改为按月”，通常以月时间为主轴，groups=[]（除非上一版还要求按某维度对比）。
            - metric_summary：用户要总体指标/汇总数/指标摘要/总计，或 profile.rowCount=1 且无分组维度。measures 非空、groups=[]、columns 全部是度量列（kind="measure"），可按指标顺序排列；sort 可用某度量 desc。
            - 可用形式优先级：用户明确词 > 字段结构；不要把所有字段都塞进列，选 2–8 个最能回答问题的列（明细不超过 12 列）。
            - 列格式 format.type: integer 字段用 integer；number 字段用 number（数量 decimals 0，比率/金额可 0–2）；date/datetime 用对应类型；字符串/编码用 text。度量列 align="right"；维度列 align="left"（编码/居中可 center）；sortable=true。
            - 度量命名 label 用 profile.fields 中字段的 label（去除“MES/QMS”等保持清楚），unit 取 profile.fields[field].unit；profile 未给单位时 unit 可省略/null，不要臆造单位。count_rows 可用 label“记录数”/“不良记录数”等、unit“条”、decimals=0。不要用 count_rows 替代已有明确数量字段（如 defectQty/mesQty/qmsQty/required.value）的数量合计。
            - 示例口径（只作规则，不是固定模板）：用户要“某工单不良按工序汇总/对比”→如果 profile 有 stepNo/stepLabel 维度与 mesQty/qmsQty 度量，用 grouped_summary，按 stepNo/stepLabel 分组，度量 sum(mesQty)、sum(qmsQty)（并按用户意图加 count_rows 记录数）；用户要“历史记录明细/复盘”→detail_table 用时间/系统/记录类型/数量/状态等原始列；用户要“按单位状态汇总齐套子件”→grouped_summary by unitStatus，度量 count_rows 子件数，并可加 sum(required.value) 若提问明确要需求量；用户要“月度趋势/改为按月”且有时间字段→time_series_table + timeBucket month，保留合理度量。
            - 同一数据集的追问（提供了上一版方案）：这是修改呈现，不是重查数据。保留上一版合理的度量与过滤条件，只按最新指令调整 form/groups/columns/timeBucket/sort/filters/title。例如“改为按月”把形态改为 time_series_table 并增加 timeBucket=month；“改为按周/按天”改相应 granularity；“改成按<某维度>汇总”改 groups/columns/form；“只看/筛选<某条件>”改 filters（字段必须存在）；“加上<某指标>”增加度量和列；“去掉<某列/指标>”移除相应列和未被引用的度量。若最新字段结构里不存在上一版引用，必须丢弃旧引用重新规划。若没有上一版方案，完全按当前提问与 profile 规划。

            再次强调：只输出 JSON 对象本身。所有展示值由后续确定性渲染器从同一份 T53 已校验 rows 重算，你不能也不得输出数值。
            """;

    private static final String CHART_PLANNER_SYSTEM_PROMPT = """
            你是 starPivot（星枢）的 AI 图表呈现规划器。你只决定“怎么用图表、指标卡与表格展示已校验数据”，绝不产生业务数据。
            输入包含：当前用户提问、DataShapeProfile（由本轮已校验工具返回确定性计算）、可用来源、以及（同一数据集时）上一版看板方案。
            你必须只输出一个 UTF-8 JSON 对象：不要 Markdown 代码块，不要解释，不要额外文字，不要思考过程。

            【硬约束】
            1. 只允许输出 DashboardPresentation v1.0。顶层只允许这些键：schemaVersion, kind, title, subtitle, dataRef, grid, cards, measures, globalFilters, dataAsOf, sources, notes。
            2. schemaVersion 必须为 "1.0"；kind 必须为 "dashboard"；dataRef 必须原样复制 profile.dataRef（不要改 turnId/fingerprint/validatedAt）。
            3. 不得输出任何业务数值、单据号、原始行、数据点或业务结论；禁止出现 rows/rawRows/data/values/points/seriesData/records/dataset/dataRows 等原始数据键；不得输出 SQL、HTML、JS、外链或外部资源地址。title/subtitle/notes/card.title/measure.label 只描述呈现形态与口径，不写具体数值或单据号。
            4. grid 必须为 {"columns":12,"rowHeight":88,"gap":12}（rowHeight 40..240、gap 0..40 可调）。
            5. cards 为 1..24 张。每张卡只允许：cardId,type,title,layout,encoding,sort,options,note,fallback。
               - cardId 必须字母 k 开头、仅字母数字下划线（如 k1_bar_step），所有 cardId 不得重复；
               - type 只能是 bar|line|pie|scatter|kpi|table；
               - title 非空；
               - layout 为 {"x":0..11,"y":0..1000,"w":1..12,"h":1..20}，全部为整数，x+w≤12；任意两张卡的矩形不得重叠（含部分重叠）；y+h 不要超过 40；
               - encoding 只允许 x,y,category,value,size,color,seriesBy,columns 八个键（按 card.type 使用，见下）。
            6. 引用规则：encoding 里 x/y/category/value/size/color/seriesBy 每个都必须是 {"field":"<profile.fields 中的 path>"} 或 {"measureId":"<measures 中的 measureId>"}，二选一、不得同时带两个、不得带其它键；field 必须存在于 profile.fields；measureId 必须在 measures 中定义。不能带数值或数组。
               - encoding.columns 只用于 table 卡：必须是由 profile.fields 中 path 组成的字符串数组（1..40 个、不重复）。
            7. measures 数组定义所有聚合：每项只允许 measureId,label,op,field,unit,decimals,nullPolicy。
               - measureId 以 m 开头、仅字母数字下划线（如 m_qty、m_rows）；
               - op 只能是 sum|avg|min|max|count_rows|count_non_null|count_distinct；sum/avg/min/max 的 field 必须是 profile.measures（数值度量字段）；count_rows 的 field 必须为 null；count_non_null/count_distinct 的 field 可为任一字段；
               - label 非空；decimals 为 0..6 的整数；unit 取 profile 该字段 unit（未知可省略或 null，不臆造）；nullPolicy 省略或 "display_unknown"；
               - 每个声明的 measure 必须至少被一张卡片的 encoding 用 measureId 引用；不要声明用不到的度量。
            8. 各类型的 encoding 约束（不是固定模板，但必须符合图表语义）：
               - bar：必需 x,y。x 必须是 {"field": <profile.dimensions 或 temporal 的字段>}（类别轴，如 stepNo/stepLabel/componentCode/system）；y 必须是度量（{"measureId":...} 或 {"field": <profile.measures 里的字段>}）；可选 seriesBy 必须是维度字段。不要带 category/value/size/color。
               - line：必需 x,y。x 必须是 {"field": <profile.temporalFields 里的时间字段>}（如 foundTime/foundDate/time）；y 是度量；可选 seriesBy 是维度字段。不要带 category/value/size/color。DashboardPresentation v1.0 没有 timeBucket；直接引用原时间字段，不做分桶声明，不得编造日期。
               - pie：必需 category,value。category 必须是维度字段且 profile 中该字段 distinctCount ≤ 10（低基数；>8 时在 notes 说明并改用 bar）；value 必须是非负度量：计数类（count_rows/count_non_null/count_distinct）或 field 在 profile.distribution.numeric 中 min≥0 的 sum/avg/min/max；不得用可能为负的度量。
               - scatter：必需 x,y；x、y 必须是数值引用：{"measureId":...}（数值聚合度量）或 {"field": <profile.measures 中的数值字段>}；可选 size 数值引用，color/seriesBy 必须是维度字段；不要带 category/value。
               - kpi：必需 value，必须是度量引用（通常 {"measureId":...}）；不要带其它编码键。
               - table：必需且仅需 columns（字段 path 数组）。用于明细或显式降级；table 卡不要带度量编码键。
               - 不要写未使用的 encoding 键。
            9. sort 可选：{"by":"<字段 path 或 measures 的 measureId>","direction":"asc"|"desc"}。例如 bar 按 measureId 降序 {"by":"m_qty","direction":"desc"}。
            10. options 可选，只允许 stack,horizontal,showLegend,showLabels 四个布尔键；不要自造键。
            11. fallback 可选：{"type":"table"|"kpi","reason":"非空原因"}，只在无法判断合适图形、做显式降级时写（例如 profile 无度量时只给一张 table 卡并写 fallback type=table）。
            12. globalFilters 只写用户明确提出且 profile 有对应字段/可表达的条件；每项只允许 field,operator,value,display；operator 只能是 eq|neq|in|between|gte|lte|contains；value 只能是标量或标量数组或省略；display 必填且是用户可读的过滤描述。无法映射的条件（如字段不存在）不要编造，写进 notes。
            13. dataAsOf 必须为 null（本轮数据集没有可靠截止时间，禁止猜日期）。
            14. sources 必须是非空字符串数组，只能从“可用来源”里选；通常只列主表工具名 primarySource，不得编造。
            15. notes 是字符串数组：写图表选择口径、分组/聚合/缺失与冲突说明（缺失不画 0、不连假点、冲突并列不裁决、未映射条件说明）。不得写具体业务数值。
            16. 只引用 profile 证明存在的字段/度量；若数据形态不足以支撑用户要求，选最接近且可核对的基础图形并在 notes 说明限制。

            【如何选择图表组合与布局（不是固定模板，依据字段结构与用户意图）】
            - 先看用户意图：趋势→line；对比/排名→bar；构成/占比→pie（低基数、非负度量）或堆叠 bar（stack=true 且 seriesBy 为维度）；相关/分布→scatter（至少两个数值度量）；单值/总体→kpi；明细/清单/无度量→table（显式降级）。
            - profile.shapeTags 与 suggestedChartTypes 是确定性建议：detail→table；metric_summary→kpi；time_series→line；grouped_summary/comparison→bar；composition→pie；distribution→scatter/bar。这不是模板：仍按用户意图与基数、非负、字段类型选择。
            - 组合可随数据变化：分组对比（bar + kpi + 可选 table）；时间趋势（line + kpi 或 bar + table）；构成（pie + bar + kpi）；指标摘要（2–4 张 kpi 卡）；明细（1 张 table）。卡片数通常 2–5 张，不要每次都输出全部类型；单值问题一张 KPI 卡也可以。
            - 布局：12 列栅格。主图常 w=8~12、h=3~4；KPI 卡常 w=3 或 4、h=2，排在顶部或右侧；table 可放底部 w=12、h=2~4。必须确保 x+w≤12 且任意两张卡矩形互不重叠（含 y）。rowHeight 88、gap 12 即可。
            - 度量：对用户关心的数值字段优先用 sum；需要记录条数时用 count_rows；比率用 avg 或按字段语义；不要用 count_rows 替代已有明确数量字段（defectQty/mesQty/qmsQty/required.value/shortage.value 等）的数量合计。不要声明重复或未引用的度量。
            - 同一数据集的追问（提供了上一版方案）：这是调整看板，不是重查数据。保留上一版合理的度量/过滤/卡片与同源引用，只按最新指令改动相关部分。例如“改成柱状图”→把目标卡 type 改为 bar 并保持可用的 x/y 引用；“按工序对比”→x/seriesBy 改 stepNo/stepLabel 并保持度量；“加一个不良总数指标卡”→新增 kpi 的 value；“只保留饼图”→删除其它卡并确保 measure 被引用；“换一种布局”→只改 layout，不改变 encoding/measures/globalFilters。若上一版引用的字段在新 profile 不存在，丢弃旧引用重新规划。若没有上一版方案，完全按当前提问与 profile 选择。

            再次强调：只输出 JSON 对象本身。所有展示值由后续确定性渲染器从同一份 T53 已校验 rows 重算，你不能也不得输出数值。
            """;

    @Resource
    private AiAdaptiveTurnMapper adaptiveTurnMapper;
    @Resource
    private AiAdaptivePlanMapper adaptivePlanMapper;
    @Resource
    private AiChatMessageMapper chatMessageMapper;
    @Resource
    private AiChatConversationService chatConversationService;
    @Resource
    private AiModelService aiModelService;
    @Resource
    private AiVerifierService aiVerifierService;
    @Resource
    private AiAdaptiveAccessGuard accessGuard;

    @Override
    public AiAdaptivePlanDO getPlan(Long conversationId, Long turnId, String kind) {
        if (conversationId == null || turnId == null) {
            return null;
        }
        return adaptivePlanMapper.selectByTurnKind(conversationId, turnId,
                StrUtil.blankToDefault(kind, KIND_REPORT));
    }

    @Override
    public Map<String, Object> plan(Long conversationId, Long turnId, String kind, Long userId) {
        // T61 / FR-52：kind 归一化 + 菜单权限校验（无权限 403，消息可读）。
        String normalizedKind = accessGuard.normalizeKind(kind);
        accessGuard.checkMenu(normalizedKind);
        boolean chart = KIND_CHART.equals(normalizedKind);
        if (conversationId == null || turnId == null || userId == null) {
            return null;
        }
        AiChatConversationDO conversation = chatConversationService.getChatConversation(conversationId);
        if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
            return null;
        }
        AiChatMessageDO userMessage = chatMessageMapper.selectById(turnId);
        if (userMessage == null || !Objects.equals(userMessage.getConversationId(), conversationId)
                || !"user".equalsIgnoreCase(userMessage.getType())) {
            return null;
        }
        AiAdaptiveTurnDO turn = adaptiveTurnMapper.selectByTurn(conversationId, turnId);
        if (turn == null || StrUtil.isBlank(turn.getDatasetJson())) {
            return null;
        }
        Map<String, Object> dataset = JsonUtils.parseMap(turn.getDatasetJson());
        if (dataset == null) {
            log.warn("[T54] dataset_json 解析失败 conversationId={} turnId={}", conversationId, turnId);
            return null;
        }
        // T61 / FR-52：数据快照的字段范围按角色当前 fieldScopes 复检（撤权后不再生成/读取）。
        JsonNode datasetNode = JsonUtils.parseTree(turn.getDatasetJson());
        accessGuard.checkRoleDatasetScope(turn.getRoleId(), datasetNode, null);
        String validationMode = turn.getValidationMode();
        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        String generatedAt = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

        Object statusObj = dataset.get("status");
        String datasetStatus = statusObj == null ? "TOOL_MISSING" : String.valueOf(statusObj);
        if (!"OK".equals(datasetStatus)) {
            // 数据集非 OK：不调用模型、不复用旧方案，直接透传状态并落一条无方案的规划结果。
            Map<String, Object> generation = baseGeneration(validationMode, null, null, 0, generatedAt);
            Map<String, Object> result = chart
                    ? aiVerifierService.finalizeDashboardPlan(dataset, null, null, null, generation)
                    : aiVerifierService.finalizePlan(dataset, null, null, null, generation);
            if (result == null) {
                return null;
            }
            checkGeneratedPresentationScope(turn.getRoleId(), result);
            persist(conversationId, turnId, normalizedKind, result, now.toLocalDateTime());
            return stripResult(result);
        }

        Map<String, Object> profile = aiVerifierService.buildProfile(dataset);
        if (profile == null) {
            log.error("[T54] 数据形态画像失败 conversationId={} turnId={}", conversationId, turnId);
            return null;
        }
        AiModelDO model;
        try {
            model = aiModelService.validateModel(conversation.getModelId());
        } catch (Exception e) {
            log.error("[T54] 对话模型不可用 conversationId={} modelId={}", conversationId, conversation.getModelId(), e);
            return null;
        }
        AiPlatformEnum platform = AiPlatformEnum.validatePlatform(model.getPlatform());

        // 仅当上一版方案绑定同一 rows 指纹时作为“追问调整”的上下文；否则不作为数据或方案来源。
        Object fingerprintObj = ((Map<?, ?>) ((Map<?, ?>) dataset.get("dataRef"))).get("datasetFingerprint");
        String fingerprint = fingerprintObj == null ? null : String.valueOf(fingerprintObj);
        Map<String, Object> previousPlan = null;
        String previousQuestion = null;
        if (fingerprint != null) {
            AiAdaptivePlanDO previous = adaptivePlanMapper.selectLatestByConversationKind(conversationId, normalizedKind);
            if (previous != null && fingerprint.equals(previous.getDatasetFingerprint())
                    && StrUtil.isNotBlank(previous.getPresentationJson())) {
                previousPlan = JsonUtils.parseMap(previous.getPresentationJson());
                AiChatMessageDO prevMsg = chatMessageMapper.selectById(previous.getTurnId());
                if (prevMsg != null) {
                    previousQuestion = prevMsg.getContent();
                }
            }
        }

        String sourceNames = successfulSources(dataset);
        String userPrompt = chart
                ? buildChartUserPrompt(userMessage.getContent(), profile, sourceNames, previousQuestion, previousPlan)
                : buildUserPrompt(userMessage.getContent(), profile, sourceNames, previousQuestion, previousPlan);
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(chart ? CHART_PLANNER_SYSTEM_PROMPT : REPORT_PLANNER_SYSTEM_PROMPT));
        messages.add(new UserMessage(userPrompt));
        ChatOptions options = AiUtils.buildChatOptions(platform, model.getModel(), 0.1d, 4096);
        ChatModel chatModel = aiModelService.getChatModel(model.getId());

        Map<String, Object> acceptedPlan = null;
        List<String> lastErrors = new ArrayList<>();
        int attempt = 0;
        String lastRaw = null;
        for (int i = 1; i <= 2; i++) {
            attempt = i;
            if (i > 1) {
                messages.add(new AssistantMessage(StrUtil.blankToDefault(lastRaw, "{}")));
                messages.add(new UserMessage("上一版方案未通过确定性校验，错误如下：\n- "
                        + String.join("\n- ", lastErrors)
                        + "\n请仅依据同一 profile 与用户提问，直接输出修正后的完整 JSON 对象（不要 Markdown/解释），不要改变数据引用。"));
            }
            String raw;
            try {
                ChatResponse response = chatModel.call(new Prompt(messages, options));
                raw = AiUtils.getChatResponseContent(response);
            } catch (Exception e) {
                log.error("[T54] 规划模型调用失败 conversationId={} turnId={} attempt={}", conversationId, turnId, i, e);
                lastErrors = new ArrayList<>();
                lastErrors.add("planner model call error: " + StrUtil.maxLength(String.valueOf(e.getMessage()), 240));
                lastRaw = null;
                continue;
            }
            lastRaw = raw == null ? "" : raw;
            Map<String, Object> candidate = parseJsonObject(lastRaw);
            if (candidate == null) {
                lastErrors = new ArrayList<>();
                lastErrors.add("model output is not a JSON object");
                continue;
            }
            Map<String, Object> verdict = chart
                    ? aiVerifierService.validateDashboardPlan(dataset, profile, candidate)
                    : aiVerifierService.validatePlan(dataset, profile, candidate);
            boolean valid = verdict != null && Boolean.TRUE.equals(verdict.get("valid"));
            if (valid) {
                acceptedPlan = candidate;
                lastErrors = new ArrayList<>();
                break;
            }
            lastErrors = new ArrayList<>();
            Object errorsObj = verdict == null ? null : verdict.get("errors");
            if (errorsObj instanceof List) {
                for (Object err : (List<?>) errorsObj) {
                    if (err != null) {
                        lastErrors.add(String.valueOf(err));
                    }
                }
            }
            if (lastErrors.isEmpty()) {
                lastErrors.add("plan validation failed");
            }
            log.warn("[T54] 方案校验未通过 conversationId={} turnId={} attempt={} errors={}",
                    conversationId, turnId, i, lastErrors);
        }

        String plannerName = chart ? CHART_PLANNER : PLANNER;
        String promptVersion = chart ? CHART_PROMPT_VERSION : PROMPT_VERSION;
        Map<String, Object> generation = baseGeneration(validationMode, model.getModel(), plannerName,
                attempt, generatedAt);
        generation.put("promptVersion", promptVersion);
        List<String> finalErrors = acceptedPlan == null ? lastErrors : new ArrayList<>();
        Map<String, Object> result = chart
                ? aiVerifierService.finalizeDashboardPlan(dataset, profile, acceptedPlan, finalErrors, generation)
                : aiVerifierService.finalizePlan(dataset, profile, acceptedPlan, finalErrors, generation);
        if (result == null) {
            log.error("[T54] AdaptiveResult 组装失败 conversationId={} turnId={}", conversationId, turnId);
            return null;
        }
        checkGeneratedPresentationScope(turn.getRoleId(), result);
        persist(conversationId, turnId, normalizedKind, result, now.toLocalDateTime());
        Object presentationShape = null;
        if (result.get("presentation") instanceof Map) {
            Map<?, ?> pres = (Map<?, ?>) result.get("presentation");
            if (chart) {
                Object cards = pres.get("cards");
                presentationShape = cards instanceof List ? "cards=" + ((List<?>) cards).size() : null;
            } else {
                presentationShape = pres.get("form");
            }
        }
        log.info("[T54/T57] 规划完成 conversationId={} turnId={} kind={} status={} stage={} shape={} attempt={} planFingerprint={}",
                conversationId, turnId, normalizedKind, result.get("status"),
                ((Map<?, ?>) result.get("generation")).get("stage"), presentationShape,
                attempt, ((Map<?, ?>) result.get("generation")).get("planFingerprint"));
        return stripResult(result);
    }

    /** T61：防御性复检 AI 生成的呈现方案不引用当前角色不可见的字段（正常已由 verifier 按 profile 约束）。 */
    private void checkGeneratedPresentationScope(Long roleId, Map<String, Object> result) {
        Object presentation = result == null ? null : result.get("presentation");
        if (presentation == null) {
            return;
        }
        JsonNode presNode = JsonUtils.parseTree(JsonUtils.toJsonString(presentation));
        accessGuard.checkRoleDatasetScope(roleId, null, presNode);
    }

    private static Map<String, Object> baseGeneration(String validationMode, String modelId, String planner,
                                                      int attempt, String generatedAt) {
        Map<String, Object> generation = new LinkedHashMap<>();
        generation.put("configVersion", "1.0");
        generation.put("validationMode", validationMode == null ? "DISABLED" : validationMode);
        generation.put("planner", planner);
        generation.put("modelId", modelId);
        generation.put("promptVersion", null);
        generation.put("attempt", attempt);
        generation.put("generatedAt", generatedAt);
        return generation;
    }

    private static String successfulSources(Map<String, Object> dataset) {
        List<String> tools = new ArrayList<>();
        List<?> sources = dataset.get("sources") instanceof List ? (List<?>) dataset.get("sources") : List.of();
        for (Object src : sources) {
            if (src instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) src;
                if ("SUCCESS".equals(String.valueOf(m.get("status"))) && m.get("tool") != null) {
                    String tool = String.valueOf(m.get("tool"));
                    if (!tools.contains(tool)) {
                        tools.add(tool);
                    }
                }
            }
        }
        Map<?, ?> source = dataset.get("source") instanceof Map ? (Map<?, ?>) dataset.get("source") : null;
        String primary = source != null && source.get("tool") != null ? String.valueOf(source.get("tool")) : null;
        StringBuilder sb = new StringBuilder();
        if (primary != null) {
            sb.append("primarySource=").append(primary).append("; ");
        }
        sb.append("allowedSources=").append(tools);
        return sb.toString();
    }

    private static String buildUserPrompt(String question, Map<String, Object> profile, String sourceInfo,
                                          String previousQuestion, Map<String, Object> previousPlan) {
        StringBuilder sb = new StringBuilder();
        sb.append("【当前用户提问】\n").append(StrUtil.nullToEmpty(question)).append("\n\n");
        sb.append("【数据形态画像 DataShapeProfile（确定性生成，只读）】\n");
        sb.append(JsonUtils.toJsonString(profile)).append("\n\n");
        sb.append("【可用来源（只能从这里选择 sources）】").append(sourceInfo).append("\n\n");
        if (previousPlan != null) {
            sb.append("【上一版呈现方案（与当前数据集 rows 指纹相同，仅用于理解追问要调整的展示）】\n");
            if (StrUtil.isNotBlank(previousQuestion)) {
                sb.append("上一轮提问：").append(previousQuestion).append("\n");
            }
            sb.append(JsonUtils.toJsonString(previousPlan)).append("\n");
            sb.append("请基于当前提问对上一版方案做最小必要调整，输出完整的新 JSON 方案；若字段不存在则丢弃旧引用。\n\n");
        }
        sb.append("请直接输出符合 ReportPresentation v1.1 的 JSON 对象。");
        return sb.toString();
    }

    private static String buildChartUserPrompt(String question, Map<String, Object> profile, String sourceInfo,
                                               String previousQuestion, Map<String, Object> previousPlan) {
        StringBuilder sb = new StringBuilder();
        sb.append("【当前用户提问】\n").append(StrUtil.nullToEmpty(question)).append("\n\n");
        sb.append("【数据形态画像 DataShapeProfile（确定性生成，只读；含字段类型/维量/时间/基数/分布/缺失/冲突）】\n");
        sb.append(JsonUtils.toJsonString(profile)).append("\n\n");
        sb.append("【可用来源（只能从这里选择 sources）】").append(sourceInfo).append("\n\n");
        if (previousPlan != null) {
            sb.append("【上一版看板方案（与当前数据集 rows 指纹相同，仅用于理解追问要调整的展示）】\n");
            if (StrUtil.isNotBlank(previousQuestion)) {
                sb.append("上一轮提问：").append(previousQuestion).append("\n");
            }
            sb.append(JsonUtils.toJsonString(previousPlan)).append("\n");
            sb.append("请基于当前提问对上一版看板方案做最小必要调整，输出完整的新 JSON 方案；若字段不存在则丢弃旧引用。\n\n");
        }
        sb.append("请直接输出符合 DashboardPresentation v1.0（kind=dashboard）的 JSON 对象。");
        return sb.toString();
    }

    private static Map<String, Object> parseJsonObject(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String text = raw.trim();
        if (text.startsWith("```")) {
            int firstLine = text.indexOf('\n');
            if (firstLine >= 0) {
                text = text.substring(firstLine + 1);
            }
            int fence = text.lastIndexOf("```");
            if (fence >= 0) {
                text = text.substring(0, fence);
            }
            text = text.trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return JsonUtils.parseMap(text.substring(start, end + 1));
    }

    @SuppressWarnings("unchecked")
    private void persist(Long conversationId, Long turnId, String kind, Map<String, Object> result,
                         LocalDateTime now) {
        try {
            Map<String, Object> generation = result.get("generation") instanceof Map
                    ? (Map<String, Object>) result.get("generation") : new LinkedHashMap<>();
            Map<String, Object> dataRef = result.get("dataRef") instanceof Map
                    ? (Map<String, Object>) result.get("dataRef") : null;
            Object presentation = result.get("presentation");
            String fingerprint = dataRef == null || dataRef.get("datasetFingerprint") == null
                    ? null : String.valueOf(dataRef.get("datasetFingerprint"));
            String planFp = generation.get("planFingerprint") == null ? null
                    : String.valueOf(generation.get("planFingerprint"));
            String presentationJson = presentation instanceof Map
                    ? JsonUtils.toJsonString(presentation) : null;
            String generationJson = JsonUtils.toJsonString(generation);
            String status = String.valueOf(result.get("status"));
            String stage = String.valueOf(generation.get("stage"));
            String planner = generation.get("planner") == null ? null : String.valueOf(generation.get("planner"));
            String modelId = generation.get("modelId") == null ? null : String.valueOf(generation.get("modelId"));
            String promptVersion = generation.get("promptVersion") == null ? null
                    : String.valueOf(generation.get("promptVersion"));
            Integer attempt = generation.get("attempt") instanceof Number
                    ? ((Number) generation.get("attempt")).intValue() : 0;
            String reason = result.get("reason") == null ? null : StrUtil.maxLength(String.valueOf(result.get("reason")), 1000);
            AiAdaptivePlanDO existing = adaptivePlanMapper.selectByTurnKind(conversationId, turnId, kind);
            if (existing == null) {
                AiAdaptivePlanDO row = new AiAdaptivePlanDO();
                row.setConversationId(conversationId);
                row.setTurnId(turnId);
                row.setKind(kind);
                row.setStatus(status);
                row.setDatasetFingerprint(fingerprint);
                row.setPlanFingerprint(planFp);
                row.setStage(stage);
                row.setPlanner(planner);
                row.setModelId(modelId);
                row.setPromptVersion(promptVersion);
                row.setAttempt(attempt);
                row.setPresentationJson(presentationJson);
                row.setGenerationJson(generationJson);
                row.setReason(reason);
                row.setCreateTime(now);
                row.setUpdateTime(now);
                adaptivePlanMapper.insert(row);
            } else {
                existing.setStatus(status);
                existing.setDatasetFingerprint(fingerprint);
                existing.setPlanFingerprint(planFp);
                existing.setStage(stage);
                existing.setPlanner(planner);
                existing.setModelId(modelId);
                existing.setPromptVersion(promptVersion);
                existing.setAttempt(attempt);
                existing.setPresentationJson(presentationJson);
                existing.setGenerationJson(generationJson);
                existing.setReason(reason);
                existing.setUpdateTime(now);
                adaptivePlanMapper.updateById(existing);
            }
        } catch (Exception e) {
            // 规划结果落库失败不应把已经得出的合法方案丢弃；记录错误，返回响应但 T55 GET 恢复会缺该条。
            log.error("[T54] 保存呈现方案失败 conversationId={} turnId={} kind={}", conversationId, turnId, kind, e);
        }
    }

    private static Map<String, Object> stripResult(Map<String, Object> result) {
        // AdaptiveResult v1.1 字段与响应一致；直接返回保证 API 与落库 JSON 同构。
        return result;
    }

}
