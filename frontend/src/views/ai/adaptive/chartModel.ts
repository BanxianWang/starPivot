/**
 * starPivot T58 自适应看板渲染模型（纯函数，无 Vue/DOM/网络/数据库）。
 *
 * 输入：同一轮 ValidatedDataset + 生效的 DashboardPresentation（T57 v1.0，原 Schema 不变）。
 * 输出：每张卡片可直接渲染的确定性模型（图形系列/指标卡/表格/提示/降级），
 * 以及类型切换与重排的纯函数。全部数值只从 dataset.rows 重算；不修改入参、不读取外部状态。
 */
import type {
  DashboardCard,
  DashboardCardType,
  DashboardPresentation,
  DatasetField,
  JsonScalar,
  PresentationFilter,
  PresentationMeasure,
  ValidatedDataset
} from '@/api/ai/adaptive/types'
import { measureExpression } from './chartPlan'
import { computeMeasureRows, filterIsApplicable, rowMatchesFilter } from './render'
import { buildCartesianOption, buildPieOption, buildScatterOption } from './chartOption'

type DataRow = Record<string, JsonScalar>

export interface LayoutRect { x: number; y: number; w: number; h: number }

/** 用户手动调整：只记录卡片类型与布局，不触碰数据/筛选/度量。 */
export interface DashboardAdjustments {
  types: Partial<Record<string, DashboardCardType>>
  layouts: Record<string, LayoutRect>
}

export const CHART_PALETTE: string[] = [
  '#2563eb', '#0ea5e9', '#10b981', '#f59e0b', '#8b5cf6', '#ec4899',
  '#14b8a6', '#f97316', '#64748b', '#84cc16', '#6366f1', '#06b6d4',
  '#e11d48', '#a855f7', '#22c55e', '#d97706'
]
export const MAX_TABLE_ROWS = 500
export const TEMPORAL_TYPES = new Set(['date', 'datetime', 'time'])
export const MISSING_TEXT = '未知'

export interface DashNotice { code: string; level: 'info' | 'warn'; text: string }
export interface DashConflict { topic: string; subject: string; sideA: string; sideB: string; action: string; tool: string; pointer: string }
export interface DashEvidenceNotice { code: string; detail: string; field: string; tool: string; pointer: string }
export interface LegendItem { name: string; color: string; valueText?: string; percentText?: string }

export interface BarLineModel {
  chartType: 'bar' | 'line'
  categories: string[]
  timestamps: number[]
  series: Array<{ name: string; color: string; values: Array<number | null> }>
  categoryAxisName: string
  valueAxisName: string
  decimals: number
  unit: string | null
  horizontal: boolean
  stacked: boolean
  showLabels: boolean
}

export interface PieSlice { name: string; value: number; color: string; percent: number }
export interface PieModel {
  measureLabel: string
  unit: string | null
  decimals: number
  slices: PieSlice[]
  total: number
}

export interface ScatterPoint { x: number; y: number; size: number | null; symbolSize: number }
export interface ScatterSeries { name: string; color: string; points: ScatterPoint[] }
export interface ScatterModel {
  xAxisName: string
  yAxisName: string
  xLabel: string
  yLabel: string
  xUnit: string | null
  yUnit: string | null
  xDecimals: number
  yDecimals: number
  sizeLabel: string | null
  sizeUnit: string | null
  sizeDecimals: number
  hasSize: boolean
  series: ScatterSeries[]
}

export interface KpiView {
  measureId: string | null
  label: string
  formula: string
  value: number | null
  valueText: string
  unit: string
  decimals: number
  nullPolicy: string
  nullPolicyText: string
  isMissing: boolean
  rowCount: number
  nonNullCount: number
  nullCount: number
  ignoredNonNumeric: number
}

export interface TableColumnView { path: string; label: string; title: string }
export interface TableCellView { text: string; isMissing: boolean }
export interface TableRowView { key: string; cells: TableCellView[] }
export interface TableView {
  columns: TableColumnView[]
  rows: TableRowView[]
  totalRows: number
  shownRows: number
  truncated: boolean
  missingCells: number
}

export type CardRenderKind = 'echarts' | 'kpi' | 'table' | 'none'
export type CardState = 'ready' | 'sparse' | 'degraded' | 'error'

export interface CardView {
  cardId: string
  title: string
  type: DashboardCardType
  originalType: DashboardCardType
  changedType: boolean
  changedLayout: boolean
  layout: LayoutRect
  note: string
  fallback: { type: 'table' | 'kpi'; reason: string } | null
  state: CardState
  renderKind: CardRenderKind
  degrade: { reason: string; fallbackType: 'table' | 'kpi' } | null
  notices: DashNotice[]
  showLegend: boolean
  legend: LegendItem[]
  chart: BarLineModel | PieModel | ScatterModel | null
  echartsOption: Record<string, any> | null
  kpi: KpiView | null
  table: TableView | null
  typeOptions: DashboardCardType[]
}

export interface MeasureCaliberView {
  measureId: string
  label: string
  formula: string
  unit: string
  decimals: number
  nullPolicy: string
  nullPolicyText: string
}

export interface FilterView { field: string; label: string; display: string; applied: boolean; operator: string }

export interface DashboardView {
  title: string
  subtitle: string
  adjusted: boolean
  changedTypeIds: string[]
  changedLayoutIds: string[]
  bindingError: string | null
  binding: { turnId: string; fingerprint: string; rowCount: number; columnCount: number; filteredRowCount: number }
  grid: { columns: number; rowHeight: number; gap: number }
  dataAsOf: string | null
  sources: string[]
  measures: MeasureCaliberView[]
  filters: FilterView[]
  notes: string[]
  qualityNotices: DashNotice[]
  conflicts: DashConflict[]
  datasetWarnings: DashEvidenceNotice[]
  datasetUndetermined: DashEvidenceNotice[]
  cards: CardView[]
  titleType: string
}

interface ValueRefInfo { kind: 'field' | 'measure'; value: string }
interface BuildContext {
  dataset: ValidatedDataset
  presentation: DashboardPresentation
  fields: Map<string, DatasetField>
  measures: Map<string, PresentationMeasure>
  rows: DataRow[]
  baseCards: Map<string, DashboardCard>
}

// ---------------------------------------------------------------------------
// 基础工具（纯函数）
// ---------------------------------------------------------------------------

export function emptyAdjustments(): DashboardAdjustments { return { types: {}, layouts: {} } }

function readRef(raw: unknown): ValueRefInfo | null {
  if (!raw || typeof raw !== 'object') return null
  const o = raw as Record<string, unknown>
  if (typeof o.field === 'string') return { kind: 'field', value: o.field }
  if (typeof o.measureId === 'string') return { kind: 'measure', value: o.measureId }
  return null
}

function cloneRefRaw(raw: unknown): unknown {
  const r = readRef(raw)
  if (!r) return raw
  return r.kind === 'field' ? { field: r.value } : { measureId: r.value }
}

function sameLayout(a: LayoutRect | null | undefined, b: LayoutRect | null | undefined): boolean {
  if (!a || !b) return false
  return a.x === b.x && a.y === b.y && a.w === b.w && a.h === b.h
}

function cloneLayout(l: LayoutRect): LayoutRect { return { x: l.x, y: l.y, w: l.w, h: l.h } }

function layoutIsValid(l: LayoutRect | null | undefined, columns: number): boolean {
  if (!l) return false
  const ints = [l.x, l.y, l.w, l.h].every((v) => typeof v === 'number' && Number.isInteger(v))
  if (!ints) return false
  if (columns !== 12) return false
  return l.x >= 0 && l.x <= columns - 1 && l.w >= 1 && l.w <= columns && l.x + l.w <= columns
    && l.y >= 0 && l.y <= 1000 && l.h >= 1 && l.h <= 20
}

function rectsOverlap(a: LayoutRect, b: LayoutRect): boolean {
  return !(a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y)
}

function scalarKey(v: JsonScalar | undefined): string {
  if (v === null || v === undefined) return 'null:'
  return typeof v + ':' + String(v)
}

function scalarLabel(v: JsonScalar | undefined): string {
  if (v === null || v === undefined) return MISSING_TEXT
  return String(v)
}

