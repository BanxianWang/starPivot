/**
 * starPivot T53 自适应成果契约（前端只读消费侧）。
 *
 * 与后端的 ValidatedDataset v1.0、T51 的 ReportPresentation / DashboardPresentation 对齐。
 * AI 的呈现方案只允许引用字段路径 / measureId；业务数值只能从 dataset.rows 读取或在
 * 渲染层确定性重算，禁止从方案里读取 rows/data/values/points。
 */
export type JsonScalar = string | number | boolean | null
export type JsonValue = JsonScalar | JsonValue[] | { [key: string]: JsonValue }

export type AdaptiveKind = 'report' | 'chart'

export type AdaptiveStatus =
  | 'OK'
  | 'EMPTY_RESULT'
  | 'QUERY_FAILED'
  | 'FORBIDDEN'
  | 'TOOL_MISSING'
  | 'INVALID_PLAN'
  | 'STALE_RESULT'

export type DatasetStatus = 'OK' | 'EMPTY_RESULT' | 'QUERY_FAILED' | 'TOOL_MISSING'
export type DatasetDataType = 'string' | 'integer' | 'number' | 'boolean' | 'date' | 'datetime' | 'time'

/** 同一轮数据集的绑定身份。datasetFingerprint 只由规范化 rows 计算，不含呈现方案。 */
export interface DataRef {
  turnId: string
  datasetFingerprint: string
  validatedAt?: string
}

export interface DatasetField {
  path: string
  label: string
  dataType: DatasetDataType
  nullable: boolean
  nullCount: number
  /** 相对行对象的 JSON Pointer（不含前导 /），单元格位置 = rowPointers[i] + '/' + pointer */
  pointer: string
}

export interface DatasetSourceEnvelope {
  callSeq: number
  tool: string
  pointer: string
  value: JsonValue
}

export interface DatasetSourceCall {
  callSeq: number
  tool: string
  status: 'SUCCESS' | 'FAILED'
  elapsedMs?: number
  arguments?: JsonValue
  tablePointer?: string | null
  rowCount?: number
  error?: string | null
}

/** T53 已校验数据集。rows 中缺失值保持 null，不转成 0；conflicts/warnings 原样搬运。 */
export interface ValidatedDataset {
  schemaVersion: '1.0'
  status: DatasetStatus
  dataRef: DataRef
  rowCount: number
  columnCount: number
  fields: DatasetField[]
  rows: Array<Record<string, JsonScalar>>
  rowPointers: string[]
  source: { callSeq: number; tool: string; pointer: string; rowCount: number } | null
  sources: DatasetSourceCall[]
  missing: { nullCells: number; fieldsWithNull: string[] }
  conflicts: DatasetSourceEnvelope[]
  warnings: DatasetSourceEnvelope[]
  undetermined: DatasetSourceEnvelope[]
  failedTools: Array<{ callSeq: number; tool: string | null; error: string | null }>
  validationMode?: 'FIRST_PASS' | 'REGENERATED_PASS' | 'DEGRADED' | 'DISABLED'
}

export type MeasureOp =
  | 'sum'
  | 'avg'
  | 'min'
  | 'max'
  | 'count_rows'
  | 'count_non_null'
  | 'count_distinct'

export interface PresentationMeasure {
  measureId: string
  label: string
  op: MeasureOp
  field: string | null
  unit?: string | null
  decimals: number
  nullPolicy?: 'display_unknown' | 'exclude_from_aggregate'
}

export type ReportForm = 'detail_table' | 'grouped_summary' | 'time_series_table' | 'metric_summary' | 'crosstab'

export interface ReportColumn {
  columnId: string
  label: string
  kind: 'dimension' | 'measure'
  field?: string
  measureId?: string
  unit?: string | null
  format?: { type: 'text' | 'number' | 'integer' | 'date' | 'datetime' | 'percent'; decimals?: number }
  align?: 'left' | 'right' | 'center'
  sortable?: boolean
}

export interface PresentationFilter {
  field: string
  operator: 'eq' | 'neq' | 'in' | 'between' | 'gte' | 'lte' | 'contains'
  value?: JsonValue
  display: string
}

