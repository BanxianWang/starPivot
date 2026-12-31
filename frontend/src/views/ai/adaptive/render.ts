/**
 * starPivot T55 自适应列表渲染引擎（FR-45，纯函数、无 Vue/DOM/网络/数据库依赖）。
 *
 * 输入：同一轮 T53 ValidatedDataset + T54 ReportPresentation v1.1。
 * 输出：右栏可直接渲染的列表视图模型。
 *
 * 硬规则：
 * - 单元格原值只读 dataset.rows；派生汇总只由本引擎按 measures 确定性重算（与 aggregate.ts 同口径）。
 * - null/缺失显示“未知”，聚合无任何数值时返回 null，不用 0 填充；真正的 0 仍显示 0。
 * - 先按 presentation.filters 过滤（不修改 rows），再分组/汇总/排序/分页；翻页只切片视图行，不改筛选。
 * - 冲突只并列展示原始 sideA/sideB 与来源，不裁决、不合并；警告原样披露。
 * - 不消费 AI 数值，不接受方案外的字段/度量；未知引用按未知处理，不造数。
 */
import type {
  DataRef,
  DatasetField,
  JsonScalar,
  PresentationFilter,
  PresentationMeasure,
  ReportColumn,
  ReportForm,
  ReportPresentation,
  ValidatedDataset
} from '../../../api/ai/adaptive/types'

export type RenderRowKind = 'detail' | 'group' | 'subtotal' | 'total' | 'metric'
export type RenderAlign = 'left' | 'right' | 'center'

export interface RenderSortSpec {
  key: string
  direction: 'asc' | 'desc'
  nulls?: 'first' | 'last'
}

export interface RenderColumn {
  columnId: string
  label: string
  kind: 'dimension' | 'measure'
  field?: string
  measureId?: string
  unit: string | null
  format?: ReportColumn['format']
  align: RenderAlign
  sortable: boolean
  formula?: string
}

export interface RenderCell {
  columnId: string
  raw: JsonScalar | null
  display: string
  isMissing: boolean
  isPlaceholder: boolean
  numeric: number | null
  unit: string | null
}

export interface RenderRow {
  key: string
  kind: RenderRowKind
  cells: Record<string, RenderCell>
  level?: number
}

export interface RenderConflict {
  topic: string
  subject: string
  sideA: string
  sideB: string
  action: string
  tool: string
  pointer: string
}

export interface RenderNotice {
  code: string
  detail: string
  field: string
  tool: string
  pointer: string
}

export interface RenderFilterView {
  field: string
  label: string
  operator: PresentationFilter['operator']
  display: string
  applied: boolean
}

export interface RenderConditionGroup {
  key: 'metrics' | 'dimensions' | 'time' | 'filters'
  label: string
  items: string[]
  emptyText: string
}

export interface RenderMeasureCaliber {
  measureId: string
  label: string
  opLabel: string
  formula: string
  unit: string | null
  decimals: number
  nullPolicy: string
  nullPolicyText: string
  referencedBy: string[]
}

export interface RenderGroupView {
  by: string[]
  labels: string[]
  includeSubtotal: boolean
}

export interface RenderTimeBucket {
  field: string
  granularity: 'day' | 'week' | 'month'
  label: string
  text: string
}

export interface RenderPagination {
  page: number
  pageSize: number
  totalRows: number
  pageCount: number
}

export interface RenderResult {
  form: ReportForm
  formLabel: string
  title: string
  subtitle: string
  dataRef: DataRef
  dataAsOf: string | null
  dataAsOfText: string
  sources: string[]
  sourceText: string
  datasetRowCount: number
  filteredRowCount: number
  leafRowCount: number
  countText: string
  columns: RenderColumn[]
  rows: RenderRow[]
  totalRow: RenderRow | null
  pagination: RenderPagination
  filters: RenderFilterView[]
  conditions: RenderConditionGroup[]
  measures: RenderMeasureCaliber[]
  groups: RenderGroupView[]
  timeBucket: RenderTimeBucket | null
  sort: RenderSortSpec[]
  conflicts: RenderConflict[]
  warnings: RenderNotice[]
  undetermined: RenderNotice[]
  notes: string[]
}

export interface RenderOptions {
  /** 当前页（1 起算）；越界时收敛到合法范围，并在结果 pagination.page 返回实际页。 */
  page?: number
  /** 用户点击表头后的排序覆盖；未传/null 用方案自身 sort。传 [] 表示取消排序（时间序列仍按契约默认时间升序）。 */
  sort?: RenderSortSpec[] | null
  /** 仅验证/嵌入场景覆盖每页大小；未传用 presentation.pagination.pageSize。 */
  pageSize?: number
}

export const FORM_LABELS: Record<string, string> = {
  detail_table: '明细列表',
  grouped_summary: '分组汇总列表',
  time_series_table: '时间序列表',
  metric_summary: '指标摘要列表',
  crosstab: '交叉表'
}

const OP_LABELS: Record<string, string> = {
  sum: '求和 sum',
  avg: '平均 avg',
  min: '最小 min',
  max: '最大 max',
  count_rows: '按行计数 count_rows',
  count_non_null: '非空计数 count_non_null',
  count_distinct: '去重计数 count_distinct'
}

const GRANULARITY_LABELS: Record<string, string> = { day: '按天', week: '按周', month: '按月' }
const TEMPORAL_TYPES = new Set(['date', 'datetime', 'time'])
const MISSING_TEXT = '未知'
const NOT_RETURNED_TEXT = '未返回'
const PLACEHOLDER_TEXT = '—'

type DataRow = Record<string, JsonScalar>