function formatNumber(value: number | null | undefined, decimals: number): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return MISSING_TEXT
  const d = Math.max(0, Math.min(6, Number.isFinite(decimals) ? decimals : 0))
  return Number(value).toFixed(d)
}

/** 数值统一按 measure.decimals 定点显示；null/NaN 显示“未知”，绝不显示为 0。 */
export function formatValueNumber(value: number | null | undefined, decimals: number): string {
  return formatNumber(value, decimals)
}

/** 坐标轴名称：度量名换行附单位，避免长名称与单位被裁切；字段未声明单位时不臆造。 */
export function axisTitle(label: string, unit?: string | null): string {
  const u = (unit || '').trim()
  return u ? label + '\n(' + u + ')' : label
}

function measureUnitText(unit?: string | null): string { return (unit || '').trim() }

function pad2(n: number): string { return n < 10 ? '0' + n : String(n) }

/** 墙钟时间显示（本地时区）；只影响展示文案，不改变时间戳数值。 */
export function formatTimestampValue(ms: number): string {
  const d = new Date(ms)
  if (!Number.isFinite(d.getTime())) return MISSING_TEXT
  const date = d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
  if (d.getHours() === 0 && d.getMinutes() === 0 && d.getSeconds() === 0) return date
  return date + ' ' + pad2(d.getHours()) + ':' + pad2(d.getMinutes())
}

export function formatTimeTick(ms: number, spanMs: number): string {
  const d = new Date(ms)
  if (!Number.isFinite(d.getTime())) return ''
  const hhmm = pad2(d.getHours()) + ':' + pad2(d.getMinutes())
  if (spanMs <= 24 * 3600 * 1000) return hhmm
  if (spanMs <= 366 * 24 * 3600 * 1000) return pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) + ' ' + hhmm
  return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
}

function toTimestamp(raw: JsonScalar | undefined): number | null {
  if (raw === null || raw === undefined) return null
  if (typeof raw === 'number') return Number.isFinite(raw) ? raw : null
  if (typeof raw !== 'string') return null
  const text = raw.trim()
  if (!text) return null
  // 纯日期按本地墙钟日解析，避免 Date.parse('YYYY-MM-DD') 的 UTC 语义在 +08:00 下显示成 08:00。
  const dm = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text)
  if (dm) {
    const y = Number(dm[1]); const mo = Number(dm[2]); const da = Number(dm[3])
    const local = new Date(y, mo - 1, da, 0, 0, 0, 0)
    if (local.getFullYear() === y && local.getMonth() === mo - 1 && local.getDate() === da) return local.getTime()
  }
  const ms = Date.parse(text)
  return Number.isFinite(ms) ? ms : null
}

function compareNonNull(a: JsonScalar, b: JsonScalar): number {
  if (typeof a === 'number' && typeof b === 'number') return a < b ? -1 : a > b ? 1 : 0
  if (typeof a === 'boolean' && typeof b === 'boolean') return a === b ? 0 : a ? 1 : -1
  const sa = String(a)
  const sb = String(b)
  return sa < sb ? -1 : sa > sb ? 1 : 0
}

function fallbackFilterDisplay(flt: PresentationFilter): string {
  const op = flt.operator
  if (!Object.prototype.hasOwnProperty.call(flt, 'value') || flt.value === undefined) return flt.field + ' ' + op
  const v: any = flt.value
  if (op === 'between' && Array.isArray(v)) return flt.field + ' 介于 ' + String(v[0]) + ' ~ ' + String(v[1])
  if (op === 'in' && Array.isArray(v)) return flt.field + ' 属于 [' + v.map(String).join(', ') + ']'
  return flt.field + ' ' + op + ' ' + String(v)
}

function implicitFieldMeasure(field: string, fields: Map<string, DatasetField>): PresentationMeasure | null {
  const f = fields.get(field)
  if (!f) return null
  return {
    measureId: '__field__' + f.path,
    label: f.label || f.path,
    op: 'sum',
    field: f.path,
    unit: null,
    decimals: f.dataType === 'integer' ? 0 : 2,
    nullPolicy: 'display_unknown'
  }
}

function resolveMeasureRef(ref: ValueRefInfo | null, measures: Map<string, PresentationMeasure>, fields: Map<string, DatasetField>): PresentationMeasure | null {
  if (!ref) return null
  if (ref.kind === 'measure') return measures.get(ref.value) || null
  return implicitFieldMeasure(ref.value, fields)
}

function distinctCountRows(field: string, rows: DataRow[]): number {
  const seen = new Set<string>()
  for (const row of rows) {
    const v = row[field]
    if (v !== null && v !== undefined) seen.add(scalarKey(v))
  }
  return seen.size
}

function refNonNegative(ref: ValueRefInfo | null, presentation: DashboardPresentation, dataset: ValidatedDataset): boolean {
  if (!ref) return false
  const fields = new Map<string, DatasetField>()
  for (const f of dataset.fields || []) fields.set(f.path, f)
  const measures = new Map<string, PresentationMeasure>()
  for (const m of presentation.measures || []) measures.set(m.measureId, m)
  const m = resolveMeasureRef(ref, measures, fields)
  if (!m) return false
  if (m.op === 'count_rows' || m.op === 'count_non_null' || m.op === 'count_distinct') return true
  if (!m.field) return false
  let found = false
  for (const row of dataset.rows || []) {
    const v = row[m.field]
    if (v === null || v === undefined) continue
    if (typeof v !== 'number' || !Number.isFinite(v)) continue
    found = true
    if (v < 0) return false
  }
  return found
}

// ---------------------------------------------------------------------------
// 类型切换 / 重排（纯函数，不改 dataset、measures、globalFilters、dataRef）
// ---------------------------------------------------------------------------

/**
 * 可切换的目标类型：只允许不改变数据点语义的转换。
 * bar <-> line（bar 的 x 为 temporal 时可转 line）；bar -> pie（无 seriesBy、x 低基数<=10、y 非负）；
 * pie -> bar；line -> bar。scatter/kpi/table 不提供自动转换（继续对话可让 AI 重规划）。
 */
export function availableChartTypes(card: DashboardCard, presentation: DashboardPresentation, dataset: ValidatedDataset): DashboardCardType[] {
  const base = card.type
  const out: DashboardCardType[] = [base]
  if (!card || !card.encoding) return out
  const enc = card.encoding as Record<string, unknown>
  const fields = new Map<string, DatasetField>()
  for (const f of dataset.fields || []) fields.set(f.path, f)
  const add = (t: DashboardCardType) => { if (!out.includes(t)) out.push(t) }
  if (base === 'bar') {
    const xRef = readRef(enc.x)
    const yRef = readRef(enc.y)
    if (xRef && xRef.kind === 'field' && yRef) {
      const xf = fields.get(xRef.value)
      const temporal = !!xf && TEMPORAL_TYPES.has(xf.dataType)
      if (temporal) add('line')
      if (!temporal && xf && enc.seriesBy === undefined) {
        const lowCard = distinctCountRows(xRef.value, dataset.rows || []) <= 10
        if (lowCard && refNonNegative(yRef, presentation, dataset)) add('pie')
      }
    }
  } else if (base === 'line') {
    add('bar')
  } else if (base === 'pie') {
    if (enc.category && enc.value) add('bar')
  }
  return out
}

function convertCardType(card: DashboardCard, target: DashboardCardType): DashboardCard {
  if (target === card.type) return card
  const enc = (card.encoding || {}) as Record<string, unknown>
  let nextEnc: Record<string, unknown> = { ...enc }
  if (card.type === 'bar' && target === 'pie') {
    nextEnc = { category: cloneRefRaw(enc.x), value: cloneRefRaw(enc.y) }
  } else if (card.type === 'pie' && target === 'bar') {
    nextEnc = { x: cloneRefRaw(enc.category), y: cloneRefRaw(enc.value) }
  }
  let nextOpts: DashboardCard['options'] = card.options ? { ...card.options } : undefined
  if (nextOpts && target !== 'bar') {
    delete nextOpts.stack
    delete nextOpts.horizontal
  }
  const next: DashboardCard = { ...card, type: target, encoding: nextEnc, layout: cloneLayout(card.layout) }
  if (nextOpts) next.options = nextOpts
  else delete next.options
  return next
}

