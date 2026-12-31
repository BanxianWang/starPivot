/**
 * starPivot T58 ECharts 6 选项构建器（纯函数，只接收 chartModel 的确定性数据模型）。
 *
 * 渲染约束：
 * - 图形数据只来自 model（已由 dataset.rows 重算）；本模块不读取 dataset、不发请求。
 * - 标题/图例由组件以 HTML 呈现（可换行、不截断）；本模块负责坐标轴名称与单位、数值轴刻度、
 *   缺失留空（null，不补 0）、单位提示与本地中文字体。
 * - 仅使用本地 ECharts，无任何外链/图片/字体 URL。
 */
import type { BarLineModel, PieModel, ScatterModel } from './chartModel'

const FONT = '"Microsoft YaHei", "Noto Sans SC", "PingFang SC", "Segoe UI", Arial, sans-serif'
const TEXT = '#334155'
const MUTED = '#64748b'
const AXIS_LINE = '#cbd5e1'
const SPLIT_LINE = '#eef2f7'
const AXIS_NAME_STYLE = { fontSize: 12, fontWeight: 600 as const, color: '#475569', fontFamily: FONT, lineHeight: 16 }

function escapeHtml(value: unknown): string {
  return String(value === null || value === undefined ? '' : value)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;')
}

function finiteOrNull(value: unknown): number | null {
  if (value === null || value === undefined || value === '-') return null
  const n = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(n) ? n : null
}

function fmt(value: unknown, decimals: number): string {
  const n = finiteOrNull(value)
  if (n === null) return '未知'
  const d = Math.max(0, Math.min(6, Number.isFinite(decimals) ? decimals : 0))
  return n.toFixed(d)
}

function fmtWithUnit(value: unknown, decimals: number, unit?: string | null): string {
  const n = finiteOrNull(value)
  if (n === null) return '未知'
  const u = (unit || '').trim()
  return fmt(n, decimals) + (u ? ' ' + u : '')
}

function pad2(n: number): string { return n < 10 ? '0' + n : String(n) }

function tickTime(ms: number, spanMs: number, dateOnly = false): string {
  const d = new Date(ms)
  if (!Number.isFinite(d.getTime())) return ''
  const hhmm = pad2(d.getHours()) + ':' + pad2(d.getMinutes())
  if (dateOnly) {
    if (spanMs <= 366 * 24 * 3600 * 1000) return pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
  }
  if (spanMs <= 24 * 3600 * 1000) return hhmm
  if (spanMs <= 366 * 24 * 3600 * 1000) return pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) + ' ' + hhmm
  return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
}

function tickNumber(value: unknown, decimals: number): string {
  const n = finiteOrNull(value)
  if (n === null) return ''
  const d = Math.abs(n) >= 100 ? 0 : Math.min(Math.max(0, decimals), 2)
  return String(Number(n.toFixed(d)))
}

function tooltipBase(trigger: 'axis' | 'item'): Record<string, any> {
  return {
    trigger,
    confine: true,
    backgroundColor: 'rgba(255,255,255,0.97)',
    borderColor: '#e2e8f0',
    borderWidth: 1,
    padding: [8, 10],
    textStyle: { fontSize: 12, color: TEXT, fontFamily: FONT },
    extraCssText: 'max-width:320px;white-space:normal;word-break:break-word;line-height:19px;box-shadow:0 8px 24px rgba(15,23,42,0.12);'
  }
}