export interface MeasureRowsResult {
  value: number | null
  nonNullCount: number
  nullCount: number
  totalRowCount: number
  ignoredNonNumeric: number
}

/** 与 aggregate.ts 的 computeMeasure 同口径；显式接受行子集，供分组/分页/合计确定性重算。 */
export function computeMeasureRows(
  rows: DataRow[],
  measure: Pick<PresentationMeasure, 'op' | 'field'>
): MeasureRowsResult {
  const field = measure.field ?? null
  const base = { op: measure.op, field, totalRowCount: rows.length }
  if (measure.op === 'count_rows') {
    return { ...base, value: rows.length, nonNullCount: rows.length, nullCount: 0, ignoredNonNumeric: 0 }
  }
  if (!field) {
    return { ...base, value: null, nonNullCount: 0, nullCount: rows.length, ignoredNonNumeric: 0 }
  }
  let nonNullCount = 0
  let nullCount = 0
  let ignoredNonNumeric = 0
  const numeric: number[] = []
  const distinct = new Set<string>()
  for (const row of rows) {
    const value = row[field]
    if (value === null || value === undefined) {
      nullCount += 1
      continue
    }
    nonNullCount += 1
    distinct.add(typeof value + ':' + JSON.stringify(value))
    if (typeof value === 'number' && Number.isFinite(value)) {
      numeric.push(value)
    } else {
      ignoredNonNumeric += 1
    }
  }
  if (measure.op === 'count_non_null') {
    return { ...base, value: nonNullCount, nonNullCount, nullCount, ignoredNonNumeric }
  }
  if (measure.op === 'count_distinct') {
    return { ...base, value: distinct.size, nonNullCount, nullCount, ignoredNonNumeric }
  }
  if (numeric.length === 0) {
    return { ...base, value: null, nonNullCount, nullCount, ignoredNonNumeric }
  }
  let value: number
  if (measure.op === 'sum') value = numeric.reduce((acc, v) => acc + v, 0)
  else if (measure.op === 'avg') value = numeric.reduce((acc, v) => acc + v, 0) / numeric.length
  else if (measure.op === 'min') value = Math.min(...numeric)
  else if (measure.op === 'max') value = Math.max(...numeric)
  else return { ...base, value: null, nonNullCount, nullCount, ignoredNonNumeric: ignoredNonNumeric + numeric.length }
  return { value, nonNullCount, nullCount, totalRowCount: rows.length, ignoredNonNumeric }
}

export interface TemporalParts { y: number; m: number; d: number }

/** 按返回值中写明的墙钟日期拆分，不让运行环境本地时区改变分桶结果。 */
export function temporalParts(value: JsonScalar | undefined): TemporalParts | null {
  if (value === null || value === undefined) return null
  if (typeof value === 'number' && Number.isFinite(value)) {
    const dt = new Date(value)
    if (!Number.isFinite(dt.getTime())) return null
    return { y: dt.getUTCFullYear(), m: dt.getUTCMonth() + 1, d: dt.getUTCDate() }
  }
  if (typeof value !== 'string') return null
  const text = value.trim()
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(text)
  if (m) {
    const y = Number(m[1]); const mo = Number(m[2]); const da = Number(m[3])
    const probe = new Date(Date.UTC(y, mo - 1, da))
    if (probe.getUTCFullYear() === y && probe.getUTCMonth() === mo - 1 && probe.getUTCDate() === da) {
      return { y, m: mo, d: da }
    }
  }
  if (/^\d{2}:\d{2}/.test(text)) return { y: 1970, m: 1, d: 1 }
  const parsed = Date.parse(text)
  if (Number.isFinite(parsed)) {
    const dt = new Date(parsed)
    return { y: dt.getUTCFullYear(), m: dt.getUTCMonth() + 1, d: dt.getUTCDate() }
  }
  return null
}

function pad2(n: number): string { return n < 10 ? '0' + n : String(n) }

/** ISO 周：周一起算，周号取该周周四所在年份。 */
export function isoWeekKey(p: TemporalParts): string {
  const dt = new Date(Date.UTC(p.y, p.m - 1, p.d))
  const day = dt.getUTCDay() || 7
  dt.setUTCDate(dt.getUTCDate() + 4 - day)
  const year = dt.getUTCFullYear()
  const yearStart = new Date(Date.UTC(year, 0, 1))
  const week = Math.ceil((((dt.getTime() - yearStart.getTime()) / 86400000) + 1) / 7)
  return year + '-W' + pad2(week)
}

/** 时间分桶键，仅用于呈现层分组；不产生业务值。null/无法解析 → null（单元格显示未知）。 */
export function bucketTemporalValue(value: JsonScalar | undefined, granularity: 'day' | 'week' | 'month'): string | null {
  const p = temporalParts(value)
  if (!p) return null
  if (granularity === 'day') return p.y + '-' + pad2(p.m) + '-' + pad2(p.d)
  if (granularity === 'month') return p.y + '-' + pad2(p.m)
  return isoWeekKey(p)
}

export type FilterableField = Pick<DatasetField, 'path' | 'dataType'> | undefined

function looseEqual(raw: JsonScalar, target: unknown, field: FilterableField): boolean {
  if (target === null) return raw === null
  if (raw === null || raw === undefined) return false
  if (field && (field.dataType === 'integer' || field.dataType === 'number')) {
    if (typeof raw === 'boolean' || typeof target === 'boolean') return false
    const a = typeof raw === 'number' ? raw : Number(raw)
    const b = typeof target === 'number' ? target : Number(target)
    return Number.isFinite(a) && Number.isFinite(b) && a === b
  }
  if (field && field.dataType === 'boolean') {
    return String(raw) === String(target)
  }
  if (field && field.dataType === 'string') return String(raw) === String(target)
  return raw === target
}