/** 应用手动调整：类型覆盖必须仍可切换；布局覆盖必须合法且整体互不重叠，否则忽略覆盖。 */
export function applyAdjustments(presentation: DashboardPresentation, adjustments: DashboardAdjustments | null | undefined, dataset: ValidatedDataset): DashboardPresentation {
  const types = adjustments?.types || {}
  const layouts = adjustments?.layouts || {}
  const columns = Number(presentation.grid?.columns) || 12
  const baseCards = presentation.cards || []
  const cards: DashboardCard[] = baseCards.map((card) => {
    const want = types[card.cardId]
    let next: DashboardCard = { ...card, layout: cloneLayout(card.layout) }
    if (want && want !== card.type && availableChartTypes(card, presentation, dataset).includes(want)) {
      next = convertCardType(card, want)
    }
    return next
  })
  const tentative: DashboardCard[] = cards.map((card) => {
    const ov = layouts[card.cardId]
    if (ov && layoutIsValid(ov, columns)) return { ...card, layout: cloneLayout(ov) }
    return card
  })
  let layoutsOk = true
  for (let i = 0; i < tentative.length && layoutsOk; i += 1) {
    for (let j = i + 1; j < tentative.length; j += 1) {
      if (rectsOverlap(tentative[i].layout, tentative[j].layout)) { layoutsOk = false; break }
    }
  }
  return {
    ...presentation,
    cards: layoutsOk ? tentative : cards,
    measures: (presentation.measures || []).map((m) => ({ ...m })),
    globalFilters: (presentation.globalFilters || []).map((f) => ({ ...f })),
    notes: presentation.notes ? [...presentation.notes] : presentation.notes
  }
}

function effectiveCardsReadingOrder(cards: DashboardCard[]): DashboardCard[] {
  return cards.map((card, index) => ({ card, index }))
    .sort((a, b) => (a.card.layout.y - b.card.layout.y) || (a.card.layout.x - b.card.layout.x) || (a.index - b.index))
    .map((x) => x.card)
}

function normalizeAdjustments(presentation: DashboardPresentation, dataset: ValidatedDataset, candidate: DashboardAdjustments): DashboardAdjustments {
  const eff = applyAdjustments(presentation, candidate, dataset)
  const types: Partial<Record<string, DashboardCardType>> = {}
  const layouts: Record<string, LayoutRect> = {}
  const orig = new Map<string, DashboardCard>()
  for (const c of presentation.cards || []) orig.set(c.cardId, c)
  for (const c of eff.cards || []) {
    const o = orig.get(c.cardId)
    if (!o) continue
    if (c.type !== o.type) types[c.cardId] = c.type
    if (!sameLayout(c.layout, o.layout)) layouts[c.cardId] = cloneLayout(c.layout)
  }
  return { types, layouts }
}

/** 切换单张卡片的图表类型；不可切换时返回原 adjustments。 */
export function setCardType(presentation: DashboardPresentation, dataset: ValidatedDataset, adjustments: DashboardAdjustments | null | undefined, cardId: string, target: DashboardCardType): DashboardAdjustments {
  const cur: DashboardAdjustments = { types: { ...(adjustments?.types || {}) }, layouts: { ...(adjustments?.layouts || {}) } }
  const card = (presentation.cards || []).find((c) => c.cardId === cardId)
  if (!card) return cur
  if (target === card.type) delete cur.types[cardId]
  else if (availableChartTypes(card, presentation, dataset).includes(target)) cur.types[cardId] = target
  else return cur
  return normalizeAdjustments(presentation, dataset, cur)
}

/** 按阅读顺序（y→x）与相邻卡片交换完整布局矩形；数据/筛选不变，结果布局仍合法。 */
export function moveCard(presentation: DashboardPresentation, dataset: ValidatedDataset, adjustments: DashboardAdjustments | null | undefined, cardId: string, direction: 'prev' | 'next'): DashboardAdjustments {
  const cur: DashboardAdjustments = { types: { ...(adjustments?.types || {}) }, layouts: { ...(adjustments?.layouts || {}) } }
  if (!layoutIsValidSafe(presentation)) return normalizeAdjustments(presentation, dataset, cur)
  const eff = applyAdjustments(presentation, cur, dataset)
  const order = effectiveCardsReadingOrder(eff.cards || [])
  const idx = order.findIndex((c) => c.cardId === cardId)
  const nIdx = idx + (direction === 'prev' ? -1 : 1)
  if (idx < 0 || nIdx < 0 || nIdx >= order.length) return normalizeAdjustments(presentation, dataset, cur)
  const a = order[idx]
  const b = order[nIdx]
  cur.layouts[a.cardId] = cloneLayout(b.layout)
  cur.layouts[b.cardId] = cloneLayout(a.layout)
  return normalizeAdjustments(presentation, dataset, cur)
}

function layoutIsValidSafe(presentation: DashboardPresentation): boolean {
  const columns = Number(presentation.grid?.columns) || 12
  return (presentation.cards || []).every((c) => layoutIsValid(c.layout, columns))
}

// ---------------------------------------------------------------------------
// 视图构建
// ---------------------------------------------------------------------------

function checkBinding(dataset: ValidatedDataset | null | undefined, presentation: DashboardPresentation | null | undefined): string | null {
  if (!dataset) return '缺少本轮已校验数据集，拒绝渲染看板。'
  if (dataset.status !== 'OK') return '数据集状态为 ' + dataset.status + '，不渲染看板。'
  if (!presentation || presentation.kind !== 'dashboard') return '本轮没有经校验的看板方案，拒绝渲染。'
  const a: any = dataset.dataRef || {}
  const b: any = presentation.dataRef || {}
  if (!a.turnId || !a.datasetFingerprint || a.turnId !== b.turnId || a.datasetFingerprint !== b.datasetFingerprint) {
    return '看板方案与本轮已校验数据集不同源（dataRef 不一致），拒绝渲染以避免旧方案/旧数据串入。'
  }
  if (a.validatedAt && b.validatedAt && a.validatedAt !== b.validatedAt) {
    return '看板方案与本轮已校验数据集的校验时间不一致（dataRef 不一致），拒绝渲染。'
  }
  return null
}

function emptyView(bindingError: string): DashboardView {
  return {
    title: '', subtitle: '', adjusted: false, changedTypeIds: [], changedLayoutIds: [], bindingError,
    binding: { turnId: '', fingerprint: '', rowCount: 0, columnCount: 0, filteredRowCount: 0 },
    grid: { columns: 12, rowHeight: 88, gap: 12 }, dataAsOf: null, sources: [], measures: [], filters: [], notes: [], qualityNotices: [], cards: [], titleType: '看板'
  }
}

function tableColumnsFrom(paths: string[], fields: Map<string, DatasetField>): TableColumnView[] {
  const labels = paths.map((path) => fields.get(path)?.label || path)
  const counts = new Map<string, number>()
  for (const l of labels) counts.set(l, (counts.get(l) || 0) + 1)
  return paths.map((path, i) => {
    const l = labels[i]
    const label = (counts.get(l) || 0) > 1 ? path : l
    return { path, label, title: path }
  })
}

function cellFromRaw(raw: JsonScalar | undefined): TableCellView {
  if (raw === null || raw === undefined) return { text: MISSING_TEXT, isMissing: true }
  if (typeof raw === 'boolean') return { text: raw ? 'true' : 'false', isMissing: false }
  return { text: String(raw), isMissing: false }
}

function buildTableFromRows(paths: string[], rows: DataRow[], fields: Map<string, DatasetField>, limit: number = MAX_TABLE_ROWS): TableView {
  const columns = tableColumnsFrom(paths, fields)
  const shown = rows.slice(0, limit)
  let missingCells = 0
  const outRows: TableRowView[] = shown.map((row, index) => ({
    key: 'row:' + index,
    cells: columns.map((col) => {
      const cell = cellFromRaw(row[col.path])
      if (cell.isMissing) missingCells += 1
      return cell
    })
  }))
  return {
    columns, rows: outRows, totalRows: rows.length, shownRows: outRows.length,
    truncated: rows.length > shown.length, missingCells
  }
}

