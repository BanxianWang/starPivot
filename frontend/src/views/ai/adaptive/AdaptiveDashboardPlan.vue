<template>
  <div
    class="dashboard-view"
    data-testid="dashboard-plan"
    :data-plan-fingerprint="planFingerprint"
    :data-dataset-fingerprint="view.binding.fingerprint"
    :data-adjustments="view.adjusted ? '1' : '0'"
  >
    <div v-if="degraded" class="plan-banner plan-banner--warn" data-testid="dashboard-degraded" role="status">
      <strong>看板方案已安全降级</strong>
      <p>{{ result.reason || '看板方案校验未通过，已降级为基础明细表格。' }}</p>
    </div>

    <DatasetIssueBanner :result="result" />

    <div v-if="regenerating" class="plan-banner plan-banner--info" data-testid="regenerating" role="status">
      <strong>正在重新生成看板方案…</strong>
      <p>当前图表仍基于同一轮已校验数据展示；重新生成只替换卡片方案，不改变数据、筛选与同源绑定。</p>
    </div>

    <div v-if="view.bindingError" class="plan-banner plan-banner--error" data-testid="binding-error" role="alert">
      <strong>无法渲染看板</strong>
      <p>{{ view.bindingError }}</p>
    </div>

    <template v-else>
      <article class="plan-header-card">
        <div class="plan-header__top">
          <div class="plan-header__titles">
            <h2 class="plan-title" data-testid="plan-title">{{ view.title }}</h2>
            <p v-if="view.subtitle" class="plan-subtitle">{{ view.subtitle }}</p>
          </div>
          <div class="plan-badges">
            <span class="plan-badge plan-badge--kind">自适应看板</span>
            <span class="plan-badge" data-testid="plan-card-count">{{ view.cards.length }} 张卡片</span>
            <span v-if="view.adjusted" class="plan-badge plan-badge--adjusted" data-testid="plan-adjusted-badge">已手动调整</span>
          </div>
        </div>
        <p class="plan-binding" data-testid="plan-binding">
          同源绑定：轮次 {{ view.binding.turnId }} · 数据指纹 {{ fingerprint }} · {{ view.binding.rowCount }} 行 × {{ view.binding.columnCount }} 列<template v-if="hasActiveFilters"> · 筛选后 {{ view.binding.filteredRowCount }} 行</template>
        </p>
        <p class="plan-meta" data-testid="plan-as-of">数据截止：{{ view.dataAsOf || '未返回' }}<span v-if="planFingerprint"> · 方案指纹 {{ planFpShort }}</span></p>
        <p class="plan-meta" data-testid="plan-sources">来源：{{ view.sources.join('、') || '未返回' }}</p>
        <div class="plan-toolbar">
          <button
            v-if="regenerateEnabled"
            type="button"
            class="toolbar-btn toolbar-btn--primary"
            data-testid="regenerate-plan"
            :disabled="regenerating || exportingPdf"
            @click="onRegenerate"
          >{{ regenerating ? '重新生成中…' : '重新生成方案' }}</button>
          <button
            type="button"
            class="toolbar-btn toolbar-btn--export"
            data-testid="export-pdf-button"
            :disabled="!canExportPdf"
            :title="exportButtonTitle"
            :aria-busy="exportingPdf ? 'true' : 'false'"
            @click="handleExportPdf"
          >{{ exportingPdf ? '正在导出…' : '导出 PDF' }}</button>
          <button
            v-if="view.adjusted"
            type="button"
            class="toolbar-btn"
            data-testid="reset-adjustments"
            :disabled="regenerating || exportingPdf"
            @click="resetAdjustments"
          >恢复 AI 原始方案</button>
          <span class="toolbar-hint">切换类型 / 前移后移只改展示，不改数据与筛选；重新生成只重规划方案，不重新取数。</span>
        </div>
        <div
          v-if="exportingPdf || exportMessage || exportError"
          class="export-status"
          :class="{ 'export-status--error': !!exportError, 'export-status--ok': !!exportMessage && !exportError }"
          data-testid="plan-export-status"
          role="status"
          aria-live="polite"
        >
          <template v-if="exportingPdf">
            <span class="export-status__text">{{ exportPhase }}</span>
            <span v-if="exportProgress > 0" class="export-status__pct" data-testid="plan-export-progress">{{ exportProgress }}%</span>
            <span v-if="exportProgress > 0" class="export-progress" aria-hidden="true"><i :style="{ width: exportProgress + '%' }"></i></span>
          </template>
          <span v-else-if="exportError" data-testid="plan-export-error">{{ exportError }}</span>
          <span v-else data-testid="plan-export-done">{{ exportMessage }}</span>
        </div>
      </article>

      <div v-if="view.adjusted" class="adjust-note" data-testid="adjust-note" role="status">
        已按你的操作调整显示（切换图表类型 / 卡片重排）；数据、筛选、同源指纹与所有数值均未改变。
      </div>

      <div class="dashboard-grid" data-testid="dashboard-grid" :style="gridStyle">
        <section
          v-for="(card, index) in view.cards"
          :key="card.cardId"
          class="dash-card"
          :class="['dash-card--' + card.type, 'dash-card--state-' + card.state]"
          :style="cardStyle(card)"
          :data-testid="'dash-card-' + card.cardId"
          :data-card-id="card.cardId"
          :data-card-type="card.type"
          :data-original-type="card.originalType"
          :data-state="card.state"
          :data-render-kind="card.renderKind"
          :data-layout="layoutAttr(card)"
          :data-index="index"
        >
          <header class="dash-card__head">
            <div class="dash-card__titles">
              <div class="dash-card__chips">
                <span class="type-chip">{{ chartTypeLabel(card.type) }}</span>
                <span v-if="card.changedType" class="mini-chip mini-chip--changed">已切换（原{{ chartTypeLabel(card.originalType) }}）</span>
                <span v-if="card.degrade" class="mini-chip mini-chip--degrade">已降级</span>
                <span v-else-if="card.fallback" class="mini-chip mini-chip--fallback">显式表格</span>
              </div>
              <h3 class="dash-card__title" :title="card.title">{{ card.title }}</h3>
            </div>
            <div class="dash-card__tools">
              <select
                v-if="card.typeOptions.length > 1"
                class="type-select"
                data-testid="card-type-select"
                :aria-label="'切换图表类型：' + card.title"
                :value="card.type"
                :disabled="!canInteract"
                @change="onTypeChange(card, $event)"
              >
                <option v-for="t in card.typeOptions" :key="t" :value="t">{{ chartTypeLabel(t) }}</option>
              </select>
              <template v-if="view.cards.length > 1">
                <button
                  type="button"
                  class="tool-btn"
                  data-testid="card-move-prev"
                  :disabled="!canInteract || index === 0"
                  :aria-label="'将「' + card.title + '」前移'"
                  title="与上一张卡片交换位置"
                  @click="move(card, 'prev')"
                >前移</button>
                <button
                  type="button"
                  class="tool-btn"
                  data-testid="card-move-next"
                  :disabled="!canInteract || index === view.cards.length - 1"
                  :aria-label="'将「' + card.title + '」后移'"
                  title="与下一张卡片交换位置"
                  @click="move(card, 'next')"
                >后移</button>
              </template>
            </div>
          </header>

          <div class="dash-card__body" :class="'dash-card__body--' + card.renderKind">
            <template v-if="card.renderKind === 'echarts' && card.echartsOption">
              <div v-if="card.showLegend && card.legend.length" class="dash-legend" data-testid="card-legend" role="list" aria-label="图例">
                <span v-for="item in card.legend" :key="item.name" class="legend-item" role="listitem">
                  <i class="legend-dot" :style="{ backgroundColor: item.color }"></i>
                  <span class="legend-name">{{ item.name }}</span>
                  <span v-if="item.valueText" class="legend-value">{{ item.valueText }}<template v-if="item.percentText"> · {{ item.percentText }}</template></span>
                </span>
              </div>
              <EChartView
                :key="card.cardId + '-' + card.type"
                :option="card.echartsOption"
                :aria-label="card.title + '（' + chartTypeLabel(card.type) + '）'"
                class="dash-chart"
              />
            </template>

            <div v-else-if="card.renderKind === 'kpi' && card.kpi" class="kpi-box" :class="{ 'kpi-box--missing': card.kpi.isMissing }" data-testid="kpi-card">
              <div class="kpi-label">{{ card.kpi.label }}</div>
              <div class="kpi-value-row">
                <span class="kpi-value" data-testid="kpi-value">{{ card.kpi.valueText }}</span>
                <span v-if="card.kpi.unit" class="kpi-unit" data-testid="kpi-unit">{{ card.kpi.unit }}</span>
              </div>
              <div class="kpi-meta">
                <code>{{ card.kpi.formula }}</code>
                <span>{{ card.kpi.nullPolicyText }}</span>
                <span>{{ card.kpi.rowCount }} 行重算</span>
              </div>
            </div>

            <div v-else-if="card.renderKind === 'table' && card.table" class="table-wrap" data-testid="data-table-wrap">
              <div v-if="card.degrade" class="degrade-box" role="status" data-testid="card-degrade">
                <strong>已降级为基础表格</strong>
                <p>{{ card.degrade.reason }}</p>
              </div>
              <div class="table-scroller" :style="{ maxHeight: tableMaxHeight(card) + 'px' }">
                <table class="data-table" data-testid="data-table">
                  <thead>
                    <tr>
                      <th v-for="col in card.table.columns" :key="col.path" :title="col.title">{{ col.label }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="row in card.table.rows" :key="row.key">
                      <td v-for="(cell, ci) in row.cells" :key="ci" :class="{ 'cell-missing': cell.isMissing }">{{ cell.text }}</td>
                    </tr>
                    <tr v-if="!card.table.rows.length">
                      <td :colspan="tableColspan(card)" class="table-empty">当前筛选条件下无记录</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>

            <div v-else class="card-error" role="alert" data-testid="card-error">
              <strong>该卡片暂无法渲染</strong>
              <p v-for="(n, ni) in card.notices" :key="n.code + ni">{{ n.text }}</p>
            </div>
          </div>

          <div v-if="card.notices.length && card.renderKind !== 'none'" class="card-notices" data-testid="card-notices">
            <p v-for="(n, ni) in card.notices" :key="n.code + ni" class="notice" :class="'notice--' + n.level" role="status">{{ n.text }}</p>
          </div>

          <footer v-if="card.fallback || card.note" class="dash-card__foot">
            <p v-if="card.fallback" class="fallback-reason">显式降级说明：{{ card.fallback.reason }}</p>
            <p v-if="card.note" class="card-note">{{ card.note }}</p>
          </footer>
        </section>
      </div>

      <section class="plan-section" data-testid="plan-measures">
        <div class="section-heading">指标口径 <span>由同源行集按 measureId 重算 · 方案不含数值</span></div>
        <ul v-if="view.measures.length" class="measure-list">
          <li v-for="m in view.measures" :key="m.measureId">
            <strong>{{ m.label }}</strong>
            <code>{{ m.formula }}</code>
            <span v-if="m.unit" class="unit-chip">{{ m.unit }}</span>
            <span class="measure-meta">{{ m.measureId }} · {{ m.nullPolicyText }}</span>
          </li>
        </ul>
        <p v-else class="section-empty">本方案未声明聚合度量（明细表格或显式降级，不编造指标卡数值）。</p>
      </section>

      <section class="plan-section" data-testid="plan-filters">
        <div class="section-heading">全局筛选 <span>仅引用已校验字段；切换/重排不改筛选</span></div>
        <div v-if="view.filters.length" class="filter-chips">
          <span v-for="(f, i) in view.filters" :key="i" class="filter-chip" :class="{ 'filter-chip--inactive': !f.applied }">{{ f.display }}<template v-if="!f.applied">（条件值未提供，未生效）</template></span>
        </div>
        <p v-else class="section-empty">未指定全局筛选</p>
      </section>

      <section v-if="view.qualityNotices.length" class="plan-section" data-testid="quality-notices">
        <div class="section-heading">数据质量提示 <span>与左栏结论同源</span></div>
        <ul class="notes-list">
          <li v-for="(q, i) in view.qualityNotices" :key="q.code + i">{{ q.text }}</li>
        </ul>
      </section>

      <section v-if="view.conflicts.length" class="plan-section conflict-card" data-testid="chart-conflicts">
        <div class="section-heading">冲突并列披露 <span>{{ view.conflicts.length }} 条 · 两侧原样保留，不裁决</span></div>
        <article v-for="(conflict, index) in view.conflicts" :key="conflict.pointer + ':' + index" class="conflict-item" data-testid="chart-conflict-item">
          <header class="conflict-item__head">
            <span class="conflict-topic">{{ conflict.topic }}</span>
            <span v-if="conflict.subject" class="conflict-subject">对象：{{ conflict.subject }}</span>
            <span class="conflict-source">{{ conflict.tool }} · {{ conflict.pointer }}</span>
          </header>
          <div class="conflict-sides">
            <div class="conflict-side conflict-side--a" data-testid="chart-conflict-side-a">
              <span class="conflict-side__label">来源 A</span>
              <p>{{ conflict.sideA }}</p>
            </div>
            <div class="conflict-side conflict-side--b" data-testid="chart-conflict-side-b">
              <span class="conflict-side__label">来源 B</span>
              <p>{{ conflict.sideB }}</p>
            </div>
          </div>
          <p v-if="conflict.action" class="conflict-action">处理口径：{{ conflict.action }}</p>
        </article>
      </section>

      <details v-if="view.datasetWarnings.length || view.datasetUndetermined.length" class="plan-section evidence-card" data-testid="chart-warnings">
        <summary>取数提示：警告 {{ view.datasetWarnings.length }} 条 · 未判定 {{ view.datasetUndetermined.length }} 条（原样披露）</summary>
        <ul class="evidence-list">
          <li v-for="(item, index) in view.datasetWarnings" :key="'w' + index">
            <span class="evidence-tag">警告</span> <strong>{{ item.code }}</strong><template v-if="item.field"> · {{ item.field }}</template><template v-if="item.tool"> · {{ item.tool }}</template><template v-if="item.pointer"> · {{ item.pointer }}</template>
            <p>{{ item.detail }}</p>
          </li>
          <li v-for="(item, index) in view.datasetUndetermined" :key="'u' + index">
            <span class="evidence-tag">未判定</span> <strong>{{ item.code }}</strong><template v-if="item.field"> · {{ item.field }}</template><template v-if="item.tool"> · {{ item.tool }}</template><template v-if="item.pointer"> · {{ item.pointer }}</template>
            <p>{{ item.detail }}</p>
          </li>
        </ul>
      </details>

      <section v-if="view.notes.length" class="plan-section" data-testid="plan-notes">
        <div class="section-heading">方案说明</div>
        <ul class="notes-list">
          <li v-for="(note, i) in view.notes" :key="i">{{ note }}</li>
        </ul>
      </section>

      <p class="plan-boundary-note" data-testid="chart-plan-boundary">
        T58：看板由同一轮已校验数据确定性渲染（数值/图元只来自 dataset.rows，缺失留空或显示“未知”、不补 0）；
        切换图表类型、前移后移与重新生成均不改变数据、筛选与同源绑定；导出 PDF 只读当前已校验数据与查看态，导出审计归后续任务。
      </p>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { AdaptivePlanResult, DashboardCardType, DashboardPresentation } from '@/api/ai/adaptive/types'
import { AdaptiveApi } from '@/api/ai/adaptive'
import { chartTypeLabel } from './chartPlan'
import { exportErrorText, runDashboardPdfExport } from './export'
import {
  applyAdjustments,
  buildDashboardView,
  emptyAdjustments,
  moveCard,
  setCardType,
  type CardView,
  type DashboardAdjustments
} from './chartModel'
import EChartView from './EChartView.vue'
import DatasetIssueBanner from './DatasetIssueBanner.vue'

defineOptions({ name: 'AdaptiveDashboardPlan' })

const props = withDefaults(defineProps<{
  result: AdaptivePlanResult
  regenerating?: boolean
  regenerateEnabled?: boolean
  conversationId?: number | null
  turnId?: number | null
  /** T64：从页面状态快照恢复的手动调整（仅类型覆盖/重排布局）；null 表示使用 AI 原始方案。 */
  initialAdjustments?: DashboardAdjustments | null
}>(), {
  regenerating: false,
  regenerateEnabled: true,
  conversationId: null,
  turnId: null,
  initialAdjustments: null
})
const emit = defineEmits<{ (e: 'regenerate'): void; (e: 'adjustments-change', value: DashboardAdjustments): void }>()

function cloneAdjustments(value: DashboardAdjustments | null | undefined): DashboardAdjustments {
  return {
    types: { ...(value?.types || {}) },
    layouts: JSON.parse(JSON.stringify(value?.layouts || {}))
  }
}
function publishAdjustments(next: DashboardAdjustments) {
  adjustments.value = next
  emit('adjustments-change', cloneAdjustments(next))
}

const adjustments = ref<DashboardAdjustments>(cloneAdjustments(props.initialAdjustments))

const basePres = computed<DashboardPresentation | null>(() => {
  const p: any = props.result?.presentation
  return p && p.kind === 'dashboard' ? (p as DashboardPresentation) : null
})
const dataset = computed(() => props.result.dataset)
const effectivePres = computed<DashboardPresentation | null>(() => basePres.value ? applyAdjustments(basePres.value, adjustments.value, dataset.value) : null)
const view = computed(() => buildDashboardView(dataset.value, effectivePres.value, basePres.value))

// ---- T59 / FR-49：当前看板导出 PDF（提交后台任务并轮询进度；服务端按已校验数据重算） ----
const exportingPdf = ref(false)
const exportProgress = ref(0)
const exportPhase = ref('')
const exportMessage = ref('')
const exportError = ref('')
let exportSeq = 0
function resetExportState() {
  exportSeq += 1
  exportingPdf.value = false
  exportProgress.value = 0
  exportPhase.value = ''
  exportMessage.value = ''
  exportError.value = ''
}
watch(() => props.result, () => {
  // T64：恢复时使用页面快照里的调整；新提问/重新生成后恢复 AI 原始布局（initialAdjustments 为 null）。
  adjustments.value = cloneAdjustments(props.initialAdjustments)
  resetExportState()
})

const degraded = computed(() => props.result.status === 'INVALID_PLAN' || props.result.generation?.stage === 'DEGRADED')
const canInteract = computed(() => !props.regenerating && !exportingPdf.value && !view.value.bindingError && view.value.cards.length > 0)
const fingerprint = computed(() => String(view.value.binding.fingerprint || '').slice(0, 12))
const planFingerprint = computed(() => String(props.result?.generation?.planFingerprint || ''))
const planFpShort = computed(() => planFingerprint.value ? planFingerprint.value.slice(0, 12) : '未生成')
const hasActiveFilters = computed(() => view.value.filters.some((f) => f.applied))

const gridStyle = computed(() => ({
  gridTemplateColumns: 'repeat(' + Math.max(1, Number(view.value.grid.columns) || 12) + ', minmax(0, 1fr))',
  gridAutoRows: 'minmax(' + Math.max(40, Number(view.value.grid.rowHeight) || 88) + 'px, auto)',
  gap: Math.max(0, Math.min(40, Number(view.value.grid.gap) || 0)) + 'px'
}))

const cardStyle = (card: CardView): Record<string, string> => {
  const x = Math.max(0, Math.min(11, Number(card.layout.x) || 0))
  const w = Math.max(1, Math.min(12 - x, Number(card.layout.w) || 1))
  const y = Math.max(0, Math.floor(Number(card.layout.y) || 0))
  const h = Math.max(1, Math.min(20, Number(card.layout.h) || 1))
  return { gridColumn: (x + 1) + ' / span ' + w, gridRow: (y + 1) + ' / span ' + h }
}
const layoutAttr = (card: CardView): string => [card.layout.x, card.layout.y, card.layout.w, card.layout.h].join(',')
const tableMaxHeight = (card: CardView): number => Math.max(120, (Number(card.layout.h) || 1) * (Number(view.value.grid.rowHeight) || 88) - 96)
const tableColspan = (card: CardView): number => Math.max(1, card.table ? card.table.columns.length : 1)

const move = (card: CardView, direction: 'prev' | 'next') => {
  if (!canInteract.value || !basePres.value) return
  publishAdjustments(moveCard(basePres.value, dataset.value, adjustments.value, card.cardId, direction))
}
const onTypeChange = (card: CardView, event: Event) => {
  if (!canInteract.value || !basePres.value) return
  const target = (event.target as HTMLSelectElement | null)?.value as DashboardCardType | undefined
  if (!target) return
  publishAdjustments(setCardType(basePres.value, dataset.value, adjustments.value, card.cardId, target))
}
const resetAdjustments = () => { publishAdjustments(emptyAdjustments()) }
const onRegenerate = () => { if (!props.regenerating && !exportingPdf.value) emit('regenerate') }

const exportDisabledReason = computed<string | null>(() => {
  if (props.conversationId == null) return '当前成果未绑定可导出的会话'
  if (props.turnId == null) return '当前成果缺少轮次编号，无法导出'
  if (view.value.bindingError) return '看板绑定校验未通过，无法导出'
  if (!view.value.cards.length) return '当前看板没有可导出的卡片'
  return null
})
const canExportPdf = computed(() => !exportingPdf.value && !props.regenerating && !exportDisabledReason.value && !!view.value)
const exportButtonTitle = computed(() => {
  if (exportingPdf.value) return '正在导出，请稍候…'
  if (props.regenerating) return '正在重新生成看板方案，暂不可导出'
  if (exportDisabledReason.value) return exportDisabledReason.value
  return `按当前右栏布局导出全部 ${view.value.cards.length} 张卡片为 A4 PDF（内嵌中文字体，含口径/来源/时间/页码，不含对话原文）`
})
function buildAdjustmentsParam() {
  const types: Record<string, string> = {}
  for (const [cardId, type] of Object.entries(adjustments.value.types || {})) {
    if (typeof type === 'string') types[cardId] = type
  }
  const layouts: Record<string, { x: number; y: number; w: number; h: number }> = {}
  for (const [cardId, rect] of Object.entries(adjustments.value.layouts || {})) {
    if (rect) layouts[cardId] = { x: Number(rect.x), y: Number(rect.y), w: Number(rect.w), h: Number(rect.h) }
  }
  return { types, layouts }
}
async function handleExportPdf() {
  if (!canExportPdf.value || props.conversationId == null || props.turnId == null) return
  const seq = ++exportSeq
  const conversationId = props.conversationId
  const turnId = props.turnId
  const cardCount = view.value.cards.length
  exportingPdf.value = true
  exportProgress.value = 0
  exportError.value = ''
  exportMessage.value = ''
  exportPhase.value = '正在提交后台导出任务…'
  try {
    // 统一后台任务链路（提交后立即返回、轮询进度、下载 .pdf）；按当前查看态透传声明式调整。
    const result = await runDashboardPdfExport({
      api: AdaptiveApi,
      conversationId,
      turnId,
      adjustments: buildAdjustmentsParam(),
      cardCount,
      title: view.value.title,
      isCancelled: () => seq !== exportSeq,
      onProgress: (p) => {
        if (seq !== exportSeq) return
        exportProgress.value = p.progress
        exportPhase.value = p.phase
      }
    })
    if (seq !== exportSeq) return
    exportProgress.value = 100
    exportPhase.value = ''
    exportMessage.value = result.message
  } catch (err: any) {
    if (seq !== exportSeq) return
    exportError.value = '导出失败：' + exportErrorText(err)
  } finally {
    if (seq === exportSeq) exportingPdf.value = false
  }
}
onBeforeUnmount(() => { exportSeq += 1 })

// 供验收夹具/调试读取生效视图与当前调整（不改变组件行为，也不向模板暴露写入口）。
defineExpose({ view, effectivePres, basePres, adjustments, canExportPdf, exportingPdf, exportPdf: handleExportPdf })
</script>

<style scoped lang="scss">
.dashboard-view { display: flex; flex-direction: column; gap: 14px; width: 100%; max-width: 1000px; margin: 0 auto; flex: 0 0 auto; color: var(--el-text-color-primary); }
.plan-banner { display: flex; flex-direction: column; gap: 3px; padding: 10px 12px; border-radius: 10px; font-size: 12px; line-height: 18px; }
.plan-banner strong { font-weight: 600; }
.plan-banner p { margin: 0; word-break: break-word; }
.plan-banner--warn { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); }
.plan-banner--info { color: var(--el-color-primary-dark-2, #1d4ed8); background: var(--el-color-primary-light-9, #eff6ff); border: 1px solid var(--el-color-primary-light-7, #bfdbfe); }
.plan-banner--error { color: var(--el-color-danger-dark-2, #b91c1c); background: var(--el-color-danger-light-9, #fef2f2); border: 1px solid var(--el-color-danger-light-5, #fecaca); }
.plan-header-card { padding: 14px 16px; border: 1px solid var(--el-border-color-lighter); border-radius: 14px; background: var(--el-bg-color); box-shadow: 0 6px 20px rgba(15, 23, 42, 0.04); }
.plan-header__top { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 10px 12px; }
.plan-header__titles { flex: 1 1 220px; min-width: 0; }
.plan-title { margin: 0; color: var(--el-text-color-primary); font-size: 18px; font-weight: 600; line-height: 26px; overflow-wrap: anywhere; word-break: break-word; }
.plan-subtitle { margin: 4px 0 0; color: var(--el-text-color-regular); font-size: 12px; line-height: 19px; overflow-wrap: anywhere; }
.plan-badges { display: flex; flex: 0 1 auto; flex-wrap: wrap; justify-content: flex-end; gap: 6px; }
.plan-badge { display: inline-flex; align-items: center; padding: 2px 8px; border-radius: 999px; border: 1px solid var(--el-border-color-lighter); color: var(--el-text-color-regular); background: var(--el-bg-color); font-size: 11px; line-height: 18px; white-space: nowrap; }
.plan-badge--kind { color: #2563eb; border-color: rgba(37, 99, 235, 0.25); background: rgba(37, 99, 235, 0.08); }
.plan-badge--adjusted { color: #7c3aed; border-color: rgba(124, 58, 237, 0.25); background: rgba(124, 58, 237, 0.08); }
.plan-binding { margin: 10px 0 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; overflow-wrap: anywhere; word-break: break-word; }
.plan-meta { margin: 3px 0 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; overflow-wrap: anywhere; word-break: break-word; }
.plan-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--el-border-color-lighter); }
.toolbar-btn { display: inline-flex; align-items: center; justify-content: center; height: 28px; padding: 0 12px; border: 1px solid var(--el-border-color); border-radius: 8px; color: var(--el-text-color-regular); background: var(--el-bg-color); font: inherit; font-size: 12px; line-height: 26px; cursor: pointer; transition: border-color 0.18s ease, color 0.18s ease, background 0.18s ease; white-space: nowrap; }
.toolbar-btn:hover:not(:disabled) { border-color: #2563eb; color: #2563eb; background: rgba(37, 99, 235, 0.05); }
.toolbar-btn--primary { border-color: #2563eb; color: #ffffff; background: #2563eb; }
.toolbar-btn--primary:hover:not(:disabled) { color: #ffffff; background: #1d4ed8; border-color: #1d4ed8; }
.toolbar-btn:disabled { cursor: not-allowed; opacity: 0.55; }
.toolbar-hint { flex: 1 1 200px; min-width: 0; color: var(--el-text-color-placeholder); font-size: 11px; line-height: 16px; overflow-wrap: anywhere; }
.toolbar-btn:focus-visible, .tool-btn:focus-visible, .type-select:focus-visible { outline: 2px solid #2563eb; outline-offset: 2px; }
.toolbar-btn--export { border-color: #2563eb; color: #eff6ff; background: #2563eb; font-weight: 600; }
.toolbar-btn--export:hover:not(:disabled) { color: #ffffff; background: #1d4ed8; border-color: #1d4ed8; }
.export-status { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; margin-top: 8px; padding: 7px 9px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; background: var(--el-fill-color-lighter); color: var(--el-text-color-regular); font-size: 11px; line-height: 16px; overflow-wrap: anywhere; }
.export-status--ok { color: #047857; background: #ecfdf5; border-color: #a7f3d0; }
.export-status--error { color: #b91c1c; background: #fef2f2; border-color: #fecaca; }
.export-status__text { flex: 1 1 180px; min-width: 0; overflow-wrap: anywhere; }
.export-status__pct { flex: 0 0 auto; font-variant-numeric: tabular-nums; font-weight: 600; }
.export-progress { display: block; flex: 1 1 100%; height: 4px; border-radius: 999px; background: rgba(37, 99, 235, 0.15); overflow: hidden; }
.export-progress i { display: block; height: 100%; border-radius: 999px; background: #2563eb; transition: width 0.2s ease; }
.adjust-note { padding: 7px 10px; border-radius: 8px; color: #5b21b6; background: rgba(124, 58, 237, 0.07); border: 1px solid rgba(124, 58, 237, 0.18); font-size: 12px; line-height: 18px; overflow-wrap: anywhere; }
.dashboard-grid { display: grid; width: 100%; align-items: stretch; min-width: 0; }
.dash-card { display: flex; flex-direction: column; min-width: 0; min-height: 0; padding: 11px 12px 10px; box-sizing: border-box; border: 1px solid var(--el-border-color-lighter); border-radius: 12px; background: var(--el-bg-color); box-shadow: 0 4px 14px rgba(15, 23, 42, 0.04); }
.dash-card--state-degraded { border-color: var(--el-color-warning-light-5); }
.dash-card--state-sparse { border-style: dashed; border-color: var(--el-border-color); }
.dash-card--state-error { border-color: var(--el-color-danger-light-5); }
.dash-card__head { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 5px 8px; flex: 0 0 auto; min-width: 0; }
.dash-card__titles { flex: 1 1 140px; min-width: 0; }
.dash-card__chips { display: flex; flex-wrap: wrap; align-items: center; gap: 4px; margin-bottom: 2px; }
.type-chip { display: inline-flex; align-items: center; padding: 1px 6px; border-radius: 4px; color: #2563eb; background: rgba(37, 99, 235, 0.1); font-size: 11px; line-height: 17px; white-space: nowrap; }
.mini-chip { display: inline-flex; align-items: center; padding: 1px 6px; border-radius: 4px; font-size: 10px; line-height: 16px; white-space: nowrap; }
.mini-chip--changed { color: #6d28d9; background: rgba(124, 58, 237, 0.1); }
.mini-chip--degrade { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); }
.mini-chip--fallback { color: var(--el-text-color-secondary); background: var(--el-fill-color-light); }
.dash-card__title { margin: 0; color: var(--el-text-color-primary); font-size: 13px; font-weight: 600; line-height: 19px; white-space: normal; overflow-wrap: anywhere; word-break: break-word; }
.dash-card__tools { display: flex; flex: 0 1 auto; flex-wrap: wrap; align-items: center; justify-content: flex-end; gap: 4px; }
.type-select { height: 26px; max-width: 96px; padding: 0 4px; box-sizing: border-box; border: 1px solid var(--el-border-color); border-radius: 6px; color: var(--el-text-color-regular); background: var(--el-bg-color); font: inherit; font-size: 11px; line-height: 22px; cursor: pointer; }
.type-select:disabled { cursor: not-allowed; opacity: 0.55; }
.tool-btn { display: inline-flex; align-items: center; justify-content: center; height: 26px; padding: 0 7px; box-sizing: border-box; border: 1px solid var(--el-border-color-lighter); border-radius: 6px; color: var(--el-text-color-regular); background: var(--el-bg-color); font: inherit; font-size: 11px; line-height: 24px; white-space: nowrap; cursor: pointer; transition: border-color 0.18s ease, color 0.18s ease; }
.tool-btn:hover:not(:disabled) { border-color: #2563eb; color: #2563eb; }
.tool-btn:disabled { cursor: not-allowed; opacity: 0.4; }
.dash-card__body { display: flex; flex: 1 1 auto; flex-direction: column; gap: 5px; min-width: 0; min-height: 176px; padding-top: 6px; }
.dash-card__body--kpi, .dash-card__body--table { min-height: 0; }
.dash-card__body--none { min-height: 0; }
.dash-legend { display: flex; flex: 0 0 auto; flex-wrap: wrap; align-items: center; gap: 3px 10px; padding: 4px 7px; border-radius: 7px; color: var(--el-text-color-regular); background: var(--el-fill-color-lighter); font-size: 11px; line-height: 16px; }
.legend-item { display: inline-flex; flex-wrap: wrap; align-items: center; gap: 4px; min-width: 0; max-width: 100%; white-space: normal; overflow-wrap: anywhere; word-break: break-word; }
.legend-dot { display: inline-block; flex: 0 0 auto; width: 8px; height: 8px; border-radius: 50%; }
.legend-name { color: var(--el-text-color-primary); font-weight: 500; white-space: normal; overflow-wrap: anywhere; word-break: break-word; }
.legend-value { color: var(--el-text-color-secondary); white-space: normal; overflow-wrap: anywhere; }
.dash-chart { flex: 1 1 auto; display: flex; width: 100%; min-height: 176px; min-width: 0; }
.dash-chart :deep(.echart-view) { flex: 1 1 auto; width: 100%; height: auto; min-height: 176px; }
.kpi-box { display: flex; flex-direction: column; justify-content: center; gap: 4px; flex: 1 1 auto; min-height: 88px; padding: 4px 2px; }
.kpi-label { color: var(--el-text-color-secondary); font-size: 12px; line-height: 17px; overflow-wrap: anywhere; }
.kpi-value-row { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 6px; min-width: 0; }
.kpi-value { color: #0f172a; font-size: 30px; font-weight: 700; line-height: 36px; letter-spacing: -0.02em; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.kpi-box--missing .kpi-value { color: var(--el-text-color-placeholder); font-weight: 600; font-size: 24px; }
.kpi-unit { color: var(--el-text-color-secondary); font-size: 13px; font-weight: 500; line-height: 18px; }
.kpi-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 3px 8px; color: var(--el-text-color-secondary); font-size: 11px; line-height: 16px; }
.kpi-meta code { padding: 0 4px; border-radius: 4px; color: var(--el-text-color-primary); background: var(--el-fill-color-light); font-size: 10px; overflow-wrap: anywhere; }
.table-wrap { display: flex; flex-direction: column; gap: 5px; flex: 1 1 auto; min-width: 0; min-height: 0; }
.degrade-box { flex: 0 0 auto; padding: 6px 8px; border-radius: 7px; color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); font-size: 11px; line-height: 16px; }
.degrade-box strong { font-weight: 600; }
.degrade-box p { margin: 2px 0 0; overflow-wrap: anywhere; }
.table-scroller { flex: 1 1 auto; min-width: 0; overflow: auto; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; background: var(--el-bg-color); }
.data-table { width: 100%; border-collapse: collapse; font-size: 11px; line-height: 16px; }
.data-table th { position: sticky; top: 0; z-index: 1; padding: 5px 7px; color: var(--el-text-color-secondary); background: var(--el-fill-color-light); font-weight: 600; text-align: left; white-space: normal; overflow-wrap: anywhere; border-bottom: 1px solid var(--el-border-color-lighter); }
.data-table td { padding: 4px 7px; color: var(--el-text-color-regular); text-align: left; vertical-align: top; white-space: normal; overflow-wrap: anywhere; border-bottom: 1px solid var(--el-fill-color-lighter); }
.data-table tbody tr:last-child td { border-bottom: none; }
.data-table .cell-missing { color: var(--el-text-color-placeholder); font-style: italic; }
.data-table .table-empty { padding: 14px 8px; color: var(--el-text-color-placeholder); text-align: center; font-size: 12px; }
.card-notices { display: flex; flex-direction: column; gap: 3px; flex: 0 0 auto; margin-top: 6px; }
.notice { margin: 0; padding: 4px 7px; border-radius: 6px; font-size: 11px; line-height: 16px; white-space: normal; overflow-wrap: anywhere; word-break: break-word; }
.notice--warn { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); }
.notice--info { color: var(--el-text-color-secondary); background: var(--el-fill-color-lighter); }
.dash-card__foot { flex: 0 0 auto; margin-top: 6px; padding-top: 6px; border-top: 1px dashed var(--el-border-color-lighter); color: var(--el-text-color-secondary); font-size: 11px; line-height: 16px; overflow-wrap: anywhere; }
.dash-card__foot p { margin: 0; }
.dash-card__foot .fallback-reason { color: var(--el-color-warning-dark-2); }
.dash-card__foot .card-note { margin-top: 2px; }
.card-error { padding: 10px; border-radius: 8px; color: var(--el-color-danger-dark-2, #b91c1c); background: var(--el-color-danger-light-9, #fef2f2); font-size: 12px; line-height: 18px; }
.card-error strong { display: block; margin-bottom: 4px; }
.card-error p { margin: 2px 0 0; overflow-wrap: anywhere; }
.plan-section { padding: 12px 14px; border: 1px solid var(--el-border-color-lighter); border-radius: 12px; background: var(--el-bg-color); }
.section-heading { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px 10px; margin-bottom: 8px; color: var(--el-text-color-primary); font-size: 13px; font-weight: 600; }
.section-heading span { color: var(--el-text-color-secondary); font-size: 11px; font-weight: 400; text-align: right; }
.section-empty { margin: 0; color: var(--el-text-color-placeholder); font-size: 12px; line-height: 20px; }
.measure-list, .notes-list { display: flex; flex-direction: column; gap: 5px; margin: 0; padding: 0; list-style: none; color: var(--el-text-color-regular); font-size: 12px; line-height: 19px; }
.measure-list li { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; }
.measure-list code { padding: 1px 6px; border-radius: 4px; background: var(--el-fill-color-light); color: var(--el-text-color-primary); font-size: 11px; }
.unit-chip { display: inline-flex; align-items: center; padding: 0 5px; border-radius: 4px; color: var(--el-color-success-dark-2); background: var(--el-color-success-light-9); font-size: 11px; line-height: 18px; }
.measure-meta { color: var(--el-text-color-placeholder); font-size: 11px; overflow-wrap: anywhere; }
.filter-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.filter-chip { display: inline-flex; align-items: center; max-width: 100%; padding: 3px 9px; border-radius: 999px; color: #2563eb; background: rgba(37, 99, 235, 0.1); font-size: 12px; line-height: 18px; overflow-wrap: anywhere; word-break: break-word; }
.filter-chip--inactive { color: var(--el-text-color-secondary); background: var(--el-fill-color-light); }
.notes-list li { position: relative; padding-left: 11px; overflow-wrap: anywhere; word-break: break-word; }
.notes-list li::before { position: absolute; top: 8px; left: 1px; width: 4px; height: 4px; border-radius: 50%; background: #2563eb; content: ''; }
.plan-boundary-note { display: flex; align-items: flex-start; margin: 0; padding: 8px 10px; border-radius: 8px; color: var(--el-text-color-secondary); background: var(--el-fill-color-lighter); font-size: 11px; line-height: 18px; overflow-wrap: anywhere; }
.conflict-card { display: flex; flex-direction: column; gap: 8px; }
.conflict-item { display: flex; flex-direction: column; gap: 6px; padding: 9px 10px; border: 1px solid var(--el-color-warning-light-5); border-radius: 10px; background: var(--el-color-warning-light-9); }
.conflict-item__head { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px; font-size: 12px; line-height: 18px; }
.conflict-topic { padding: 1px 6px; border-radius: 4px; background: var(--el-color-warning-light-8); color: var(--el-color-warning-dark-2); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; }
.conflict-subject { color: var(--el-text-color-primary); font-weight: 600; }
.conflict-source { color: var(--el-text-color-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; overflow-wrap: anywhere; }
.conflict-sides { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 8px; }
.conflict-side { padding: 6px 8px; border-radius: 8px; background: var(--el-bg-color); font-size: 12px; line-height: 18px; }
.conflict-side p { margin: 3px 0 0; overflow-wrap: anywhere; word-break: break-word; }
.conflict-side__label { display: block; margin-bottom: 2px; color: var(--el-text-color-secondary); font-size: 11px; font-weight: 600; }
.conflict-action { margin: 0; color: var(--el-text-color-secondary); font-size: 11px; line-height: 17px; overflow-wrap: anywhere; }
.evidence-card summary { cursor: pointer; color: var(--el-text-color-secondary); font-size: 12px; line-height: 19px; }
.evidence-list { display: flex; flex-direction: column; gap: 6px; margin: 8px 0 0; padding: 0; list-style: none; color: var(--el-text-color-regular); font-size: 12px; line-height: 18px; }
.evidence-list li { overflow-wrap: anywhere; word-break: break-word; }
.evidence-list p { margin: 2px 0 0; color: var(--el-text-color-secondary); }
.evidence-tag { display: inline-block; padding: 0 5px; border-radius: 4px; background: var(--el-fill-color-light); color: var(--el-text-color-secondary); font-size: 11px; }
</style>