function orderedCompare(raw: JsonScalar, target: unknown, field: FilterableField): number | null {
  if (raw === null || raw === undefined || target === null || target === undefined) return null
  if (typeof raw === 'number' && typeof target === 'number') return raw < target ? -1 : raw > target ? 1 : 0
  if (field && (field.dataType === 'integer' || field.dataType === 'number')) {
    if (typeof raw === 'boolean' || typeof target === 'boolean') return null
    const a = Number(raw); const b = Number(target)
    if (!Number.isFinite(a) || !Number.isFinite(b)) return null
    return a < b ? -1 : a > b ? 1 : 0
  }
  const rawText = String(raw); const targetText = String(target)
  if (field && TEMPORAL_TYPES.has(field.dataType)) {
    const a = Date.parse(rawText); const b = Date.parse(targetText)
    if (Number.isFinite(a) && Number.isFinite(b)) return a < b ? -1 : a > b ? 1 : 0
  }
  return rawText < targetText ? -1 : rawText > targetText ? 1 : 0
}

export function filterIsApplicable(flt: PresentationFilter): boolean {
  if (!Object.prototype.hasOwnProperty.call(flt, 'value') || flt.value === undefined) return false
  const v: unknown = flt.value
  if (flt.operator === 'in') return Array.isArray(v)
  if (flt.operator === 'between') return Array.isArray(v) && v.length >= 2
  if (flt.operator === 'gte' || flt.operator === 'lte' || flt.operator === 'contains') return v !== null
  if (flt.operator === 'eq' || flt.operator === 'neq') return !Array.isArray(v)
  return false
}

export function rowMatchesFilter(raw: JsonScalar, flt: PresentationFilter, field: FilterableField): boolean {
  const value: unknown = flt.value
  switch (flt.operator) {
    case 'eq': return looseEqual(raw, value, field)
    case 'neq': return value === null ? raw !== null : raw !== null && !looseEqual(raw, value, field)
    case 'in': return Array.isArray(value) && value.some((item) => looseEqual(raw, item, field))
    case 'contains': return raw !== null && value !== null && String(raw).includes(String(value))
    case 'between': {
      if (!Array.isArray(value) || value.length < 2) return false
      const ge = orderedCompare(raw, value[0], field)
      const le = orderedCompare(raw, value[1], field)
      return ge !== null && le !== null && ge >= 0 && le <= 0
    }
    case 'gte': {
      const cmp = orderedCompare(raw, value, field)
      return cmp !== null && cmp >= 0
    }
    case 'lte': {
      const cmp = orderedCompare(raw, value, field)
      return cmp !== null && cmp <= 0
    }
    default: return false
  }
}

interface FilteredPair { row: DataRow; index: number }

function applyFilters(pairs: FilteredPair[], filters: PresentationFilter[], fields: Map<string, DatasetField>): FilteredPair[] {
  const active = filters.filter((flt) => filterIsApplicable(flt))
  if (!active.length) return pairs.slice()
  return pairs.filter(({ row }) => active.every((flt) => {
    const raw = row[flt.field]
    return rowMatchesFilter(raw === undefined ? null : raw, flt, fields.get(flt.field))
  }))
}

interface WorkingRow {
  kind: RenderRowKind
  key: string
  sourceRows: DataRow[]
  rawRow?: DataRow
  originalIndex: number
  dimValues: Record<string, JsonScalar | null>
  /** 子组小计层级键（只用于多级分组插入小计） */
  subKey?: JsonScalar[]
  level?: number
  totalLabelColumnId?: string
  measureCache: Record<string, number | null>
}

interface BuildContext {
  presentation: ReportPresentation
  columns: RenderColumn[]
  fields: Map<string, DatasetField>
  measureDefs: Map<string, PresentationMeasure>
  dimensionFieldSet: Set<string>
  subtotalFields: string[]
}

function rowMeasureValue(row: WorkingRow, measureId: string, measureDefs: Map<string, PresentationMeasure>): number | null {
  if (Object.prototype.hasOwnProperty.call(row.measureCache, measureId)) return row.measureCache[measureId]
  const def = measureDefs.get(measureId)
  const value = def ? computeMeasureRows(row.sourceRows, def).value : null
  row.measureCache[measureId] = value
  return value
}

type ColumnFormatType = NonNullable<ReportColumn['format']>['type']

function formatNumber(value: number, type: ColumnFormatType | undefined, decimals: number | undefined): string {
  if (type === 'percent') return value.toFixed(decimals === undefined ? 2 : decimals) + '%'
  if (type === 'integer') return value.toFixed(decimals === undefined ? 0 : decimals)
  if (decimals !== undefined) return value.toFixed(decimals)
  return String(value)
}

function formatScalar(raw: JsonScalar, format: ReportColumn['format'], field: DatasetField | undefined): string {
  if (typeof raw === 'number' && Number.isFinite(raw)) {
    const type = format?.type ?? (field?.dataType === 'integer' ? 'integer' : 'number')
    return formatNumber(raw, type, format?.decimals)
  }
  if (typeof raw === 'boolean') return raw ? 'true' : 'false'
  return String(raw)
}

function placeholderCell(col: RenderColumn, text: string): RenderCell {
  return { columnId: col.columnId, raw: null, display: text, isMissing: false, isPlaceholder: true, numeric: null, unit: col.unit }
}

