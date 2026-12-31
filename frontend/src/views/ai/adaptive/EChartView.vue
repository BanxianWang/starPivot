<template>
  <div ref="hostRef" class="echart-view" data-testid="echart-host" role="img" :aria-label="ariaLabel"></div>
</template>

<script setup lang="ts">
/**
 * T58 本地 ECharts 6 SVG 渲染器（无 CDN、无外链）。
 * 只接收 chartOption.ts 生成的声明式 option；不自行取数、不计算业务值。
 * 使用 SVG 渲染：中文清晰、可检视文本/几何、便于后续同源导出复用。
 */
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart, ScatterChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'

echarts.use([BarChart, LineChart, PieChart, ScatterChart, GridComponent, TooltipComponent, SVGRenderer])

defineOptions({ name: 'AdaptiveEChart' })

const props = withDefaults(defineProps<{ option: Record<string, any>; ariaLabel?: string }>(), { ariaLabel: '看板图表' })
const hostRef = ref<HTMLElement | null>(null)
let chart: echarts.ECharts | null = null
let observer: ResizeObserver | null = null

const applyOption = () => {
  const el = hostRef.value
  if (!el || !props.option) return
  try {
    if (!chart) {
      chart = echarts.init(el, undefined, { renderer: 'svg' })
    }
    chart.setOption(props.option, { notMerge: true })
    chart.resize()
  } catch (err) {
    // 渲染失败不抛出到页面，由空容器 + 模型层提示兜底；保留控制台诊断。
    console.error('[AdaptiveEChart] render failed', err)
  }
}

const resizeChart = () => {
  if (chart) {
    try { chart.resize() } catch (err) { console.error('[AdaptiveEChart] resize failed', err) }
  }
}

onMounted(() => {
  applyOption()
  const el = hostRef.value
  if (el && typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(() => resizeChart())
    observer.observe(el)
  }
})

watch(() => props.option, () => {
  nextTick(() => { applyOption() })
})

onBeforeUnmount(() => {
  if (observer) { observer.disconnect(); observer = null }
  if (chart) { chart.dispose(); chart = null }
})
</script>

<style scoped lang="scss">
.echart-view { display: block; width: 100%; height: 100%; min-height: 168px; min-width: 0; }
</style>