function buildCustomTable(columns: TableColumnView[], rows: TableRowView[]): TableView {
  let missingCells = 0
  for (const row of rows) for (const cell of row.cells) if (cell.isMissing) missingCells += 1
  return { columns, rows, totalRows: rows.length, shownRows: rows.length, truncated: false, missingCells }
}

function degradedTableNotice(table: TableView): DashNotice[] {
  const out: DashNotice[] = []
  if (table.truncated) out.push({ code: 'TABLE_TRUNCATED', level: 'info', text: '降级表格仅展示前 ' + table.shownRows + ' 行，共 ' + table.totalRows + ' 行。' })
  return out
}

function cardBase(card: DashboardCard, ctx: BuildContext): CardView {
  const baseCard = ctx.baseCards.get(card.cardId) || card
  const basePres = ctx.presentation
  return {
    cardId: card.cardId,
    title: card.title,
    type: card.type,
    originalType: baseCard.type,
    changedType: card.type !== baseCard.type,
    changedLayout: !sameLayout(card.layout, baseCard.layout),
    layout: cloneLayout(card.layout),
    note: card.note || '',
    fallback: card.fallback ? { type: card.fallback.type, reason: card.fallback.reason } : null,
    state: 'ready',
    renderKind: 'none',
    degrade: null,
    notices: [],
    showLegend: false,
    legend: [],
    chart: null,
    echartsOption: null,
    kpi: null,
    table: null,
    typeOptions: availableChartTypes(baseCard, basePres, ctx.dataset)
  }
}

function errorCard(base: CardView, reason: string): CardView {
  return { ...base, state: 'error', renderKind: 'none', notices: [{ code: 'CONFIG_ERROR', level: 'warn', text: reason }] }
}

function degradeToTable(base: CardView, reason: string, table: TableView, extraNotices: DashNotice[] = []): CardView {
  return {
    ...base, state: 'degraded', renderKind: 'table', degrade: { reason, fallbackType: 'table' }, table,
    notices: [...extraNotices, ...degradedTableNotice(table)], echartsOption: null, chart: null, showLegend: false, legend: []
  }
}

function notice(code: string, level: 'info' | 'warn', text: string): DashNotice { return { code, level, text } }

function sideText(value: unknown): string {
  if (value === null || value === undefined) return '—'
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  try { return JSON.stringify(value) } catch { return String(value) }
}

function dashConflictFromEnvelope(env: any): DashConflict {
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
      topic: String(v.topic ?? v.code ?? v.type ?? '冲突'),
      subject: String(v.subject ?? v.field ?? ''),
      sideA: sideText(value),
      sideB: '—',
      action: String(v.action ?? v.detail ?? ''),
      tool: String(env.tool ?? ''),
      pointer: String(env.pointer ?? '')
    }
  }
  return { topic: '冲突', subject: '', sideA: sideText(value), sideB: '—', action: '', tool: String(env?.tool ?? ''), pointer: String(env?.pointer ?? '') }
}

function dashEvidenceNoticeFromEnvelope(env: any): DashEvidenceNotice {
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

// ---------------------------------------------------------------------------
// 各类卡片
// ---------------------------------------------------------------------------

function buildTableCard(card: DashboardCard, ctx: BuildContext, base: CardView): CardView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const rawCols = enc.columns
  if (!Array.isArray(rawCols) || !rawCols.length) return errorCard(base, '表格卡片缺少 columns 字段引用，无法渲染表格。')
  const cols = rawCols.filter((c): c is string => typeof c === 'string' && ctx.fields.has(c))
  if (!cols.length) return errorCard(base, '表格卡片的列未引用已校验字段，无法渲染表格。')
  const table = buildTableFromRows(cols, ctx.rows, ctx.fields)
  const notices: DashNotice[] = []
  if (ctx.rows.length === 0) notices.push(notice('NO_ROWS', 'info', '当前筛选条件下无记录。'))
  if (table.missingCells > 0) notices.push(notice('MISSING_CELLS', 'info', '表格中有 ' + table.missingCells + ' 个空值单元格，显示为“未知”，不补 0。'))
  if (table.truncated) notices.push(notice('TABLE_TRUNCATED', 'info', '仅展示前 ' + table.shownRows + ' 行，共 ' + table.totalRows + ' 行。'))
  return { ...base, renderKind: 'table', table, state: table.totalRows === 0 ? 'ready' : base.state, notices }
}

function buildKpiCard(card: DashboardCard, ctx: BuildContext, base: CardView): CardView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const ref = readRef(enc.value)
  const measure = resolveMeasureRef(ref, ctx.measures, ctx.fields)
  if (!ref || !measure) return errorCard(base, '指标卡未引用已定义的度量，无法渲染。')
  const res = computeMeasureRows(ctx.rows, measure)
  const value = res.value !== null && Number.isFinite(res.value) ? res.value : null
  const nullPolicy = measure.nullPolicy || 'display_unknown'
  const kpi: KpiView = {
    measureId: ref.kind === 'measure' ? ref.value : null,
    label: measure.label,
    formula: measureExpression(measure),
    value,
    valueText: formatNumber(value, measure.decimals),
    unit: measureUnitText(measure.unit),
    decimals: measure.decimals,
    nullPolicy,
    nullPolicyText: nullPolicy === 'exclude_from_aggregate' ? '空值不参与聚合' : '空值显示未知、不补 0',
    isMissing: value === null,
    rowCount: ctx.rows.length,
    nonNullCount: res.nonNullCount,
    nullCount: res.nullCount,
    ignoredNonNumeric: res.ignoredNonNumeric
  }
  const notices: DashNotice[] = []
  if (ctx.rows.length === 0) notices.push(notice('NO_ROWS', 'info', '当前筛选条件下无记录' + (value === null ? '，指标结果未知。' : '，计数为 ' + formatNumber(value, measure.decimals) + '。')))
  if (value === null) {
    notices.push(notice('MISSING_VALUE', 'warn', '度量“' + measure.label + '”在已校验数据中无有效数值，显示“未知”，不按 0 显示。'))
  } else if (measure.op !== 'count_rows' && (res.nullCount > 0 || res.ignoredNonNumeric > 0)) {
    notices.push(notice('NULLS_EXCLUDED', 'info', '有 ' + res.nullCount + ' 行为空值' + (res.ignoredNonNumeric > 0 ? '、' + res.ignoredNonNumeric + ' 行非数值' : '') + '，未参与聚合，不按 0 计。'))
  }
  return { ...base, renderKind: 'kpi', kpi, notices, state: value === null ? 'sparse' : 'ready' }
}

interface CategoryBucket { key: string; label: string; raw: JsonScalar | null; ts: number | null; rows: DataRow[]; seriesRows: Map<string, DataRow[]> }