/** 柱状图 / 折线图（含横向柱、堆叠柱、分系列图例由外部 HTML 渲染）。 */
export function buildCartesianOption(model: BarLineModel): Record<string, any> {
  const span = model.timestamps.length > 1 ? Math.max(...model.timestamps) - Math.min(...model.timestamps) : 0
  const allMidnight = model.timestamps.length > 0 && model.timestamps.every((ms) => { const d = new Date(ms); return d.getHours() === 0 && d.getMinutes() === 0 && d.getSeconds() === 0 })
  const catCount = model.categories.length
  const maxCatLen = model.categories.reduce((m, c) => Math.max(m, String(c).length), 0)
  const wrapCatLabels = model.chartType === 'bar' && !model.horizontal && (catCount > 6 || maxCatLen > 5)
  const horizontalCat = model.chartType === 'bar' && model.horizontal
  const zeroBase = { min: 0, axisLine: { show: false }, axisTick: { show: false } }

  const tooltip = tooltipBase('axis')
  tooltip.formatter = (params: any) => {
    const arr = Array.isArray(params) ? params : [params]
    if (!arr.length) return ''
    const first: any = arr[0]
    const head = model.chartType === 'line' ? tickTime(Number(first.value && first.value[0]), Number.MAX_SAFE_INTEGER, allMidnight) : String(first.axisValueLabel ?? first.axisValue ?? '')
    const lines = arr.map((p: any) => {
      const vals = p.value && Array.isArray(p.value) ? p.value : [p.value]
      const raw = model.chartType === 'line' ? vals[1] : p.value
      return (p.marker || '') + escapeHtml(p.seriesName || '') + ': ' + escapeHtml(fmtWithUnit(raw, model.decimals, model.unit))
    })
    return ['<span style="font-weight:600">' + escapeHtml(head) + '</span>', ...lines].join('<br/>')
  }

  const labelFormatter = (p: any) => {
    const vals = p.value && Array.isArray(p.value) ? p.value : [p.value]
    const raw = model.chartType === 'line' ? vals[1] : p.value
    const n = finiteOrNull(raw)
    return n === null ? '' : fmt(n, model.decimals)
  }

  const series = model.series.map((s) => {
    const common: Record<string, any> = {
      name: s.name,
      color: s.color,
      emphasis: { focus: 'series' },
      label: {
        show: model.showLabels,
        position: model.chartType === 'line' ? 'top' : (model.horizontal ? 'right' : 'top'),
        fontSize: 10,
        color: TEXT,
        fontFamily: FONT,
        formatter: labelFormatter
      }
    }
    if (model.chartType === 'line') {
      return {
        ...common,
        type: 'line',
        data: s.values.map((v, i) => [model.timestamps[i], v]),
        connectNulls: false,
        smooth: false,
        showSymbol: true,
        symbol: 'circle',
        symbolSize: 7,
        lineStyle: { width: 2, color: s.color, type: 'solid' },
        itemStyle: { color: s.color, borderColor: '#ffffff', borderWidth: 1 },
        emphasis: { focus: 'series', scale: 1.2 }
      }
    }
    return {
      ...common,
      type: 'bar',
      stack: model.stacked && model.series.length > 1 ? 'total' : undefined,
      barMaxWidth: 42,
      barGap: '16%',
      itemStyle: { color: s.color, borderRadius: model.horizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] },
      data: s.values.map((v) => v === null ? null : v)
    }
  })

  if (model.chartType === 'line') {
    return {
      animation: false,
      color: model.series.map((s) => s.color),
      tooltip,
      grid: { left: 62, right: 26, top: 26, bottom: 56, containLabel: false },
      xAxis: {
        type: 'time',
        name: model.categoryAxisName,
        nameLocation: 'middle',
        nameGap: 36,
        nameTextStyle: { ...AXIS_NAME_STYLE },
        axisLine: { show: true, lineStyle: { color: AXIS_LINE } },
        axisTick: { show: false },
        axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, hideOverlap: true, formatter: (val: any) => tickTime(Number(val), span, allMidnight) },
        splitLine: { show: false },
        axisPointer: { show: true, snap: true, label: { show: true, formatter: (p: any) => tickTime(Number(p.value), span, allMidnight) } }
      },
      yAxis: {
        type: 'value',
        name: model.valueAxisName,
        nameLocation: 'middle',
        nameRotate: 90,
        nameGap: 46,
        nameTextStyle: { ...AXIS_NAME_STYLE, width: 90, overflow: 'break' },
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, formatter: (val: any) => tickNumber(val, model.decimals) },
        splitLine: { show: true, lineStyle: { color: SPLIT_LINE } }
      },
      series
    }
  }

  if (horizontalCat) {
    return {
      animation: false,
      color: model.series.map((s) => s.color),
      tooltip,
      grid: { left: 132, right: 30, top: 18, bottom: 50, containLabel: false },
      xAxis: {
        type: 'value',
        name: model.valueAxisName,
        nameLocation: 'middle',
        nameGap: 34,
        nameTextStyle: { ...AXIS_NAME_STYLE },
        ...zeroBase,
        axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, formatter: (val: any) => tickNumber(val, model.decimals) },
        splitLine: { show: true, lineStyle: { color: SPLIT_LINE } }
      },
      yAxis: {
        type: 'category',
        data: model.categories,
        inverse: true,
        name: model.categoryAxisName,
        nameLocation: 'middle',
        nameRotate: 90,
        nameGap: 112,
        nameTextStyle: { ...AXIS_NAME_STYLE, width: 160, overflow: 'break' },
        axisLine: { show: true, lineStyle: { color: AXIS_LINE } },
        axisTick: { show: false },
        axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, interval: 0, width: 100, overflow: 'break', lineHeight: 14 },
        splitLine: { show: false }
      },
      series
    }
  }

  const xNameGap = wrapCatLabels ? 56 : 34
  return {
    animation: false,
    color: model.series.map((s) => s.color),
    tooltip,
    grid: { left: 62, right: 24, top: 24, bottom: wrapCatLabels ? 76 : 54, containLabel: false },
    xAxis: {
      type: 'category',
      data: model.categories,
      name: model.categoryAxisName,
      nameLocation: 'middle',
      nameGap: xNameGap,
      nameTextStyle: { ...AXIS_NAME_STYLE, width: 220, overflow: 'break' },
      axisLine: { show: true, lineStyle: { color: AXIS_LINE } },
      axisTick: { show: false },
      axisLabel: {
        color: MUTED, fontSize: 11, fontFamily: FONT, interval: 0, lineHeight: 14,
        ...(wrapCatLabels ? { width: 82, overflow: 'break' } : {})
      },
      splitLine: { show: false }
    },
    yAxis: {
      type: 'value',
      name: model.valueAxisName,
      nameLocation: 'middle',
      nameRotate: 90,
      nameGap: 46,
      nameTextStyle: { ...AXIS_NAME_STYLE, width: 90, overflow: 'break' },
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, formatter: (val: any) => tickNumber(val, model.decimals) },
      splitLine: { show: true, lineStyle: { color: SPLIT_LINE } }
    },
    series
  }
}

