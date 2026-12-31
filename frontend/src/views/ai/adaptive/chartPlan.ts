/**
 * starPivot T57 看板规划的纯函数辅助（无 Vue/DOM/网络）。
 * 只负责把 DashboardPresentation 的字段/measureId 引用翻译成可读文案与栅格 CSS 定位，
 * 不计算任何业务数值（数值渲染归 T58）。
 */
import type { DashboardCard, DashboardPresentation, DatasetField, PresentationMeasure } from '@/api/ai/adaptive/types'

export const CHART_TYPE_LABELS: Record<string, string> = {
  bar: '柱状图',
  line: '折线图',
  pie: '饼图',
  scatter: '散点图',
  kpi: '指标卡',
  table: '数据表'
}

export const ENCODING_LABELS: Record<string, string> = {
  x: '横轴',
  y: '纵轴',
  category: '类别',
  value: '数值',
  size: '大小',
  color: '颜色',
  seriesBy: '系列',
  columns: '列'
}

export const ENCODING_ORDER = ['x', 'y', 'category', 'value', 'size', 'color', 'seriesBy', 'columns']

export const OPTION_LABELS: Record<string, string> = {
  stack: '堆叠',
  horizontal: '横向',
  showLegend: '显示图例',
  showLabels: '显示标签'
}

export interface EncodingEntry {
  key: string
  label: string
  text: string
  detail: string
}

export const chartTypeLabel = (type: string): string => CHART_TYPE_LABELS[type] || type

/** 度量口径的可读公式：sum(mesQty)、count_rows() 等（仅口径名，不含任何数值）。 */
export function measureExpression(m: PresentationMeasure): string {
  const op = m.op || ''
  return op === 'count_rows' ? 'count_rows()' : `${op}(${m.field ?? ''})`
}

function labelOfField(fields: DatasetField[], path: string): string {
  const f = fields.find((x) => x.path === path)
  return f?.label || path
}

function labelOfMeasure(measures: PresentationMeasure[], measureId: string): string {
  const m = measures.find((x) => x.measureId === measureId)
  return m?.label || measureId
}

/** 把 encoding 每一键翻成可读文案：字段/度量引用只显示 label 或 measureId，不显示数据值。 */
export function encodingEntries(card: DashboardCard, fields: DatasetField[], measures: PresentationMeasure[]): EncodingEntry[] {
  const enc = (card?.encoding || {}) as Record<string, any>
  const out: EncodingEntry[] = []
  for (const key of ENCODING_ORDER) {
    if (!(key in enc)) continue
    const raw = enc[key]
    if (key === 'columns') {
      const cols: string[] = Array.isArray(raw) ? raw : []
      out.push({
        key,
        label: ENCODING_LABELS[key],
        text: cols.map((p) => labelOfField(fields, p)).join(' · '),
        detail: cols.join(', ')
      })
      continue
    }
    if (raw && typeof raw === 'object' && typeof raw.field === 'string') {
      out.push({ key, label: ENCODING_LABELS[key], text: labelOfField(fields, raw.field), detail: raw.field })
    } else if (raw && typeof raw === 'object' && typeof raw.measureId === 'string') {
      const m = measures.find((x) => x.measureId === raw.measureId)
      out.push({
        key,
        label: ENCODING_LABELS[key],
        text: m?.label || raw.measureId,
        detail: m ? `${raw.measureId} · ${measureExpression(m)}` : raw.measureId
      })
    }
  }
  return out
}

/** 排序说明（by 可以是字段 path 或 measureId）。 */
export function sortText(card: DashboardCard, fields: DatasetField[], measures: PresentationMeasure[]): string {
  const sort = card?.sort
  if (!sort || !sort.by) return ''
  const name = measures.some((m) => m.measureId === sort.by)
    ? labelOfMeasure(measures, sort.by)
    : labelOfField(fields, sort.by)
  return `按「${name}」${sort.direction === 'desc' ? '降序' : '升序'}`
}

export function optionTexts(card: DashboardCard): string[] {
  const opts = (card?.options || {}) as Record<string, any>
  return Object.keys(OPTION_LABELS).filter((k) => opts[k] === true).map((k) => OPTION_LABELS[k])
}

/** 看板栅格预览的行数（以卡片 y+h 的最大值）。 */
export function gridRowCount(cards: DashboardCard[]): number {
  let max = 1
  for (const c of cards || []) {
    const bottom = (Number(c?.layout?.y) || 0) + (Number(c?.layout?.h) || 1)
    if (bottom > max) max = bottom
  }
  return Math.min(max, 60)
}

/** 每张卡在 12 列 CSS 栅格里的位置（仅布局预览，不含数据）。 */
export function cardGridStyle(card: DashboardCard): Record<string, string> {
  const x = Math.max(0, Math.min(11, Number(card?.layout?.x) || 0))
  const y = Math.max(0, Number(card?.layout?.y) || 0)
  const w = Math.max(1, Math.min(12 - x, Number(card?.layout?.w) || 1))
  const h = Math.max(1, Math.min(20, Number(card?.layout?.h) || 1))
  return { gridColumn: `${x + 1} / span ${w}`, gridRow: `${y + 1} / span ${h}` }
}

/** 看板是否真正带来图形卡（非纯表格）。 */
export function hasChartCard(pres: DashboardPresentation | null | undefined): boolean {
  return !!pres && (pres.cards || []).some((c) => c.type !== 'table')
}

/** 卡片类型分布：如 柱状图×1 · 指标卡×1。 */
export function cardTypeSummary(pres: DashboardPresentation | null | undefined): string {
  const counts: Record<string, number> = {}
  for (const c of pres?.cards || []) counts[c.type] = (counts[c.type] || 0) + 1
  return Object.keys(counts).map((k) => `${chartTypeLabel(k)}×${counts[k]}`).join(' · ')
}