function buildCartesianCard(card: DashboardCard, ctx: BuildContext, base: CardView, chartType: 'bar' | 'line'): CardView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const xRef = readRef(enc.x)
  const yRef = readRef(enc.y)
  const sRef = readRef(enc.seriesBy)
  const measure = resolveMeasureRef(yRef, ctx.measures, ctx.fields)
  const typeCn = chartType === 'line' ? '折线图' : '柱状图'
  if (!xRef || xRef.kind !== 'field' || !ctx.fields.has(xRef.value) || !yRef || !measure) {
    return errorCard(base, typeCn + '缺少有效的横轴字段或度量引用，无法渲染。')
  }
  const xMeta = ctx.fields.get(xRef.value)!
  if (chartType === 'line' && !TEMPORAL_TYPES.has(xMeta.dataType)) {
    const table = buildCartesianFallbackTable(card, ctx, chartType, [])
    return degradeToTable(base, '折线图横轴字段“' + xMeta.label + '”不是时间类型，无法按时间轴绘制，已降级为基础表格。', table)
  }
  if (chartType === 'bar' && TEMPORAL_TYPES.has(xMeta.dataType) && xRef.kind === 'field') {
    // bar 允许 temporal x：按原始时间文本分类，不做分桶、不编造日期（Dashboard v1.0 无 timeBucket）。
  }
  const seriesField = sRef && sRef.kind === 'field' && ctx.fields.has(sRef.value) ? sRef.value : null
  const buckets = new Map<string, CategoryBucket>()
  const seriesLabels = new Map<string, string>()
  let invalidTimeCount = 0

  for (const row of ctx.rows) {
    let key = ''
    let label = ''
    let raw: JsonScalar | null = null
    let ts: number | null = null
    if (chartType === 'line') {
      const ms = toTimestamp(row[xRef.value])
      if (ms === null) { invalidTimeCount += 1; continue }
      ts = ms
      key = 'ts:' + String(ms)
      label = formatTimestampValue(ms)
      raw = row[xRef.value] ?? null
    } else {
      const rv = row[xRef.value]
      raw = rv === undefined || rv === null ? null : rv
      key = scalarKey(raw)
      label = scalarLabel(raw)
      // 时间型 x 的柱状图（T57 契约允许）使用与折线一致的墙钟标签，切换 line↔bar 时类别标签与数值均保持一致。
      if (TEMPORAL_TYPES.has(xMeta.dataType) && raw !== null) {
        const ms = toTimestamp(raw)
        if (ms !== null) label = formatTimestampValue(ms)
      }
    }
    let bucket = buckets.get(key)
    if (!bucket) { bucket = { key, label, raw, ts, rows: [], seriesRows: new Map<string, DataRow[]>() }; buckets.set(key, bucket) }
    bucket.rows.push(row)
    const sk = seriesField ? scalarKey(row[seriesField] ?? null) : '__all__'
    if (seriesField && !seriesLabels.has(sk)) seriesLabels.set(sk, scalarLabel(row[seriesField] ?? null))
    let sr = bucket.seriesRows.get(sk)
    if (!sr) { sr = []; bucket.seriesRows.set(sk, sr) }
    sr.push(row)
  }

  let bucketsList = Array.from(buckets.values())
  if (chartType === 'line') {
    bucketsList.sort((a, b) => (a.ts! - b.ts!) || (a.key < b.key ? -1 : a.key > b.key ? 1 : 0))
  } else if (card.sort && card.sort.by) {
    const by = card.sort.by
    const dir = card.sort.direction === 'desc' ? -1 : 1
    const sortMeasure = ctx.measures.get(by) || (by === measure.measureId ? measure : null)
    const keyOf = (b: CategoryBucket): JsonScalar | null => {
      if (sortMeasure) {
        const v = computeMeasureRows(b.rows, sortMeasure).value
        return v !== null && Number.isFinite(v) ? v : null
      }
      if (by === xRef.value) return b.raw
      for (const r of b.rows) {
        const v = r[by]
        if (v !== null && v !== undefined) return v
      }
      return null
    }
    bucketsList = bucketsList.slice().sort((a, b) => {
      const ka = keyOf(a); const kb = keyOf(b)
      if (ka === null && kb === null) return 0
      if (ka === null) return 1
      if (kb === null) return -1
      return compareNonNull(ka, kb) * dir
    })
  }

  const rawSeriesKeys: string[] = seriesField ? Array.from(seriesLabels.keys()) : ['__all__']
  const rawSeries = rawSeriesKeys.map((sk, i) => ({
    sk,
    name: seriesField ? (seriesLabels.get(sk) || MISSING_TEXT) : measure.label,
    color: CHART_PALETTE[i % CHART_PALETTE.length]
  }))

  let invalidNumericCount = 0
  const matrixAll: Array<Array<number | null>> = rawSeries.map((s) => bucketsList.map((b) => {
    if (bucketsList.length === 0) return null
    const sr = b.seriesRows.get(s.sk)
    if (!sr || sr.length === 0) return null
    const res = computeMeasureRows(sr, measure)
    invalidNumericCount += res.ignoredNonNumeric
    const v = res.value
    return v !== null && Number.isFinite(v) ? v : null
  }))
  const nonEmpty = rawSeries.map((s, i) => ({ ...s, values: matrixAll[i] })).filter((s) => s.values.some((v) => v !== null))
  const droppedSeries = rawSeries.length - nonEmpty.length
  const renderedTotal = bucketsList.length * nonEmpty.length
  const validCount = nonEmpty.reduce((acc, s) => acc + s.values.filter((v) => v !== null).length, 0)
  const renderedMissing = renderedTotal - validCount
  const validTimePoints = chartType === 'line'
    ? bucketsList.filter((_, ci) => nonEmpty.some((s) => s.values[ci] !== null)).length
    : bucketsList.length
  const maxSeriesValid = nonEmpty.reduce((m, s) => Math.max(m, s.values.filter((v) => v !== null).length), 0)

  const notices: DashNotice[] = []
  if (invalidTimeCount > 0) notices.push(notice('INVALID_TIME', 'warn', invalidTimeCount + ' 条记录的时间无法解析，未参与折线绘制。'))
  if (invalidNumericCount > 0) notices.push(notice('INVALID_VALUES', 'warn', invalidNumericCount + ' 个数值单元格为非数值，已忽略且不按 0 计入聚合。'))
  if (droppedSeries > 0) notices.push(notice('EMPTY_SERIES', 'warn', droppedSeries + ' 个系列在全部' + (chartType === 'line' ? '时间点' : '分类') + '上均无有效数值，未绘制。'))

  let degradeReason = ''
  if (ctx.rows.length === 0) degradeReason = '当前筛选条件下无记录，无法绘制' + typeCn + '，已降级为基础表格。'
  else if (bucketsList.length === 0) degradeReason = (chartType === 'line' && invalidTimeCount > 0 ? '全部记录的时间均无法解析' : '没有可用分类') + '，无法绘制' + typeCn + '，已降级为基础表格。'
  else if (validCount === 0) degradeReason = '全部度量值缺失（或非数值），无法绘制' + typeCn + '，已降级为基础表格。'
  else if (chartType === 'line' && validTimePoints < 2) degradeReason = '有效时间点仅 ' + validTimePoints + ' 个，无法形成趋势，已降级为基础表格。'
  else if (chartType === 'line' && rawSeries.length > 1 && maxSeriesValid < 2) degradeReason = '按系列拆分后每个系列均不足 2 个有效时间点，无法形成趋势，已降级为基础表格。'

  if (degradeReason) {
    const table = buildCartesianFallbackTable(card, ctx, chartType, rawSeries, bucketsList, matrixAll, measure)
    return degradeToTable(base, degradeReason, table, notices)
  }

  const unit = measureUnitText(measure.unit)
  if (renderedMissing > 0) {
    notices.push(notice('MISSING_VALUES', 'warn', chartType === 'line'
      ? renderedMissing + ' 个时间点×系列位置无有效数值，折线在缺失处断开，不按 0 绘制。'
      : renderedMissing + ' 个分类×系列数据点缺失，柱体留空，不按 0 绘制。'))
  }
  let sparse = false
  if (chartType === 'line') {
    const someSingle = nonEmpty.some((s) => s.values.filter((v) => v !== null).length < 2)
    sparse = validTimePoints < 3 || renderedMissing / Math.max(1, renderedTotal) >= 0.4 || (nonEmpty.length > 1 && someSingle)
    if (sparse) notices.push(notice('SPARSE_DATA', 'warn', '数据较稀疏：' + validTimePoints + ' 个有效时间点、' + validCount + '/' + renderedTotal + ' 个有效值' + (nonEmpty.length > 1 && someSingle ? '，部分系列不足 2 个有效点' : '') + '；趋势仅供参考，缺失处不连线、不补 0。'))
  } else {
    sparse = validCount < 2 || validCount / Math.max(1, renderedTotal) < 0.4
    if (sparse) notices.push(notice('SPARSE_DATA', 'warn', '有效数据点较少（' + validCount + '/' + renderedTotal + '），图形较稀疏，请谨慎解读；缺失处留空、不补 0。'))
  }

  const model: BarLineModel = {
    chartType,
    categories: bucketsList.map((b) => b.label),
    timestamps: bucketsList.map((b) => b.ts === null ? 0 : b.ts),
    series: nonEmpty.map((s) => ({ name: s.name, color: s.color, values: s.values })),
    categoryAxisName: axisTitle(xMeta.label || xRef.value, null),
    valueAxisName: axisTitle(measure.label, measure.unit),
    decimals: measure.decimals,
    unit: unit || null,
    horizontal: chartType === 'bar' && card.options?.horizontal === true,
    stacked: chartType === 'bar' && card.options?.stack === true,
    showLabels: card.options?.showLabels === true
  }
  const option = buildCartesianOption(model)
  const state: CardState = sparse ? 'sparse' : 'ready'
  const legend = model.series.map((s) => ({ name: s.name, color: s.color }))
  return { ...base, state, renderKind: 'echarts', showLegend: card.options?.showLegend !== false, legend, chart: model, echartsOption: option, notices }
}