/** 饼图（扇区仅取正值；负值/缺失/零值已在模型层排除并写入提示，不补 0）。 */
export function buildPieOption(model: PieModel): Record<string, any> {
  const tooltip = tooltipBase('item')
  tooltip.formatter = (p: any) => {
    const percent = finiteOrNull(p.percent)
    return (p.marker || '') + '<span style="font-weight:600">' + escapeHtml(p.name) + '</span><br/>'
      + escapeHtml(model.measureLabel) + ': ' + escapeHtml(fmtWithUnit(p.value, model.decimals, model.unit))
      + (percent === null ? '' : '（' + percent.toFixed(1) + '%）')
  }
  return {
    animation: false,
    color: model.slices.map((s) => s.color),
    tooltip,
    series: [{
      name: model.measureLabel,
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '50%'],
      minAngle: 3,
      avoidLabelOverlap: true,
      stillShowZeroSum: false,
      label: { show: true, formatter: (p: any) => { const n = finiteOrNull(p.percent); return n === null ? '' : n.toFixed(1) + '%' }, fontSize: 11, color: TEXT, fontFamily: FONT },
      labelLine: { show: true, length: 8, length2: 6, lineStyle: { color: AXIS_LINE } },
      itemStyle: { borderColor: '#ffffff', borderWidth: 2 },
      emphasis: { scale: false, label: { show: true, fontWeight: 600 } },
      data: model.slices.map((s) => ({ name: s.name, value: s.value, itemStyle: { color: s.color } }))
    }]
  }
}

/** 散点图（x/y/size 均为数值引用；缺失坐标的点不绘制，缺失 size 使用默认点大小）。 */
export function buildScatterOption(model: ScatterModel): Record<string, any> {
  const tooltip = tooltipBase('item')
  tooltip.formatter = (p: any) => {
    const value = Array.isArray(p.value) ? p.value : [p.value]
    const lines = [
      (p.marker || '') + '<span style="font-weight:600">' + escapeHtml(p.seriesName || '') + '</span>',
      escapeHtml(model.xLabel) + ': ' + escapeHtml(fmtWithUnit(value[0], model.xDecimals, model.xUnit)),
      escapeHtml(model.yLabel) + ': ' + escapeHtml(fmtWithUnit(value[1], model.yDecimals, model.yUnit))
    ]
    const sizeVal = p.data && typeof p.data === 'object' ? p.data.size : undefined
    if (sizeVal !== undefined && sizeVal !== null) {
      lines.push(escapeHtml(model.sizeLabel || '大小') + ': ' + escapeHtml(fmtWithUnit(sizeVal, model.sizeDecimals, model.sizeUnit)))
    }
    return lines.join('<br/>')
  }
  const series = model.series.map((s) => ({
    name: s.name,
    type: 'scatter',
    symbol: 'circle',
    symbolSize: model.hasSize ? (_value: any, params: any) => {
      const d = params && params.data
      return d && typeof d === 'object' && typeof d.symbolSize === 'number' ? d.symbolSize : 8
    } : 9,
    itemStyle: { color: s.color, opacity: 0.82, borderColor: '#ffffff', borderWidth: 1 },
    emphasis: { itemStyle: { opacity: 1, borderWidth: 2 }, scale: 1.15 },
    data: s.points.map((p) => model.hasSize
      ? { value: [p.x, p.y], symbolSize: p.symbolSize, size: p.size }
      : { value: [p.x, p.y], symbolSize: 9 })
  }))
  return {
    animation: false,
    color: model.series.map((s) => s.color),
    tooltip,
    grid: { left: 62, right: 28, top: 24, bottom: 52, containLabel: false },
    xAxis: {
      type: 'value',
      name: model.xAxisName,
      nameLocation: 'middle',
      nameGap: 34,
      nameTextStyle: { ...AXIS_NAME_STYLE, width: 200, overflow: 'break' },
      scale: true,
      axisLine: { show: true, lineStyle: { color: AXIS_LINE } },
      axisTick: { show: false },
      axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, formatter: (val: any) => tickNumber(val, model.xDecimals) },
      splitLine: { show: true, lineStyle: { color: SPLIT_LINE } }
    },
    yAxis: {
      type: 'value',
      name: model.yAxisName,
      nameLocation: 'middle',
      nameRotate: 90,
      nameGap: 48,
      nameTextStyle: { ...AXIS_NAME_STYLE, width: 160, overflow: 'break' },
      scale: true,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: MUTED, fontSize: 11, fontFamily: FONT, formatter: (val: any) => tickNumber(val, model.yDecimals) },
      splitLine: { show: true, lineStyle: { color: SPLIT_LINE } }
    },
    series
  }
}