function dimensionCell(col: RenderColumn, raw: JsonScalar | null, fields: Map<string, DatasetField>): RenderCell {
  if (raw === null || raw === undefined) {
    return { columnId: col.columnId, raw: null, display: MISSING_TEXT, isMissing: true, isPlaceholder: false, numeric: null, unit: col.unit }
  }
  const display = formatScalar(raw, col.format, col.field ? fields.get(col.field) : undefined)
  return {
    columnId: col.columnId,
    raw,
    display,
    isMissing: false,
    isPlaceholder: false,
    numeric: typeof raw === 'number' && Number.isFinite(raw) ? raw : null,
    unit: col.unit
  }
}

function buildCell(row: WorkingRow, col: RenderColumn, ctx: BuildContext): RenderCell {
  const { fields, measureDefs, dimensionFieldSet, subtotalFields } = ctx
  if (col.kind === 'measure') {
    const mid = col.measureId || ''
    const measure = measureDefs.get(mid)
    const value = rowMeasureValue(row, mid, measureDefs)
    if (value === null || value === undefined) {
      return { columnId: col.columnId, raw: null, display: MISSING_TEXT, isMissing: true, isPlaceholder: false, numeric: null, unit: col.unit }
    }
    const fmt = col.format
    const type = fmt?.type ?? 'number'
    const decimals = fmt?.decimals ?? measure?.decimals
    return {
      columnId: col.columnId,
      raw: value,
      display: formatNumber(value, type, decimals),
      isMissing: false,
      isPlaceholder: false,
      numeric: value,
      unit: col.unit
    }
  }
  const field = col.field || ''
  if (row.kind === 'detail') {
    const raw = row.rawRow ? row.rawRow[field] : null
    return dimensionCell(col, raw === undefined ? null : raw, fields)
  }
  if (row.kind === 'metric') return placeholderCell(col, PLACEHOLDER_TEXT)
  if (row.kind === 'group') {
    if (!dimensionFieldSet.has(field)) return placeholderCell(col, PLACEHOLDER_TEXT)
    const raw = Object.prototype.hasOwnProperty.call(row.dimValues, field) ? row.dimValues[field] : null
    return dimensionCell(col, raw, fields)
  }
  if (row.kind === 'subtotal') {
    const index = subtotalFields.indexOf(field)
    if (index >= 0 && row.level !== undefined) {
      if (index < row.level) return dimensionCell(col, row.dimValues[field] ?? null, fields)
      if (index === row.level) return placeholderCell(col, '小计')
    }
    return placeholderCell(col, PLACEHOLDER_TEXT)
  }
  if (row.kind === 'total') {
    if (col.columnId === row.totalLabelColumnId) {
      return placeholderCell(col, ctx.presentation.totals?.label || '合计')
    }
    return placeholderCell(col, PLACEHOLDER_TEXT)
  }
  return placeholderCell(col, PLACEHOLDER_TEXT)
}

function materializeRow(row: WorkingRow, ctx: BuildContext): RenderRow {
  const cells: Record<string, RenderCell> = {}
  for (const col of ctx.columns) cells[col.columnId] = buildCell(row, col, ctx)
  const out: RenderRow = { key: row.key, kind: row.kind, cells }
  if (row.level !== undefined) out.level = row.level
  return out
}

function measureFormula(measure: Pick<PresentationMeasure, 'op' | 'field'>): string {
  if (measure.op === 'count_rows') return 'count_rows（全部返回行）'
  return measure.op + '(' + (measure.field || '') + ')'
}

function buildColumns(presentation: ReportPresentation, measureDefs: Map<string, PresentationMeasure>): RenderColumn[] {
  return presentation.columns.map((col) => {
    const measure = col.kind === 'measure' && col.measureId ? measureDefs.get(col.measureId) : undefined
    return {
      columnId: col.columnId,
      label: col.label,
      kind: col.kind,
      field: col.field,
      measureId: col.measureId,
      unit: col.unit ?? measure?.unit ?? null,
      format: col.format,
      align: col.align ?? (col.kind === 'measure' ? 'right' : 'left'),
      sortable: col.sortable !== false,
      formula: col.kind === 'measure' && measure ? measureFormula(measure) : undefined
    }
  })
}

function compareScalar(a: JsonScalar, b: JsonScalar, temporal: boolean): number {
  if (typeof a === 'number' && typeof b === 'number') return a < b ? -1 : a > b ? 1 : 0
  if (typeof a === 'boolean' && typeof b === 'boolean') return Number(a) - Number(b)
  const sa = String(a); const sb = String(b)
  if (temporal) {
    const ta = Date.parse(sa); const tb = Date.parse(sb)
    if (Number.isFinite(ta) && Number.isFinite(tb)) return ta < tb ? -1 : ta > tb ? 1 : 0
  }
  return sa < sb ? -1 : sa > sb ? 1 : 0
}

function compareWithSpec(a: JsonScalar | null, b: JsonScalar | null, spec: RenderSortSpec, temporal: boolean): number {
  const aMissing = a === null || a === undefined
  const bMissing = b === null || b === undefined
  if (aMissing && bMissing) return 0
  if (aMissing) return spec.nulls === 'first' ? -1 : 1
  if (bMissing) return spec.nulls === 'first' ? 1 : -1
  const cmp = compareScalar(a as JsonScalar, b as JsonScalar, temporal)
  return spec.direction === 'desc' ? -cmp : cmp
}

function sortKeyValue(row: WorkingRow, key: string, ctx: BuildContext): JsonScalar | null {
  const col = ctx.columns.find((c) => c.columnId === key)
  if (col) {
    if (col.kind === 'measure') return rowMeasureValue(row, col.measureId || '', ctx.measureDefs)
    const field = col.field || ''
    if (row.kind === 'detail') {
      const raw = row.rawRow ? row.rawRow[field] : null
      return raw === undefined ? null : raw
    }
    return row.dimValues[field] ?? null
  }
  if (ctx.measureDefs.has(key)) return rowMeasureValue(row, key, ctx.measureDefs)
  return null
}