function buildCartesianFallbackTable(
  card: DashboardCard, ctx: BuildContext, chartType: 'bar' | 'line',
  rawSeries: Array<{ sk: string; name: string; color: string }>,
  bucketsList?: CategoryBucket[], matrixAll?: Array<Array<number | null>>, measureArg?: PresentationMeasure
): TableView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const xRef = readRef(enc.x)
  const yRef = readRef(enc.y)
  const measure = measureArg || resolveMeasureRef(yRef, ctx.measures, ctx.fields)
  const xMeta = xRef && xRef.kind === 'field' ? ctx.fields.get(xRef.value) : undefined
  const unit = measure ? measureUnitText(measure.unit) : ''
  const columns: TableColumnView[] = [{ path: xRef ? xRef.value : 'x', label: (xMeta?.label || (xRef ? xRef.value : '横轴')) + (chartType === 'line' ? '（时间）' : ''), title: xRef ? xRef.value : 'x' }]
  const series = rawSeries.length ? rawSeries : []
  if (series.length === 0) {
    // 尚未分组时的兜底：按原始行构造两列表格。
    const sField = readRef(enc.seriesBy)
    const groupMeta = sField && sField.kind === 'field' ? ctx.fields.get(sField.value) : undefined
    const measureLabel = measure ? measure.label + (unit ? ' (' + unit + ')' : '') : '度量'
    columns.push({ path: 'y', label: measureLabel, title: measure ? (measure.field || measure.measureId) : 'y' })
    if (sField && sField.kind === 'field') columns.push({ path: sField.value, label: groupMeta?.label || sField.value, title: sField.value })
    const rows: TableRowView[] = ctx.rows.slice(0, MAX_TABLE_ROWS).map((row, i) => {
      const xraw = row[xRef!.value]
      const yraw = measure && measure.field ? row[measure.field] : null
      const cells: TableCellView[] = [
        chartType === 'line' && xraw !== null && xraw !== undefined
          ? (toTimestamp(xraw) !== null ? { text: formatTimestampValue(toTimestamp(xraw)!), isMissing: false } : cellFromRaw(xraw))
          : cellFromRaw(xraw),
        yraw === null || yraw === undefined
          ? { text: MISSING_TEXT, isMissing: true }
          : (typeof yraw === 'number' ? { text: formatNumber(yraw, measure ? measure.decimals : 0), isMissing: false } : cellFromRaw(yraw))
      ]
      if (sField && sField.kind === 'field') cells.push(cellFromRaw(row[sField.value]))
      return { key: 'row:' + i, cells }
    })
    return { ...buildCustomTable(columns, rows), totalRows: ctx.rows.length, truncated: ctx.rows.length > rows.length }
  }
  for (const s of series) {
    columns.push({ path: 'series:' + s.sk, label: s.name + (unit ? ' (' + unit + ')' : ''), title: s.sk })
  }
  const buckets = bucketsList || []
  const matrix = matrixAll || series.map(() => buckets.map(() => null))
  const rows: TableRowView[] = []
  const limit = Math.min(buckets.length, MAX_TABLE_ROWS)
  for (let ci = 0; ci < limit; ci += 1) {
    const b = buckets[ci]
    const cells: TableCellView[] = [{ text: chartType === 'line' && b.ts !== null ? formatTimestampValue(b.ts) : b.label, isMissing: b.raw === null && chartType !== 'line' }]
    for (let si = 0; si < series.length; si += 1) {
      const v = matrix[si] ? matrix[si][ci] : null
      cells.push(v === null ? { text: MISSING_TEXT, isMissing: true } : { text: formatNumber(v, measure ? measure.decimals : 0), isMissing: false })
    }
    rows.push({ key: 'row:' + ci, cells })
  }
  const table = buildCustomTable(columns, rows)
  table.totalRows = buckets.length
  table.truncated = buckets.length > limit
  return table
}

function buildPieCard(card: DashboardCard, ctx: BuildContext, base: CardView): CardView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const cRef = readRef(enc.category)
  const vRef = readRef(enc.value)
  const measure = resolveMeasureRef(vRef, ctx.measures, ctx.fields)
  if (!cRef || cRef.kind !== 'field' || !ctx.fields.has(cRef.value) || !vRef || !measure) {
    return errorCard(base, '饼图缺少有效的类别字段或度量引用，无法渲染。')
  }
  const cMeta = ctx.fields.get(cRef.value)!
  const unit = measureUnitText(measure.unit)
  interface Entry { key: string; label: string; raw: JsonScalar | null; value: number | null; rows: number }
  const groups = new Map<string, { label: string; raw: JsonScalar | null; rows: DataRow[] }>()
  for (const row of ctx.rows) {
    const rv = row[cRef.value]
    const raw = rv === undefined ? null : rv
    const key = scalarKey(raw)
    let g = groups.get(key)
    if (!g) { g = { label: scalarLabel(raw), raw, rows: [] }; groups.set(key, g) }
    g.rows.push(row)
  }
  let pieInvalidNumericCount = 0
  let entries: Entry[] = Array.from(groups.entries()).map(([key, g]) => {
    const res = computeMeasureRows(g.rows, measure)
    pieInvalidNumericCount += res.ignoredNonNumeric
    const v = res.value
    const val = v !== null && Number.isFinite(v) ? v : null
    return { key, label: g.label, raw: g.raw, value: val, rows: g.rows.length }
  })
  if (card.sort && card.sort.by) {
    const by = card.sort.by
    const dir = card.sort.direction === 'desc' ? -1 : 1
    entries = entries.slice().sort((a, b) => {
      let ka: JsonScalar | null; let kb: JsonScalar | null
      if (by === measure.measureId || by === vRef.value || by === 'value') { ka = a.value; kb = b.value }
      else if (by === cRef.value || by === 'category') { ka = a.raw; kb = b.raw }
      else { ka = a.label; kb = b.label }
      if (ka === null && kb === null) return 0
      if (ka === null) return 1
      if (kb === null) return -1
      return compareNonNull(ka, kb) * dir
    })
  }

  const missingEntries = entries.filter((e) => e.value === null)
  const negativeEntries = entries.filter((e) => e.value !== null && e.value < 0)
  const zeroEntries = entries.filter((e) => e.value === 0)
  const positiveEntries = entries.filter((e) => e.value !== null && e.value > 0)
  const positiveTotal = positiveEntries.reduce((acc, e) => acc + (e.value as number), 0)
  const notices: DashNotice[] = []
  if (pieInvalidNumericCount > 0) notices.push(notice('INVALID_VALUES', 'warn', pieInvalidNumericCount + ' 个数值单元格为非数值，已忽略且不按 0 计入构成。'))
  if (entries.length > 8) notices.push(notice('MANY_CATEGORIES', 'info', '类别数 ' + entries.length + ' 超过 8 个，建议合并“其他”类别并展示口径。'))
  if (negativeEntries.length > 0) notices.push(notice('NEGATIVE_EXCLUDED', 'warn', negativeEntries.length + ' 个类别为负值，已从构成图中排除，不按 0 绘制。'))
  if (missingEntries.length > 0) notices.push(notice('MISSING_VALUES', 'warn', missingEntries.length + ' 个类别数值缺失，未纳入饼图（不补 0）。'))
  if (zeroEntries.length > 0) notices.push(notice('ZERO_CATEGORIES', 'info', zeroEntries.length + ' 个类别数值为 0，不绘制扇区。'))

  let degradeReason = ''
  if (ctx.rows.length === 0) degradeReason = '当前筛选条件下无记录，无法绘制饼图，已降级为基础表格。'
  else if (positiveEntries.length === 0) {
    if (negativeEntries.length > 0 && missingEntries.length === 0 && zeroEntries.length === 0) degradeReason = '全部类别均为负值，排除后没有可用的构成数值，已降级为基础表格。'
    else if (missingEntries.length > 0 && zeroEntries.length === 0 && negativeEntries.length === 0) degradeReason = '所有类别数值均缺失，无法形成构成图，已降级为基础表格。'
    else if (zeroEntries.length > 0 && missingEntries.length === 0 && negativeEntries.length === 0) degradeReason = '所有类别数值均为 0，无法形成构成图，已降级为基础表格。'
    else degradeReason = '没有可用的正值类别，无法形成构成图，已降级为基础表格。'
  } else if (positiveEntries.length === 1) {
    degradeReason = '仅 1 个有效正值类别（其余缺失、为 0 或为负），无法体现构成，已降级为基础表格。'
  }
  if (degradeReason) {
    const columns: TableColumnView[] = [
      { path: cRef.value, label: cMeta.label || cRef.value, title: cRef.value },
      { path: 'value', label: measure.label + (unit ? ' (' + unit + ')' : ''), title: measure.field || measure.measureId }
    ]
    const rows: TableRowView[] = entries.slice(0, MAX_TABLE_ROWS).map((e, i) => ({
      key: 'row:' + i,
      cells: [
        e.raw === null ? { text: MISSING_TEXT, isMissing: true } : { text: e.label, isMissing: false },
        e.value === null ? { text: MISSING_TEXT, isMissing: true } : { text: formatNumber(e.value, measure.decimals), isMissing: false }
      ]
    }))
    const table = buildCustomTable(columns, rows)
    table.totalRows = entries.length
    table.truncated = entries.length > rows.length
    return degradeToTable(base, degradeReason, table, notices)
  }

  const slices: PieSlice[] = positiveEntries.map((e, i) => ({
    name: e.label, value: e.value as number, color: CHART_PALETTE[i % CHART_PALETTE.length],
    percent: positiveTotal > 0 ? (e.value as number) / positiveTotal * 100 : 0
  }))
  const sparse = slices.length === 2
  if (sparse) notices.push(notice('SPARSE_DATA', 'warn', '有效构成类别仅 2 个，构成较简单，请结合指标卡与明细解读。'))
  const model: PieModel = { measureLabel: measure.label, unit: unit || null, decimals: measure.decimals, slices, total: positiveTotal }
  const legend: LegendItem[] = slices.map((s) => ({
    name: s.name, color: s.color,
    valueText: formatNumber(s.value, measure.decimals) + (unit ? ' ' + unit : ''),
    percentText: s.percent.toFixed(1) + '%'
  }))
  const option = buildPieOption(model)
  return {
    ...base, state: sparse ? 'sparse' : 'ready', renderKind: 'echarts',
    showLegend: card.options?.showLegend !== false, legend, chart: model, echartsOption: option, notices
  }
}