export interface ReportPresentation {
  /** T51 基线为 1.0；T54 规划器输出 1.1（新增 timeBucket 时间分桶声明） */
  schemaVersion: '1.0' | '1.1'
  kind: 'report'
  title: string
  subtitle?: string
  dataRef: DataRef
  form: ReportForm
  columns: ReportColumn[]
  measures: PresentationMeasure[]
  groups: Array<{ by: string[]; includeSubtotal?: boolean }>
  sort: Array<{ key: string; direction: 'asc' | 'desc'; nulls?: 'first' | 'last' }>
  pagination: { pageSize: number; mode: 'client' | 'server' }
  filters: PresentationFilter[]
  /** T54 / ReportPresentation v1.1：时间分桶仅决定呈现层聚合粒度，不产生数值。 */
  timeBucket?: { field: string; granularity: 'day' | 'week' | 'month' }
  totals?: { show: boolean; label?: string }
  dataAsOf: string | null
  sources: string[]
  notes?: string[]
}

export type DashboardCardType = 'bar' | 'line' | 'pie' | 'scatter' | 'kpi' | 'table'

export interface DashboardCard {
  cardId: string
  title: string
  type: DashboardCardType
  layout: { x: number; y: number; w: number; h: number }
  encoding: Record<string, unknown>
  sort?: { by: string; direction: 'asc' | 'desc' }
  options?: { stack?: boolean; horizontal?: boolean; showLegend?: boolean; showLabels?: boolean }
  fallback?: { type: 'table' | 'kpi'; reason: string }
  note?: string
}

export interface DashboardPresentation {
  schemaVersion: '1.0'
  kind: 'dashboard'
  title: string
  subtitle?: string
  dataRef: DataRef
  grid: { columns: 12; rowHeight: number; gap: number }
  measures: PresentationMeasure[]
  globalFilters: PresentationFilter[]
  dataAsOf: string | null
  sources: string[]
  cards: DashboardCard[]
  notes?: string[]
}

export type AdaptivePresentation = ReportPresentation | DashboardPresentation

/** 生成配置：独立于数据指纹；换方案/重试只改本对象和 presentation，不改 dataRef。 */
export interface AdaptiveGenerationConfig {
  configVersion: '1.0'
  stage: 'DATASET_CAPTURED' | 'PLANNED' | 'VALIDATED' | 'DEGRADED'
  validationMode: 'FIRST_PASS' | 'REGENERATED_PASS' | 'DEGRADED' | 'DISABLED'
  planner: string | null
  modelId: string | null
  promptVersion: string | null
  attempt: number
  generatedAt: string | null
  planFingerprint: string | null
}

/** 右栏完整成果模型：已校验数据集 + AI 呈现方案 + 生成配置。T54/T57 写入 presentation。 */
export interface AdaptiveResult {
  schemaVersion: '1.0' | '1.1'
  kind: AdaptiveKind
  status: AdaptiveStatus
  dataRef: DataRef
  dataset: ValidatedDataset
  presentation: AdaptivePresentation | null
  generation: AdaptiveGenerationConfig
  reason?: string | null
}

/** GET /ai/adaptive/turn-result 的响应（T53 数据快照阶段：presentation 为 null）。 */
export interface AiAdaptiveTurnResult {
  turnId: number
  assistantMessageId: number
  conversationId: number
  status: AdaptiveStatus
  validationMode: 'FIRST_PASS' | 'REGENERATED_PASS' | 'DEGRADED' | 'DISABLED'
  validatedAt: string
  dataset: ValidatedDataset
  presentation: AdaptivePresentation | null
  generation: AdaptiveGenerationConfig
  reason?: string | null
}

/** T54 POST /ai/adaptive/plan 返回的 AdaptiveResult v1.1（presentation 只含字段引用，不含业务数值行）。 */
export interface AdaptivePlanResult {
  schemaVersion: '1.1'
  kind: AdaptiveKind
  status: AdaptiveStatus
  dataRef: DataRef
  dataset: ValidatedDataset
  presentation: AdaptivePresentation | null
  generation: AdaptiveGenerationConfig
  reason?: string | null
}