function sortKeyTemporal(key: string, ctx: BuildContext): boolean {
  const col = ctx.columns.find((c) => c.columnId === key)
  if (col) {
    if (col.kind === 'dimension' && col.field) {
      const field = ctx.fields.get(col.field)
      return !!field && TEMPORAL_TYPES.has(field.dataType)
    }
    return false
  }
  const measure = ctx.measureDefs.get(key)
  if (measure?.field) {
    const field = ctx.fields.get(measure.field)
    return !!field && TEMPORAL_TYPES.has(field.dataType)
  }
  return false
}

function sortWorkingRows(rows: WorkingRow[], sort: RenderSortSpec[], ctx: BuildContext): WorkingRow[] {
  const specs = sort.map((s) => ({ key: s.key, direction: s.direction, nulls: s.nulls ?? 'last' }))
  const sorted = rows.slice().sort((a, b) => {
    for (const spec of specs) {
      const cmp = compareWithSpec(sortKeyValue(a, spec.key, ctx), sortKeyValue(b, spec.key, ctx), spec, sortKeyTemporal(spec.key, ctx))
      if (cmp !== 0) return cmp
    }
    return a.originalIndex - b.originalIndex
  })
  return sorted
}

function scalarKey(values: Array<JsonScalar | null>): string {
  return JSON.stringify(values.map((v) => (v === undefined ? null : v)))
}

function buildGroupedLeaves(
  pairs: FilteredPair[],
  byFields: string[]
): WorkingRow[] {
  const groups = new Map<string, { keyVals: JsonScalar[]; rows: DataRow[]; index: number }>()
  for (const { row, index } of pairs) {
    const keyVals = byFields.map((f) => {
      const raw = row[f]
      return raw === undefined ? null : raw
    })
    const key = scalarKey(keyVals)
    let group = groups.get(key)
    if (!group) {
      group = { keyVals, rows: [], index }
      groups.set(key, group)
    }
    group.rows.push(row)
  }
  const leaves: WorkingRow[] = []
  for (const [key, group] of groups) {
    const dimValues: Record<string, JsonScalar | null> = {}
    byFields.forEach((f, i) => { dimValues[f] = group.keyVals[i] ?? null })
    leaves.push({
      kind: 'group',
      key: 'group:' + key,
      sourceRows: group.rows,
      originalIndex: group.index,
      dimValues,
      subKey: group.keyVals.slice(),
      measureCache: {}
    })
  }
  return leaves
}

/** 在多级分组叶行上按排序后的最后出现位置插入中间小计（1..n-1 级）；单级分组叶本身即组内小计。 */
function insertGroupedSubtotals(
  leaves: WorkingRow[],
  pairs: FilteredPair[],
  byFields: string[]
): WorkingRow[] {
  const n = byFields.length
  if (n <= 1) return leaves
  const prefixRows = new Map<string, DataRow[]>()
  for (const { row } of pairs) {
    const vals = byFields.map((f) => { const raw = row[f]; return raw === undefined ? null : raw })
    for (let level = 1; level < n; level += 1) {
      const k = level + ':' + scalarKey(vals.slice(0, level))
      const list = prefixRows.get(k)
      if (list) list.push(row); else prefixRows.set(k, [row])
    }
  }
  const lastIndex = new Map<string, number>()
  leaves.forEach((leaf, i) => {
    const keyVals = leaf.subKey || []
    for (let level = 1; level < n; level += 1) {
      lastIndex.set(level + ':' + scalarKey(keyVals.slice(0, level)), i)
    }
  })
  const result: WorkingRow[] = []
  leaves.forEach((leaf, i) => {
    result.push(leaf)
    const keyVals = leaf.subKey || []
    for (let level = n - 1; level >= 1; level -= 1) {
      const prefix = keyVals.slice(0, level)
      const pk = level + ':' + scalarKey(prefix)
      if (lastIndex.get(pk) === i) {
        const dimValues: Record<string, JsonScalar | null> = {}
        prefix.forEach((v, idx) => { dimValues[byFields[idx]] = v ?? null })
        result.push({
          kind: 'subtotal',
          key: 'subtotal:' + pk,
          sourceRows: prefixRows.get(pk) || [],
          originalIndex: i,
          dimValues,
          level,
          measureCache: {}
        })
      }
    }
  })
  return result
}