function buildScatterCard(card: DashboardCard, ctx: BuildContext, base: CardView): CardView {
  const enc = (card.encoding || {}) as Record<string, unknown>
  const xRef = readRef(enc.x)
  const yRef = readRef(enc.y)
  const sizeRef = readRef(enc.size)
  const seriesRef = readRef(enc.seriesBy)
  const colorRef = readRef(enc.color)
  if (!xRef || !yRef) return errorCard(base, '散点图缺少 x/y 数值引用，无法渲染。')
  const infoOf = (ref: ValueRefInfo): { label: string; unit: string | null; decimals: number } | null => {
    if (ref.kind === 'measure') {
      const m = ctx.measures.get(ref.value)
      if (!m) return null
      return { label: m.label || ref.value, unit: measureUnitText(m.unit) || null, decimals: m.decimals }
    }
    const f = ctx.fields.get(ref.value)
    if (!f) return null
    return { label: f.label || f.path, unit: null, decimals: f.dataType === 'integer' ? 0 : 2 }
  }
  const xInfo = infoOf(xRef)
  const yInfo = infoOf(yRef)
  if (!xInfo || !yInfo) return errorCard(base, '散点图的 x/y 引用了未定义的字段或度量，无法渲染。')
  const sizeInfo = sizeRef ? infoOf(sizeRef) : null

  const groupFields: string[] = []
  const sf = seriesRef && seriesRef.kind === 'field' ? seriesRef.value : null
  const cf = colorRef && colorRef.kind === 'field' ? colorRef.value : null
  if (sf && ctx.fields.has(sf)) groupFields.push(sf)
  if (cf && ctx.fields.has(cf) && !groupFields.includes(cf)) groupFields.push(cf)

  interface Group { name: string; color: string; points: Array<{ x: number; y: number; size: number | null }> }
  const groups: Group[] = []
  const groupIndex = new Map<string, number>()
  let skipped = 0
  let sizeInvalid = 0
  let validPoints = 0
  const pointValue = (ref: ValueRefInfo, row: DataRow): number | null => {
    if (ref.kind === 'measure') {
      const def = ctx.measures.get(ref.value)
      if (!def) return null
      const v = computeMeasureRows([row], def).value
      return v !== null && Number.isFinite(v) ? v : null
    }
    const raw = row[ref.value]
    return typeof raw === 'number' && Number.isFinite(raw) ? raw : null
  }
  for (const row of ctx.rows) {
    const xv = pointValue(xRef, row)
    const yv = pointValue(yRef, row)
    if (xv === null || yv === null) { skipped += 1; continue }
    let name = '散点'
    if (groupFields.length) {
      name = groupFields.map((f) => scalarLabel(row[f] ?? null)).join(' / ')
    }
    let gi = groupIndex.get(name)
    if (gi === undefined) { gi = groups.length; groupIndex.set(name, gi); groups.push({ name, color: CHART_PALETTE[gi % CHART_PALETTE.length], points: [] }) }
    let sv: number | null = null
    if (sizeRef) {
      sv = pointValue(sizeRef, row)
      if (sv === null || sv < 0 || !Number.isFinite(sv)) { sizeInvalid += 1; sv = null }
    }
    groups[gi].points.push({ x: xv, y: yv, size: sv })
    validPoints += 1
  }
  const coordKeys = new Set<string>()
  for (const g of groups) for (const p of g.points) coordKeys.add(String(p.x) + '\u0001' + String(p.y))
  const maxSizeVal = groups.reduce((mx, g) => g.points.reduce((m, p) => p.size !== null && p.size > m ? p.size : m, mx), 0)
  const hasSize = !!sizeRef && maxSizeVal > 0

  const notices: DashNotice[] = []
  if (skipped > 0) notices.push(notice('MISSING_VALUES', 'warn', skipped + ' 条记录的横轴或纵轴数值缺失/非数值，未绘制散点（不按 0 处理）。'))
  if (sizeRef && sizeInvalid > 0) notices.push(notice('SIZE_MISSING', 'info', sizeInvalid + ' 个有效数据点的大小字段缺失或为负，以默认点大小显示（不按 0 处理）。'))
  if (sizeRef && hasSize === false) notices.push(notice('SIZE_UNAVAILABLE', 'info', '大小字段全部为 0 或缺失，无法编码点大小，已统一使用默认点大小。'))

  let degradeReason = ''
  if (ctx.rows.length === 0) degradeReason = '当前筛选条件下无记录，无法绘制散点图，已降级为基础表格。'
  else if (validPoints === 0) degradeReason = '没有同时具备有效横轴与纵轴数值的数据点，无法绘制散点图，已降级为基础表格。'
  else if (validPoints === 1) degradeReason = '有效散点仅 1 个，无法形成分布/相关图，已降级为基础表格。'
  else if (coordKeys.size === 1) degradeReason = '全部有效散点的坐标完全相同，无法反映分布，已降级为基础表格。'

  const fallbackTable = (): TableView => {
    const columns: TableColumnView[] = [
      { path: xRef.value, label: xInfo.label + (xInfo.unit ? ' (' + xInfo.unit + ')' : ''), title: xRef.value },
      { path: yRef.value, label: yInfo.label + (yInfo.unit ? ' (' + yInfo.unit + ')' : ''), title: yRef.value }
    ]
    if (sizeRef && sizeInfo) columns.push({ path: sizeRef.value, label: sizeInfo.label + (sizeInfo.unit ? ' (' + sizeInfo.unit + ')' : ''), title: sizeRef.value })
    for (const f of groupFields) {
      const fm = ctx.fields.get(f)!
      columns.push({ path: f, label: fm.label || f, title: f })
    }
    const rows: TableRowView[] = ctx.rows.slice(0, MAX_TABLE_ROWS).map((row, i) => {
      const cells: TableCellView[] = []
      for (const ref of [xRef, yRef]) {
        const v = pointValue(ref, row)
        cells.push(v === null ? { text: MISSING_TEXT, isMissing: true } : { text: String(v), isMissing: false })
      }
      if (sizeRef) {
        const v = pointValue(sizeRef, row)
        cells.push(v === null || v < 0 ? { text: MISSING_TEXT, isMissing: true } : { text: String(v), isMissing: false })
      }
      for (const f of groupFields) cells.push(cellFromRaw(row[f]))
      return { key: 'row:' + i, cells }
    })
    const t = buildCustomTable(columns, rows)
    t.totalRows = ctx.rows.length
    t.truncated = ctx.rows.length > rows.length
    return t
  }

  if (degradeReason) return degradeToTable(base, degradeReason, fallbackTable(), notices)

  const sparse = validPoints < 3
  if (sparse) notices.push(notice('SPARSE_DATA', 'warn', '有效散点仅 ' + validPoints + ' 个，分布/相关参考性有限；缺失或无效坐标不补 0。'))
  const finalGroups: ScatterSeries[] = groups.filter((g) => g.points.length > 0).map((g) => ({
    name: g.name, color: g.color,
    points: g.points.map((p) => {
      let sym = 8
      if (hasSize && p.size !== null && p.size > 0) sym = 7 + Math.round(Math.sqrt(p.size / maxSizeVal) * 17)
      return { x: p.x, y: p.y, size: p.size, symbolSize: sym }
    })
  }))
  const model: ScatterModel = {
    xAxisName: axisTitle(xInfo.label, xInfo.unit), yAxisName: axisTitle(yInfo.label, yInfo.unit),
    xLabel: xInfo.label, yLabel: yInfo.label, xUnit: xInfo.unit, yUnit: yInfo.unit,
    xDecimals: xInfo.decimals, yDecimals: yInfo.decimals,
    sizeLabel: sizeInfo ? sizeInfo.label : null, sizeUnit: sizeInfo ? sizeInfo.unit : null,
    sizeDecimals: sizeInfo ? sizeInfo.decimals : 0, hasSize, series: finalGroups
  }
  const option = buildScatterOption(model)
  const legend: LegendItem[] = finalGroups.map((g) => ({ name: g.name, color: g.color }))
  return {
    ...base, state: sparse ? 'sparse' : 'ready', renderKind: 'echarts',
    showLegend: card.options?.showLegend !== false, legend, chart: model, echartsOption: option, notices
  }
}

function buildCard(card: DashboardCard, ctx: BuildContext): CardView {
  const base = cardBase(card, ctx)
  const ctype = card.type
  if (ctype === 'bar' || ctype === 'line') return buildCartesianCard(card, ctx, base, ctype)
  if (ctype === 'pie') return buildPieCard(card, ctx, base)
  if (ctype === 'scatter') return buildScatterCard(card, ctx, base)
  if (ctype === 'kpi') return buildKpiCard(card, ctx, base)
  if (ctype === 'table') return buildTableCard(card, ctx, base)
  return errorCard(base, '不支持的卡片类型：' + String(ctype))
}

/**
 * 构建整张看板的确定性渲染模型。
 * presentation 为生效方案（已经过 applyAdjustments）；basePresentation 为 AI 原始方案（用于标注被调整项）。
 */
export function buildDashboardView(
  dataset: ValidatedDataset | null | undefined,
  presentation: DashboardPresentation | null | undefined,
  basePresentation?: DashboardPresentation | null
): DashboardView {
  const bindingError = checkBinding(dataset, presentation)
  if (bindingError || !dataset || !presentation) return emptyView(bindingError || '缺少看板方案或数据集')
  const fields = new Map<string, DatasetField>()
  for (const f of dataset.fields || []) fields.set(f.path, f)
  const measures = new Map<string, PresentationMeasure>()
  for (const m of presentation.measures || []) measures.set(m.measureId, m)

  const rawRows: DataRow[] = Array.isArray(dataset.rows) ? dataset.rows : []
  const globalFilters = presentation.globalFilters || []
  const activeFilters = globalFilters.filter(filterIsApplicable)
  const rows = activeFilters.length === 0 ? rawRows.slice() : rawRows.filter((row) => activeFilters.every((flt) => rowMatchesFilter(row[flt.field] === undefined ? null : row[flt.field], flt, fields.get(flt.field))))

  const baseCards = new Map<string, DashboardCard>()
  for (const c of (basePresentation || presentation).cards || []) baseCards.set(c.cardId, c)
  const ctx: BuildContext = { dataset, presentation, fields, measures, rows, baseCards }

  const ordered = (presentation.cards || []).map((card, index) => ({ card, index }))
    .sort((a, b) => (a.card.layout.y - b.card.layout.y) || (a.card.layout.x - b.card.layout.x) || (a.index - b.index))
    .map((x) => x.card)
  const cards = ordered.map((card) => buildCard(card, ctx))

  const changedTypeIds: string[] = []
  const changedLayoutIds: string[] = []
  for (const c of cards) {
    if (c.changedType) changedTypeIds.push(c.cardId)
    if (c.changedLayout) changedLayoutIds.push(c.cardId)
  }
  const adjusted = changedTypeIds.length + changedLayoutIds.length > 0

  const qualityNotices: DashNotice[] = []
  const nullCells = Number(dataset.missing?.nullCells || 0)
  if (nullCells > 0) qualityNotices.push(notice('DATASET_NULLS', 'info', '本轮已校验数据含 ' + nullCells + ' 个空值单元格；图中缺失一律留空/显示“未知”，不按 0 绘制或聚合。'))
  if ((dataset.conflicts || []).length > 0) qualityNotices.push(notice('DATASET_CONFLICTS', 'info', '本轮数据保留 ' + dataset.conflicts.length + ' 条冲突记录，按原值并列呈现，不裁决。'))
  if ((dataset.warnings || []).length > 0) qualityNotices.push(notice('DATASET_WARNINGS', 'info', '本轮数据附带 ' + dataset.warnings.length + ' 条口径/来源告警，随看板一并保留。'))

  const gridRaw = presentation.grid || { columns: 12, rowHeight: 88, gap: 12 }
  return {
    title: presentation.title || '自适应看板',
    subtitle: presentation.subtitle || '',
    adjusted, changedTypeIds, changedLayoutIds, bindingError: null,
    binding: {
      turnId: String(dataset.dataRef?.turnId || presentation.dataRef?.turnId || ''),
      fingerprint: String(dataset.dataRef?.datasetFingerprint || ''),
      rowCount: rawRows.length, columnCount: Number(dataset.columnCount) || fields.size, filteredRowCount: rows.length
    },
    grid: { columns: Number(gridRaw.columns) || 12, rowHeight: Number(gridRaw.rowHeight) || 88, gap: Number.isFinite(Number(gridRaw.gap)) ? Number(gridRaw.gap) : 12 },
    dataAsOf: presentation.dataAsOf || null,
    sources: [...(presentation.sources || [])],
    measures: (presentation.measures || []).map((m) => ({
      measureId: m.measureId, label: m.label, formula: measureExpression(m), unit: measureUnitText(m.unit), decimals: m.decimals,
      nullPolicy: m.nullPolicy || 'display_unknown',
      nullPolicyText: m.nullPolicy === 'exclude_from_aggregate' ? '空值不参与聚合' : '空值显示未知、不补 0'
    })),
    filters: globalFilters.map((f) => ({ field: f.field, label: fields.get(f.field)?.label || f.field, display: f.display || fallbackFilterDisplay(f), applied: filterIsApplicable(f), operator: f.operator })),
    notes: [...(presentation.notes || [])],
    qualityNotices,
    conflicts: (dataset.conflicts || []).map(dashConflictFromEnvelope),
    datasetWarnings: (dataset.warnings || []).map(dashEvidenceNoticeFromEnvelope),
    datasetUndetermined: (dataset.undetermined || []).map(dashEvidenceNoticeFromEnvelope),
    cards,
    titleType: '看板'
  }
}