function buildTimeSeriesLeaves(
  pairs: FilteredPair[],
  presentation: ReportPresentation,
  columns: RenderColumn[],
  fields: Map<string, DatasetField>,
  groupByFields: string[]
): { leaves: WorkingRow[]; dimensionFieldSet: Set<string> } {
  const tb = presentation.timeBucket
  const temporalCols = columns.filter((c) => c.kind === 'dimension' && c.field && TEMPORAL_TYPES.has(fields.get(c.field)?.dataType || ''))
  const axisFields: string[] = tb ? [tb.field] : temporalCols.map((c) => c.field as string).filter((f, i, arr) => arr.indexOf(f) === i)
  const allFields: string[] = []
  for (const f of axisFields) if (!allFields.includes(f)) allFields.push(f)
  for (const f of groupByFields) if (!allFields.includes(f)) allFields.push(f)
  const groups = new Map<string, { keyVals: JsonScalar[]; rows: DataRow[]; index: number }>()
  for (const { row, index } of pairs) {
    const dimValues: Record<string, JsonScalar | null> = {}
    const keyVals: JsonScalar[] = []
    for (const f of axisFields) {
      const raw = row[f]
      const value: JsonScalar = tb && f === tb.field
        ? bucketTemporalValue(raw === undefined ? null : raw, tb.granularity)
        : (raw === undefined ? null : raw)
      dimValues[f] = value
      keyVals.push(value)
    }
    for (const f of groupByFields) {
      if (axisFields.includes(f)) continue
      const raw = row[f]
      const value: JsonScalar = raw === undefined ? null : raw
      dimValues[f] = value
      keyVals.push(value)
    }
    const key = scalarKey(keyVals)
    let group = groups.get(key)
    if (!group) {
      group = { keyVals, rows: [], index }
      groups.set(key, group)
    }
    group.rows.push(row)
  }
  const leaves: WorkingRow[] = []
  for (const [key, group] of groups) {
    const dimValues: Record<string, JsonScalar | null> = {}
    for (const f of allFields) {
      const raw = group.rows[0]?.[f]
      if (tb && f === tb.field) {
        dimValues[f] = bucketTemporalValue(raw === undefined ? null : raw, tb.granularity)
      } else {
        dimValues[f] = raw === undefined ? null : raw
      }
    }
    const subKey = groupByFields.map((f) => dimValues[f] ?? null)
    leaves.push({
      kind: 'group',
      key: 'series:' + key,
      sourceRows: group.rows,
      originalIndex: group.index,
      dimValues,
      subKey,
      measureCache: {}
    })
  }
  return { leaves, dimensionFieldSet: new Set(allFields) }
}

function noticeFromEnvelope(env: any): RenderNotice {
  const value = env && typeof env === 'object' ? env.value : undefined
  if (value && typeof value === 'object' && !Array.isArray(value)) {
    const v = value as Record<string, unknown>
    return {
      code: String(v.code ?? v.topic ?? v.type ?? '提示'),
      detail: String(v.detail ?? v.message ?? v.action ?? JSON.stringify(v)),
      field: String(v.field ?? v.subject ?? ''),
      tool: String(env.tool ?? ''),
      pointer: String(env.pointer ?? '')
    }
  }
  return { code: '提示', detail: value === undefined ? '' : String(value), field: '', tool: String(env?.tool ?? ''), pointer: String(env?.pointer ?? '') }
}

function sideText(value: unknown): string {
  if (value === null || value === undefined) return PLACEHOLDER_TEXT
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  try { return JSON.stringify(value) } catch { return String(value) }
}

function conflictFromEnvelope(env: any): RenderConflict {
  const value = env && typeof env === 'object' ? env.value : undefined
  if (value && typeof value === 'object' && !Array.isArray(value)) {
    const v = value as Record<string, unknown>
    const hasSide = Object.prototype.hasOwnProperty.call(v, 'sideA') || Object.prototype.hasOwnProperty.call(v, 'sideB')
    if (hasSide) {
      return {
        topic: String(v.topic ?? v.code ?? v.type ?? '冲突'),
        subject: String(v.subject ?? v.field ?? ''),
        sideA: sideText(v.sideA),
        sideB: sideText(v.sideB),
        action: String(v.action ?? v.detail ?? v.note ?? ''),
        tool: String(env.tool ?? ''),
        pointer: String(env.pointer ?? '')
      }
    }
    return {
      topic: String(v.topic ?? v.code ?? '冲突'),
      subject: String(v.subject ?? v.field ?? ''),
      sideA: sideText(value),
      sideB: PLACEHOLDER_TEXT,
      action: String(v.action ?? v.detail ?? ''),
      tool: String(env.tool ?? ''),
      pointer: String(env.pointer ?? '')
    }
  }
  return { topic: '冲突', subject: '', sideA: sideText(value), sideB: PLACEHOLDER_TEXT, action: '', tool: String(env?.tool ?? ''), pointer: String(env?.pointer ?? '') }
}

function filterFallbackDisplay(flt: PresentationFilter): string {
  if (!Object.prototype.hasOwnProperty.call(flt, 'value')) return flt.field + ' ' + flt.operator
  return flt.field + ' ' + flt.operator + ' ' + JSON.stringify(flt.value)
}

function buildConditions(
  presentation: ReportPresentation,
  columns: RenderColumn[],
  filters: RenderFilterView[],
  fields: Map<string, DatasetField>,
  timeBucket: RenderTimeBucket | null
): RenderConditionGroup[] {
  const fieldLabels = new Map<string, string>()
  for (const f of fields.values()) fieldLabels.set(f.path, f.label || f.path)
  for (const col of columns) if (col.kind === 'dimension' && col.field) fieldLabels.set(col.field, col.label)
  const labelOf = (path: string) => fieldLabels.get(path) || path.split('.').pop() || path
  const temporalFields = new Set<string>()
  for (const f of fields.values()) if (TEMPORAL_TYPES.has(f.dataType)) temporalFields.add(f.path)
  const metrics = presentation.measures.map((m) =>
    m.label + '（' + (OP_LABELS[m.op] || m.op) + (m.unit ? ' · ' + m.unit : '') + '）'
  )
  const dimItems: string[] = []
  for (const col of columns) {
    if (col.kind !== 'dimension' || !col.field || temporalFields.has(col.field)) continue
    if (!dimItems.includes(col.label)) dimItems.push(col.label)
  }
  const timeItems: string[] = []
  for (const col of columns) {
    if (col.kind !== 'dimension' || !col.field || !temporalFields.has(col.field)) continue
    const bucket = presentation.timeBucket && presentation.timeBucket.field === col.field && timeBucket
      ? ' · ' + timeBucket.label + '分桶' : ''
    const text = labelOf(col.field) + bucket
    if (!timeItems.includes(text)) timeItems.push(text)
  }
  if (presentation.timeBucket && !columns.some((c) => c.kind === 'dimension' && c.field === presentation.timeBucket?.field)) {
    const tb = presentation.timeBucket
    const text = labelOf(tb.field) + ' · ' + (GRANULARITY_LABELS[tb.granularity] || tb.granularity) + '分桶'
    if (!timeItems.includes(text)) timeItems.push(text)
  }
  const filterItems: string[] = []
  for (const flt of filters) {
    const text = flt.display || filterFallbackDisplay({ field: flt.field, operator: flt.operator, display: flt.display } as PresentationFilter)
    if (temporalFields.has(flt.field)) {
      if (!timeItems.includes(text)) timeItems.push(text)
    } else if (!filterItems.includes(text)) {
      filterItems.push(text)
    }
  }
  return [
    { key: 'metrics', label: '指标', items: metrics, emptyText: '无聚合度量（原始明细）' },
    { key: 'dimensions', label: '维度', items: dimItems, emptyText: '无分组维度' },
    { key: 'time', label: '时间', items: timeItems, emptyText: '未指定时间范围或分桶' },
    { key: 'filters', label: '筛选', items: filterItems, emptyText: '无附加筛选条件' }
  ]
}

/** 主入口：确定性渲染给定轮次的报表方案。纯函数，不修改 dataset/presentation。 */
export function renderReport(dataset: ValidatedDataset, presentation: ReportPresentation, options: RenderOptions = {}): RenderResult {
  const datasetRows: DataRow[] = Array.isArray(dataset.rows) ? dataset.rows : []
  const fields = new Map<string, DatasetField>()
  for (const f of dataset.fields || []) fields.set(f.path, f)
  const measureDefs = new Map<string, PresentationMeasure>()
  for (const m of presentation.measures || []) measureDefs.set(m.measureId, m)
  const columns = buildColumns(presentation, measureDefs)
  const form = presentation.form

  const pairs: FilteredPair[] = datasetRows.map((row, index) => ({ row, index }))
  const filteredPairs = applyFilters(pairs, presentation.filters || [], fields)
  const filteredRows = filteredPairs.map((p) => p.row)
  const filters: RenderFilterView[] = (presentation.filters || []).map((flt) => ({
    field: flt.field,
    label: fields.get(flt.field)?.label || flt.field,
    operator: flt.operator,
    display: flt.display || filterFallbackDisplay(flt),
    applied: filterIsApplicable(flt)
  }))

  const hasTemporal = (field: string | undefined): boolean => !!field && TEMPORAL_TYPES.has(fields.get(field)?.dataType || '')
  let dimensionFieldSet = new Set<string>()
  let subtotalFields: string[] = []
  let leaves: WorkingRow[] = []
  let nonLeafRows: WorkingRow[] = []
  let leafCount = 0
  let defaultSort: RenderSortSpec[] = []

  if (form === 'detail_table') {
    leaves = filteredPairs.map(({ row, index }) => ({
      kind: 'detail' as const,
      key: 'detail:' + index,
      sourceRows: [row],
      rawRow: row,
      originalIndex: index,
      dimValues: {},
      measureCache: {}
    }))
    leafCount = leaves.length
  } else if (form === 'metric_summary') {
    leaves = filteredRows.length > 0 ? [{
      kind: 'metric' as const,
      key: 'metric:summary',
      sourceRows: filteredRows,
      originalIndex: 0,
      dimValues: {},
      measureCache: {}
    }] : []
    leafCount = leaves.length
  } else if (form === 'grouped_summary') {
    let byFields: string[] = []
    for (const g of presentation.groups || []) for (const f of g.by || []) if (!byFields.includes(f)) byFields.push(f)
    if (!byFields.length) {
      for (const col of columns) if (col.kind === 'dimension' && col.field && !hasTemporal(col.field) && !byFields.includes(col.field)) byFields.push(col.field)
    }
    subtotalFields = byFields.slice()
    byFields.forEach((f) => dimensionFieldSet.add(f))
    leaves = buildGroupedLeaves(filteredPairs, byFields)
    leafCount = leaves.length
  } else if (form === 'time_series_table') {
    let groupByFields: string[] = []
    for (const g of presentation.groups || []) for (const f of g.by || []) if (!groupByFields.includes(f)) groupByFields.push(f)
    const built = buildTimeSeriesLeaves(filteredPairs, presentation, columns, fields, groupByFields)
    leaves = built.leaves
    dimensionFieldSet = built.dimensionFieldSet
    subtotalFields = groupByFields.slice()
    leafCount = leaves.length
    if (!presentation.sort || presentation.sort.length === 0) {
      const temporalCol = columns.find((c) => c.kind === 'dimension' && hasTemporal(c.field))
      if (temporalCol) defaultSort = [{ key: temporalCol.columnId, direction: 'asc', nulls: 'last' }]
    }
  } else {
    throw new Error('unsupported report form: ' + String(form))
  }

  const ctx: BuildContext = { presentation, columns, fields, measureDefs, dimensionFieldSet, subtotalFields }
  const effectiveSortInput: RenderSortSpec[] = options.sort !== undefined && options.sort !== null
    ? options.sort
    : ((presentation.sort && presentation.sort.length > 0) ? presentation.sort : defaultSort)
  const effectiveSort: RenderSortSpec[] = effectiveSortInput.map((s) => ({ key: s.key, direction: s.direction, nulls: s.nulls ?? 'last' }))
  const sortedLeaves = sortWorkingRows(leaves, effectiveSort, ctx)

  let ordered: WorkingRow[] = sortedLeaves
  if (form === 'grouped_summary') {
    const includeSubtotal = (presentation.groups || []).some((g) => g.includeSubtotal === true)
    if (includeSubtotal && subtotalFields.length > 1) ordered = insertGroupedSubtotals(sortedLeaves, filteredPairs, subtotalFields)
  } else if (form === 'time_series_table') {
    const includeSubtotal = (presentation.groups || []).some((g) => g.includeSubtotal === true)
    if (includeSubtotal && subtotalFields.length > 1) ordered = insertGroupedSubtotals(sortedLeaves, filteredPairs, subtotalFields)
  }
  nonLeafRows = ordered

  const totalWorking: WorkingRow | null = (() => {
    if (!presentation.totals || !presentation.totals.show) return null
    if (form === 'detail_table' || form === 'metric_summary') return null
    if (filteredRows.length === 0 || measureDefs.size === 0) return null
    const labelCol = columns.find((c) => c.kind === 'dimension')
    if (!labelCol) return null
    return {
      kind: 'total',
      key: 'total:grand',
      sourceRows: filteredRows,
      originalIndex: filteredRows.length,
      dimValues: {},
      totalLabelColumnId: labelCol.columnId,
      measureCache: {}
    }
  })()

  const rawPageSize = options.pageSize ?? presentation.pagination.pageSize
  const pageSize = Math.min(200, Math.max(1, Number.isFinite(rawPageSize) ? Math.trunc(rawPageSize) : 20))
  const totalRows = nonLeafRows.length
  const pageCount = Math.max(1, Math.ceil(totalRows / pageSize))
  const requestedPage = options.page === undefined ? 1 : Math.trunc(options.page)
  const page = Number.isFinite(requestedPage) ? Math.min(pageCount, Math.max(1, requestedPage)) : 1
  const start = (page - 1) * pageSize
  const pageRows = nonLeafRows.slice(start, start + pageSize).map((row) => materializeRow(row, ctx))
  const totalRow = totalWorking ? materializeRow(totalWorking, ctx) : null

  const sources: string[] = Array.isArray(presentation.sources) ? presentation.sources.slice() : []
  const dataAsOf = presentation.dataAsOf === undefined ? null : presentation.dataAsOf
  const dataAsOfText = dataAsOf === null || dataAsOf === '' ? NOT_RETURNED_TEXT : String(dataAsOf)
  const formLabel = FORM_LABELS[form] || String(form)
  const tb = presentation.timeBucket
  const tbColumn = tb ? columns.find((c) => c.kind === 'dimension' && c.field === tb.field) : undefined
  const timeBucket: RenderTimeBucket | null = tb ? {
    field: tb.field,
    granularity: tb.granularity,
    label: GRANULARITY_LABELS[tb.granularity] || tb.granularity,
    text: (tbColumn?.label || fields.get(tb.field)?.label || tb.field) + ' · ' + (GRANULARITY_LABELS[tb.granularity] || tb.granularity) + '（' + tb.granularity + '）'
  } : null
  const groups: RenderGroupView[] = (presentation.groups || []).map((g) => ({
    by: g.by.slice(),
    labels: g.by.map((f) => fields.get(f)?.label || f),
    includeSubtotal: g.includeSubtotal === true
  }))
  const measures: RenderMeasureCaliber[] = (presentation.measures || []).map((m) => ({
    measureId: m.measureId,
    label: m.label,
    opLabel: OP_LABELS[m.op] || m.op,
    formula: measureFormula(m),
    unit: m.unit ?? null,
    decimals: m.decimals,
    nullPolicy: m.nullPolicy || 'display_unknown',
    nullPolicyText: m.nullPolicy === 'exclude_from_aggregate' ? '空值不参与聚合' : '空值显示未知，不补 0',
    referencedBy: columns.filter((c) => c.kind === 'measure' && c.measureId === m.measureId).map((c) => c.label)
  }))
  const datasetRowCount = datasetRows.length
  const filteredRowCount = filteredRows.length
  const countText = form === 'detail_table'
    ? '筛选后 ' + filteredRowCount + ' 行（原始返回 ' + datasetRowCount + ' 行）'
    : form === 'metric_summary'
      ? '基于筛选后 ' + filteredRowCount + ' 条返回行重算（原始返回 ' + datasetRowCount + ' 行）'
      : '筛选后 ' + filteredRowCount + ' 条返回行 → 汇总 ' + leafCount + ' 行' + (totalRows > leafCount ? '（含 ' + (totalRows - leafCount) + ' 行小计）' : '') + '（原始返回 ' + datasetRowCount + ' 行）'

  return {
    form,
    formLabel,
    title: presentation.title,
    subtitle: presentation.subtitle || '',
    dataRef: dataset.dataRef,
    dataAsOf,
    dataAsOfText,
    sources,
    sourceText: sources.length ? sources.join('、') : NOT_RETURNED_TEXT,
    datasetRowCount,
    filteredRowCount,
    leafRowCount: leafCount,
    countText,
    columns,
    rows: pageRows,
    totalRow,
    pagination: { page, pageSize, totalRows, pageCount },
    filters,
    conditions: buildConditions(presentation, columns, filters, fields, timeBucket),
    measures,
    groups,
    timeBucket,
    sort: effectiveSort,
    conflicts: (dataset.conflicts || []).map(conflictFromEnvelope),
    warnings: (dataset.warnings || []).map(noticeFromEnvelope),
    undetermined: (dataset.undetermined || []).map(noticeFromEnvelope),
    notes: Array.isArray(presentation.notes) ? presentation.notes.slice() : []
  }
}
