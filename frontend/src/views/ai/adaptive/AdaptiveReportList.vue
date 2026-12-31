<template>
  <div v-if="view" class="report-view" :data-form="view.form" data-testid="report-rendered">
    <section v-if="degraded" class="result-banner" data-testid="plan-degraded">
      <span class="result-banner__icon">!</span>
      <div>
        <strong>呈现方案校验未通过，已降级为基础明细表格</strong>
        <p>{{ degradedReason }}</p>
      </div>
    </section>

    <DatasetIssueBanner :result="result" />

    <section class="report-head">
      <div class="report-head__top">
        <div class="report-head__titles">
          <h3 class="report-head__title" data-testid="plan-title">{{ view.title }}</h3>
          <p v-if="view.subtitle" class="report-head__subtitle">{{ view.subtitle }}</p>
        </div>
        <div class="report-head__badges">
          <el-tag size="small" effect="plain" data-testid="plan-form">{{ view.formLabel }}</el-tag>
          <el-tag size="small" type="info" effect="plain">{{ stageLabel }}</el-tag>
        </div>
      </div>
      <dl class="report-meta">
        <div class="report-meta__item">
          <dt>数据截止时间</dt>
          <dd data-testid="report-data-as-of">{{ view.dataAsOfText }}</dd>
        </div>
        <div class="report-meta__item">
          <dt>来源</dt>
          <dd data-testid="report-sources">{{ view.sourceText }}</dd>
        </div>
        <div class="report-meta__item">
          <dt>同源绑定</dt>
          <dd data-testid="report-binding">轮次 {{ view.dataRef.turnId }} · 指纹 {{ shortFingerprint }} · {{ columnsText }}</dd>
        </div>
        <div class="report-meta__item">
          <dt>当前行集</dt>
          <dd data-testid="report-count">{{ view.countText }}</dd>
        </div>
      </dl>
    </section>

    <section class="conditions-card" data-testid="effective-conditions">
      <div class="section-heading">当前生效条件 <span>以最新一轮提问为准</span></div>
      <dl class="conditions-grid">
        <template v-for="group in view.conditions" :key="group.key">
          <dt>{{ group.label }}</dt>
          <dd>
            <span v-for="text in group.items" :key="text" class="condition-chip">{{ text }}</span>
            <span v-if="group.items.length === 0" class="condition-empty">{{ group.emptyText }}</span>
          </dd>
        </template>
      </dl>
    </section>

    <section v-if="view.conflicts.length" class="conflict-card" data-testid="report-conflicts">
      <div class="section-heading">冲突并列披露 <span>{{ view.conflicts.length }} 条 · 两侧原样保留，不裁决</span></div>
      <article v-for="(conflict, index) in view.conflicts" :key="conflict.pointer + ':' + index" class="conflict-item" data-testid="conflict-item">
        <header class="conflict-item__head">
          <span class="conflict-topic">{{ conflict.topic }}</span>
          <span v-if="conflict.subject" class="conflict-subject">对象：{{ conflict.subject }}</span>
          <span class="conflict-source">{{ conflict.tool }} · {{ conflict.pointer }}</span>
        </header>
        <div class="conflict-sides">
          <div class="conflict-side conflict-side--a" data-testid="conflict-side-a">
            <span class="conflict-side__label">来源 A</span>
            <p>{{ conflict.sideA }}</p>
          </div>
          <div class="conflict-side conflict-side--b" data-testid="conflict-side-b">
            <span class="conflict-side__label">来源 B</span>
            <p>{{ conflict.sideB }}</p>
          </div>
        </div>
        <p v-if="conflict.action" class="conflict-action">处理口径：{{ conflict.action }}</p>
      </article>
    </section>

    <section class="list-card" data-testid="report-list">
      <div class="list-card__head">
        <div class="section-heading section-heading--inline">
          {{ view.formLabel }}
          <span>{{ view.pagination.totalRows }} 行{{ view.form === 'metric_summary' ? ' · 指标值由返回行重算' : '' }}</span>
        </div>
        <div class="list-card__tools">
          <span class="list-card__legend">“未知”= 原值为 null / 聚合无数值，未以 0 填充</span>
          <button
            type="button"
            class="export-btn"
            data-testid="report-export-button"
            :disabled="!canExport"
            :title="exportButtonTitle"
            :aria-busy="exporting ? 'true' : 'false'"
            @click="handleExport"
          >
            {{ exporting ? '正在导出…' : '导出 XLSX' }}
          </button>
        </div>
      </div>
      <div
        v-if="exporting || exportMessage || exportError"
        class="export-status"
        :class="{ 'export-status--error': !!exportError, 'export-status--ok': !!exportMessage && !exportError }"
        data-testid="report-export-status"
        role="status"
        aria-live="polite"
      >
        <template v-if="exporting">
          <span class="export-status__text">{{ exportPhase }}</span>
          <span v-if="exportProgress > 0" class="export-status__pct" data-testid="report-export-progress">{{ exportProgress }}%</span>
          <span v-if="exportProgress > 0" class="export-progress" aria-hidden="true"><i :style="{ width: exportProgress + '%' }"></i></span>
        </template>
        <span v-else-if="exportError" data-testid="report-export-error">{{ exportError }}</span>
        <span v-else data-testid="report-export-done">{{ exportMessage }}</span>
      </div>
      <div class="table-wrap" data-testid="report-table-wrap">
        <table class="adaptive-table" data-testid="adaptive-table" :data-form="view.form">
          <thead>
            <tr>
              <th
                v-for="col in view.columns"
                :key="col.columnId"
                scope="col"
                :class="['col--' + col.kind, 'align-' + col.align]"
                :data-column-id="col.columnId"
                :aria-sort="ariaSort(col)"
              >
                <button
                  v-if="col.sortable"
                  type="button"
                  class="th-button"
                  :class="{ 'th-button--active': !!findSort(col) }"
                  :title="col.formula ? col.label + '：' + col.formula : '点击按「' + col.label + '」排序'"
                  @click="toggleSort(col)"
                >
                  <span class="th-label">{{ col.label }}</span>
                  <span v-if="col.unit" class="th-unit">{{ col.unit }}</span>
                  <span class="th-sort">{{ sortMark(col) }}</span>
                </button>
                <div v-else class="th-static">
                  <span class="th-label">{{ col.label }}</span>
                  <span v-if="col.unit" class="th-unit">{{ col.unit }}</span>
                </div>
                <div v-if="col.formula" class="th-formula">{{ col.formula }}</div>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in view.rows" :key="row.key" :data-row-kind="row.kind" :class="'row--' + row.kind">
              <td
                v-for="col in view.columns"
                :key="col.columnId"
                :class="[
                  'align-' + col.align,
                  { 'cell--missing': row.cells[col.columnId].isMissing, 'cell--placeholder': row.cells[col.columnId].isPlaceholder }
                ]"
              >
                <span v-if="row.cells[col.columnId].isMissing" class="cell-unknown">{{ row.cells[col.columnId].display }}</span>
                <template v-else>{{ row.cells[col.columnId].display }}</template>
              </td>
            </tr>
            <tr v-if="view.rows.length === 0" class="row--empty">
              <td :colspan="view.columns.length" class="table-empty" data-testid="report-empty-row">
                <strong>筛选后无命中行</strong>
                <span>当前生效筛选条件未命中任何已校验返回行；筛选条件保持不变，不回退展示未筛选数据。</span>
              </td>
            </tr>
          </tbody>
          <tfoot v-if="view.totalRow">
            <tr class="row--total" data-testid="report-total-row">
              <td
                v-for="col in view.columns"
                :key="col.columnId"
                :class="[
                  'align-' + col.align,
                  {
                    'cell--missing': view.totalRow.cells[col.columnId].isMissing,
                    'cell--placeholder': view.totalRow.cells[col.columnId].isPlaceholder
                  }
                ]"
              >
                <span v-if="view.totalRow.cells[col.columnId].isMissing" class="cell-unknown">{{ view.totalRow.cells[col.columnId].display }}</span>
                <template v-else>{{ view.totalRow.cells[col.columnId].display }}</template>
              </td>
            </tr>
          </tfoot>
        </table>
      </div>
      <footer class="list-card__footer">
        <span class="list-card__range" data-testid="report-range">{{ rangeText }}</span>
        <div class="pager">
          <button type="button" class="pager-btn" :disabled="view.pagination.page <= 1" data-testid="pager-first" @click="goPage(1)">首页</button>
          <button type="button" class="pager-btn" :disabled="view.pagination.page <= 1" data-testid="pager-prev" @click="goPage(view.pagination.page - 1)">上一页</button>
          <span class="pager-info" data-testid="pager-info">第 {{ view.pagination.page }} / {{ view.pagination.pageCount }} 页</span>
          <button type="button" class="pager-btn" :disabled="view.pagination.page >= view.pagination.pageCount" data-testid="pager-next" @click="goPage(view.pagination.page + 1)">下一页</button>
          <button type="button" class="pager-btn" :disabled="view.pagination.page >= view.pagination.pageCount" data-testid="pager-last" @click="goPage(view.pagination.pageCount)">末页</button>
        </div>
      </footer>
    </section>

    <section class="caliber-card" data-testid="report-caliber">
      <div class="section-heading">汇总与列口径 <span>仅由同源 ValidatedDataset.rows 确定性重算</span></div>
      <ul v-if="view.measures.length" class="measure-list">
        <li v-for="m in view.measures" :key="m.measureId" class="measure-item">
          <strong>{{ m.label }}</strong>
          <code>{{ m.formula }}</code>
          <span v-if="m.unit" class="unit-pill">单位：{{ m.unit }}</span>
          <span>小数位：{{ m.decimals }}</span>
          <span>空值：{{ m.nullPolicyText }}</span>
          <span v-if="m.referencedBy.length" class="measure-used">列：{{ m.referencedBy.join('、') }}</span>
        </li>
      </ul>
      <p v-else class="caliber-empty">明细列表不含聚合度量：按原始返回字段逐行展示，空值显示为“未知”。</p>
      <div class="structure-row">
        <span><b>分组</b>{{ groupText }}</span>
        <span v-if="view.timeBucket"><b>时间分桶</b>{{ view.timeBucket.text }}</span>
        <span><b>排序</b>{{ sortText }}</span>
        <span><b>分页</b>每页 {{ view.pagination.pageSize }} 行 · {{ paginationModeText }}</span>
        <span class="structure-row__columns"><b>列序</b>{{ columnsOrderText }}</span>
      </div>
    </section>

    <section v-if="view.notes.length" class="notes-card" data-testid="report-notes">
      <div class="section-heading">口径与限制说明</div>
      <ul class="notes-list">
        <li v-for="note in view.notes" :key="note">{{ note }}</li>
      </ul>
    </section>

    <details v-if="view.warnings.length || view.undetermined.length" class="notice-card" data-testid="report-warnings">
      <summary>取数提示：警告 {{ view.warnings.length }} 条 · 未判定 {{ view.undetermined.length }} 条（原样披露）</summary>
      <ul class="notice-list">
        <li v-for="(item, index) in view.warnings" :key="'w' + index">
          <div class="notice-item__head"><code>{{ item.code }}</code><span v-if="item.field">{{ item.field }}</span></div>
          <p>{{ item.detail }}</p>
          <small>{{ item.tool }} · {{ item.pointer }}</small>
        </li>
        <li v-for="(item, index) in view.undetermined" :key="'u' + index">
          <div class="notice-item__head"><code>{{ item.code }}</code><span v-if="item.field">{{ item.field }}</span></div>
          <p>{{ item.detail }}</p>
          <small>{{ item.tool }} · {{ item.pointer }}</small>
        </li>
      </ul>
    </details>

    <p class="render-boundary-note" data-testid="render-boundary-note">
      本页由确定性列表渲染器基于已校验返回行生成：AI 只提供字段引用与呈现方案；缺失显示“未知”，不用 0 填充；冲突两侧并列、不裁决；翻页只切片当前视图，不改变筛选条件。
    </p>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { AdaptiveApi, type AdaptiveExportJobVO } from '@/api/ai/adaptive'
import type { AdaptivePlanResult, ReportPresentation } from '@/api/ai/adaptive/types'
import { renderReport, type RenderColumn, type RenderResult, type RenderSortSpec } from './render'
import DatasetIssueBanner from './DatasetIssueBanner.vue'
import { buildExportFileName, buildExportJobSort, buildExportSortParams, exportErrorText, shouldUseAsyncExport, triggerBlobDownload } from './export'

defineOptions({ name: 'AdaptiveReportList' })

const props = withDefaults(defineProps<{
  result: AdaptivePlanResult
  conversationId?: number | null
  /** T64：从页面状态快照恢复的页码/排序；null 表示回到默认第一页与方案排序。 */
  initialViewState?: { page: number; sort: RenderSortSpec[] | null } | null
}>(), { initialViewState: null })
const emit = defineEmits<{ (e: 'view-state-change', value: { page: number; sort: RenderSortSpec[] | null }): void }>()

function cloneSort(s: RenderSortSpec[] | null | undefined): RenderSortSpec[] | null {
  if (!s || !s.length) return null
  return s.map((x) => ({ ...x }))
}
const page = ref(props.initialViewState?.page && Number(props.initialViewState.page) > 0 ? Math.trunc(Number(props.initialViewState.page)) : 1)
const sortOverride = ref<RenderSortSpec[] | null>(cloneSort(props.initialViewState?.sort || null))

function emitViewState() {
  emit('view-state-change', { page: page.value, sort: cloneSort(sortOverride.value) })
}

const presentation = computed<ReportPresentation>(() => {
  const p: any = props.result.presentation
  if (!p || p.kind !== 'report') throw new Error('当前成果不是 ReportPresentation')
  return p as ReportPresentation
})

const view = computed<RenderResult>(() => renderReport(props.result.dataset, presentation.value, {
  page: page.value,
  sort: sortOverride.value ?? undefined
}))

watch(() => props.result, () => {
  // T64：结果切换时优先恢复该成果的页码/排序；新问题的 initialViewState 为 null，回到默认态。
  const init = props.initialViewState
  page.value = init?.page && init.page > 0 ? Math.trunc(init.page) : 1
  sortOverride.value = cloneSort(init?.sort || null)
  resetExportState()
  emitViewState()
})
watch([page, sortOverride], () => { emitViewState() }, { deep: true })
watch(() => view.value.pagination.page, (actual) => {
  if (actual !== page.value) page.value = actual
})

const degraded = computed(() => props.result.status === 'INVALID_PLAN' || props.result.generation?.stage === 'DEGRADED')
const degradedReason = computed(() => props.result.reason || 'AI 方案不符合纯引用/数据形态约束。')
const stageLabel = computed(() => (degraded.value ? '安全降级' : '方案已校验'))
const shortFingerprint = computed(() => (view.value.dataRef.datasetFingerprint || '').slice(0, 12))
const columnsText = computed(() => {
  const ds = props.result.dataset
  return `原始返回 ${ds.rowCount} 行 × ${ds.columnCount} 列`
})

function findSort(col: RenderColumn) {
  return view.value.sort.find((s) => s.key === col.columnId || (col.kind === 'measure' && !!col.measureId && s.key === col.measureId))
}
function ariaSort(col: RenderColumn): 'ascending' | 'descending' | 'none' | undefined {
  if (!col.sortable) return undefined
  const spec = findSort(col)
  if (!spec) return 'none'
  return spec.direction === 'asc' ? 'ascending' : 'descending'
}
function sortMark(col: RenderColumn): string {
  const spec = findSort(col)
  if (!spec) return '↕'
  return spec.direction === 'asc' ? '↑' : '↓'
}
function toggleSort(col: RenderColumn) {
  if (!col.sortable) return
  const active = findSort(col)
  const direction = active ? (active.direction === 'asc' ? 'desc' : 'asc') : 'asc'
  sortOverride.value = [{ key: col.columnId, direction, nulls: active?.nulls ?? 'last' }]
  page.value = 1
}
function goPage(target: number) {
  const count = view.value.pagination.pageCount
  page.value = Math.min(count, Math.max(1, Math.trunc(target)))
}

// ---- T56 / FR-46、NFR-10：导出当前筛选条件下的全部命中行（跨全部分页）----
const exporting = ref(false)
const exportProgress = ref(0)
const exportPhase = ref('')
const exportMessage = ref('')
const exportError = ref('')
let exportSeq = 0

const turnIdForExport = computed<number | null>(() => {
  const n = Number(props.result?.dataRef?.turnId)
  return Number.isFinite(n) && n > 0 ? n : null
})
const exportDisabledReason = computed(() => {
  if (props.conversationId == null) return '当前成果未绑定可导出的会话'
  if (turnIdForExport.value == null) return '当前成果缺少轮次编号，无法导出'
  if (!view.value.pagination.totalRows) return '筛选后无命中行，无可导出数据'
  return ''
})
const canExport = computed(() => !exporting.value && !exportDisabledReason.value && !!view.value)
const exportButtonTitle = computed(() => {
  if (exporting.value) return '正在导出，请稍候…'
  if (exportDisabledReason.value) return exportDisabledReason.value
  return `导出当前筛选条件下的全部 ${view.value.pagination.totalRows} 行（跨全部分页），列结构、列序、单位与右栏当前列表一致`
})
function resetExportState() {
  exportSeq += 1
  exporting.value = false
  exportProgress.value = 0
  exportPhase.value = ''
  exportMessage.value = ''
  exportError.value = ''
}
async function handleExport() {
  if (!canExport.value || props.conversationId == null || turnIdForExport.value == null) return
  const seq = ++exportSeq
  const conversationId = props.conversationId
  const turnId = turnIdForExport.value
  const totalRows = view.value.pagination.totalRows
  const startedAt = Date.now()
  exporting.value = true
  exportProgress.value = 0
  exportError.value = ''
  exportMessage.value = ''
  exportPhase.value = '正在准备导出…'
  try {
    let blob: Blob
    let fileName: string
    if (shouldUseAsyncExport(totalRows)) {
      exportPhase.value = '正在提交后台导出任务…'
      let job: AdaptiveExportJobVO = await AdaptiveApi.createReportExportJob({
        conversationId, turnId, kind: 'report', sort: buildExportJobSort(sortOverride.value)
      })
      if (seq !== exportSeq) return
      const deadline = Date.now() + 10 * 60 * 1000
      while (job.status === 'QUEUED' || job.status === 'RUNNING') {
        exportProgress.value = job.progress ?? 0
        exportPhase.value = job.progress >= 40 ? '后台正在生成 XLSX 并写出中文工作表…' : '后台导出任务已排队…'
        if (Date.now() > deadline) throw new Error('后台导出任务超时，请稍后重试')
        await new Promise((resolve) => setTimeout(resolve, 350))
        if (seq !== exportSeq) return
        job = await AdaptiveApi.getReportExportJob(job.jobId)
        if (seq !== exportSeq) return
      }
      if (job.status !== 'SUCCEEDED') throw new Error(job.error || '后台导出失败')
      exportPhase.value = '正在下载导出文件…'
      fileName = job.fileName || buildExportFileName(view.value.title, new Date())
      blob = await AdaptiveApi.downloadReportExportJob(job.jobId)
    } else {
      exportPhase.value = `正在由服务端生成全量 XLSX（${totalRows} 行）…`
      blob = await AdaptiveApi.exportReportXlsx({ conversationId, turnId, ...buildExportSortParams(sortOverride.value) })
      fileName = buildExportFileName(view.value.title, new Date())
    }
    if (seq !== exportSeq) return
    triggerBlobDownload(blob, fileName)
    exportProgress.value = 100
    const sec = ((Date.now() - startedAt) / 1000).toFixed(2)
    exportMessage.value = `已导出 ${totalRows} 行全量数据（跨全部分页）· 用时 ${sec}s · ${fileName}`
  } catch (err: any) {
    if (seq !== exportSeq) return
    exportError.value = '导出失败：' + exportErrorText(err)
  } finally {
    if (seq === exportSeq) exporting.value = false
  }
}
onBeforeUnmount(() => { exportSeq += 1 })

const rangeText = computed(() => {
  const p = view.value.pagination
  if (!p.totalRows) return '无命中行'
  const start = (p.page - 1) * p.pageSize + 1
  const end = Math.min(p.page * p.pageSize, p.totalRows)
  return `第 ${start}–${end} 行 / 共 ${p.totalRows} 行`
})

const groupText = computed(() => {
  const gs = view.value.groups
  if (!gs.length) return '不分组'
  return gs.map((g) => g.labels.join(' × ') + (g.includeSubtotal ? '（含小计）' : '')).join('；')
})

const sortText = computed(() => {
  const sort = view.value.sort
  if (!sort.length) return '未指定（按数据返回顺序）'
  const labelOf = (key: string) => {
    const col = view.value.columns.find((c) => c.columnId === key)
    if (col) return col.label
    const measure = view.value.measures.find((m) => m.measureId === key)
    return measure ? measure.label : key
  }
  return sort.map((s) => `${labelOf(s.key)} ${s.direction === 'asc' ? '↑' : '↓'}${s.nulls === 'first' ? '（空值在前）' : ''}`).join('，')
})

const paginationModeText = computed(() => {
  const mode = presentation.value.pagination.mode
  return mode === 'server' ? '服务端分页声明（按本轮已校验行集确定性切片）' : '前端分页'
})

const columnsOrderText = computed(() => view.value.columns.map((c) => c.label).join(' → '))
</script>

<style scoped lang="scss">
.report-view {
  --ai-accent: #2563eb;
  --ai-accent-soft: rgba(37, 99, 235, 0.1);
  --ai-border: var(--el-border-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  max-width: 860px;
  margin: 0 auto;
  flex: 0 0 auto;
  color: var(--el-text-color-primary);
}
.result-banner { display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; border-radius: 10px; font-size: 12px; line-height: 20px; }
.result-banner { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); }
.result-banner__icon { display: inline-flex; flex: 0 0 auto; align-items: center; justify-content: center; width: 18px; height: 18px; margin-top: 1px; border-radius: 50%; color: #fff; background: var(--el-color-warning); font-size: 12px; font-weight: 700; }
.result-banner p { margin: 2px 0 0; word-break: break-word; }
.report-head { padding: 16px 18px; border: 1px solid var(--ai-border); border-radius: 14px; background: var(--el-bg-color); box-shadow: 0 6px 20px rgba(15, 23, 42, 0.04); }
.report-head__top { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.report-head__titles { min-width: 0; }
.report-head__title { margin: 0; color: var(--el-text-color-primary); font-size: 18px; font-weight: 600; line-height: 26px; word-break: break-word; }
.report-head__subtitle { margin: 4px 0 0; color: var(--el-text-color-regular); font-size: 13px; line-height: 20px; word-break: break-word; }
.report-head__badges { display: flex; flex: 0 0 auto; flex-wrap: wrap; justify-content: flex-end; gap: 6px; }
.report-meta { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 14px; margin: 12px 0 0; padding-top: 10px; border-top: 1px dashed var(--ai-border); }
.report-meta__item { display: flex; align-items: flex-start; gap: 8px; min-width: 0; font-size: 12px; line-height: 18px; }
.report-meta dt { flex: 0 0 auto; color: var(--el-text-color-secondary); }
.report-meta dd { margin: 0; min-width: 0; color: var(--el-text-color-regular); word-break: break-word; overflow-wrap: anywhere; }
.conditions-card, .conflict-card, .list-card, .caliber-card, .notes-card, .notice-card { padding: 14px 16px; border: 1px solid var(--ai-border); border-radius: 12px; background: var(--el-bg-color); }
.section-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-bottom: 10px; color: var(--el-text-color-primary); font-size: 14px; font-weight: 600; }
.section-heading span { color: var(--el-text-color-secondary); font-size: 11px; font-weight: 400; }
.section-heading--inline { justify-content: flex-start; margin-bottom: 0; }
.conditions-grid { display: grid; grid-template-columns: 52px minmax(0, 1fr); gap: 8px 10px; margin: 0; align-items: start; }
.conditions-grid dt { color: var(--el-text-color-secondary); font-size: 12px; line-height: 24px; }
.conditions-grid dd { display: flex; flex-wrap: wrap; gap: 6px; margin: 0; min-width: 0; }
.condition-chip { display: inline-flex; align-items: center; max-width: 100%; padding: 3px 9px; border-radius: 999px; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 12px; line-height: 18px; word-break: break-word; }
.condition-empty { color: var(--el-text-color-placeholder); font-size: 12px; line-height: 24px; }
.conflict-card { display: flex; flex-direction: column; gap: 10px; }
.conflict-card .section-heading { margin-bottom: 0; }
.conflict-item { display: flex; flex-direction: column; gap: 8px; padding: 10px; border: 1px solid var(--el-color-warning-light-5); border-radius: 10px; background: var(--el-color-warning-light-9); }
.conflict-item__head { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; font-size: 12px; line-height: 18px; }
.conflict-topic { padding: 1px 7px; border-radius: 4px; color: var(--el-color-warning-dark-2); background: #fff; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; font-weight: 600; }
.conflict-subject { color: var(--el-text-color-primary); font-weight: 600; word-break: break-word; }
.conflict-source { margin-left: auto; color: var(--el-text-color-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; word-break: break-all; }
.conflict-sides { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 8px; }
.conflict-side { min-width: 0; padding: 8px 10px; border-radius: 8px; background: var(--el-bg-color); border: 1px solid var(--ai-border); }
.conflict-side--a { border-left: 3px solid var(--el-color-primary); }
.conflict-side--b { border-left: 3px solid var(--el-color-warning); }
.conflict-side__label { display: block; margin-bottom: 4px; color: var(--el-text-color-secondary); font-size: 11px; font-weight: 600; }
.conflict-side p { margin: 0; color: var(--el-text-color-primary); font-size: 12px; line-height: 19px; white-space: pre-wrap; overflow-wrap: anywhere; }
.conflict-action { margin: 0; color: var(--el-color-warning-dark-2); font-size: 11px; line-height: 18px; word-break: break-word; }
.list-card { padding-left: 0; padding-right: 0; overflow: hidden; }
.list-card__head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 6px 12px; padding: 0 16px 10px; }
.list-card__legend { color: var(--el-text-color-secondary); font-size: 11px; line-height: 18px; }
.list-card__tools { display: inline-flex; align-items: center; flex-wrap: wrap; justify-content: flex-end; gap: 8px 12px; }
.export-btn { flex: 0 0 auto; padding: 5px 12px; border: 1px solid var(--ai-accent); border-radius: 7px; color: var(--ai-accent); background: var(--el-bg-color); font: inherit; font-size: 12px; font-weight: 600; line-height: 18px; cursor: pointer; transition: background 0.2s ease, color 0.2s ease, opacity 0.2s ease; }
.export-btn:hover:not(:disabled) { color: #fff; background: var(--ai-accent); }
.export-btn:disabled { border-color: var(--el-border-color); color: var(--el-text-color-placeholder); cursor: not-allowed; opacity: 0.8; }
.export-btn[aria-busy='true'] { cursor: progress; }
.export-status { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; margin: 0 16px 10px; padding: 7px 10px; border-radius: 8px; color: var(--el-text-color-regular); background: var(--el-fill-color-lighter); font-size: 12px; line-height: 18px; }
.export-status--ok { color: var(--el-color-success-dark-2); background: var(--el-color-success-light-9); }
.export-status--error { color: var(--el-color-danger); background: var(--el-color-danger-light-9); }
.export-status__pct { flex: 0 0 auto; font-variant-numeric: tabular-nums; font-weight: 600; }
.export-progress { flex: 1 1 100%; height: 4px; overflow: hidden; border-radius: 999px; background: var(--el-fill-color-darker); }
.export-progress i { display: block; height: 100%; border-radius: 999px; background: var(--ai-accent); transition: width 0.25s ease; }
.table-wrap { width: 100%; overflow-x: auto; overscroll-behavior-x: contain; border-top: 1px solid var(--ai-border); border-bottom: 1px solid var(--ai-border); background: var(--el-bg-color); }
.adaptive-table { width: 100%; border-collapse: separate; border-spacing: 0; font-size: 12px; line-height: 18px; font-variant-numeric: tabular-nums; }
.adaptive-table th, .adaptive-table td { padding: 9px 12px; border-bottom: 1px solid var(--el-border-color-extra-light); white-space: nowrap; vertical-align: top; text-align: left; }
.adaptive-table thead th { background: var(--el-fill-color-light); color: var(--el-text-color-primary); font-weight: 600; vertical-align: middle; }
.adaptive-table tbody tr:last-child td { border-bottom: none; }
.adaptive-table .align-right { text-align: right; }
.adaptive-table .align-center { text-align: center; }
.adaptive-table .align-left { text-align: left; }
.th-button, .th-static { display: inline-flex; align-items: center; gap: 6px; max-width: 100%; padding: 0; border: none; background: transparent; color: inherit; font: inherit; font-weight: 600; text-align: inherit; }
.th-button { cursor: pointer; border-radius: 4px; transition: color 0.2s ease; }
.th-button:hover, .th-button:focus-visible { color: var(--ai-accent); outline: none; }
.th-button--active { color: var(--ai-accent); }
.th-sort { flex: 0 0 auto; color: var(--el-text-color-placeholder); font-size: 11px; font-weight: 400; }
.th-button--active .th-sort { color: var(--ai-accent); font-weight: 700; }
.th-unit { flex: 0 0 auto; padding: 0 5px; border-radius: 4px; color: var(--el-color-success-dark-2); background: var(--el-color-success-light-9); font-size: 10px; font-weight: 500; line-height: 16px; }
.th-formula { margin-top: 3px; color: var(--el-text-color-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 10px; font-weight: 400; line-height: 15px; }
.adaptive-table tbody td { color: var(--el-text-color-primary); }
.adaptive-table tbody .row--detail:nth-child(even) td { background: #fbfcfe; }
.adaptive-table tbody .row--group td { background: var(--el-bg-color); }
.adaptive-table tbody .row--group td.col--measure, .adaptive-table tbody .row--metric td { font-weight: 600; }
.adaptive-table tbody .row--metric td { background: rgba(37, 99, 235, 0.04); }
.adaptive-table tbody .row--subtotal td { background: var(--el-fill-color-lighter); color: var(--el-text-color-regular); }
.adaptive-table tfoot .row--total td { background: var(--el-fill-color-light); border-top: 2px solid var(--el-border-color); border-bottom: none; font-weight: 700; }
.adaptive-table td.cell--missing { text-align: inherit; }
.cell-unknown { display: inline-block; padding: 1px 6px; border-radius: 4px; color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); font-size: 11px; font-weight: 500; line-height: 16px; }
.adaptive-table td.cell--placeholder { color: var(--el-text-color-placeholder); }
.adaptive-table .table-empty { padding: 26px 16px; text-align: center; white-space: normal; }
.table-empty strong { display: block; margin-bottom: 4px; color: var(--el-text-color-primary); font-size: 14px; }
.table-empty span { color: var(--el-text-color-secondary); font-size: 12px; }
.list-card__footer { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px 12px; padding: 10px 16px 0; }
.list-card__range { color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
.pager { display: inline-flex; align-items: center; gap: 6px; }
.pager-btn { padding: 4px 9px; border: 1px solid var(--el-border-color); border-radius: 6px; color: var(--el-text-color-regular); background: var(--el-bg-color); font: inherit; font-size: 12px; line-height: 18px; cursor: pointer; transition: border-color 0.2s ease, color 0.2s ease; }
.pager-btn:hover:not(:disabled) { border-color: var(--ai-accent); color: var(--ai-accent); }
.pager-btn:disabled { cursor: not-allowed; opacity: 0.45; }
.pager-info { min-width: 92px; color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; text-align: center; }
.caliber-card { display: flex; flex-direction: column; gap: 10px; }
.caliber-card .section-heading { margin-bottom: 0; }
.caliber-empty { margin: 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
.measure-list { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; color: var(--el-text-color-regular); font-size: 12px; line-height: 20px; }
.measure-item { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; }
.measure-item strong { color: var(--el-text-color-primary); font-weight: 600; }
.measure-item code { padding: 1px 6px; border-radius: 4px; background: var(--el-fill-color-light); color: var(--el-text-color-primary); font-size: 11px; }
.unit-pill { padding: 0 6px; border-radius: 4px; color: var(--el-color-success-dark-2); background: var(--el-color-success-light-9); }
.measure-used { color: var(--el-text-color-secondary); }
.structure-row { display: flex; flex-wrap: wrap; gap: 6px 14px; padding-top: 8px; border-top: 1px dashed var(--ai-border); color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
.structure-row b { margin-right: 6px; color: var(--el-text-color-regular); font-weight: 500; }
.structure-row__columns { flex-basis: 100%; word-break: break-word; }
.notes-list { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; color: var(--el-text-color-regular); font-size: 12px; line-height: 20px; }
.notes-list li { position: relative; padding-left: 12px; }
.notes-list li::before { position: absolute; top: 8px; left: 2px; width: 4px; height: 4px; border-radius: 50%; background: var(--ai-accent); content: ''; }
.notice-card { padding-top: 10px; padding-bottom: 10px; color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
.notice-card summary { cursor: pointer; color: var(--el-text-color-regular); font-weight: 500; }
.notice-list { display: flex; flex-direction: column; gap: 8px; margin: 10px 0 0; padding: 0; list-style: none; }
.notice-list li { padding: 8px 10px; border-radius: 8px; background: var(--el-fill-color-lighter); }
.notice-item__head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.notice-item__head code { padding: 1px 6px; border-radius: 4px; color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); font-size: 11px; }
.notice-item__head span { color: var(--el-text-color-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; word-break: break-all; }
.notice-list p { margin: 4px 0 2px; color: var(--el-text-color-regular); word-break: break-word; }
.notice-list small { color: var(--el-text-color-placeholder); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 10px; word-break: break-all; }
.render-boundary-note { margin: 0; padding: 8px 10px; border-radius: 8px; color: var(--el-text-color-secondary); background: var(--el-fill-color-lighter); font-size: 11px; line-height: 18px; }
@media (max-width: 620px) {
  .report-meta { grid-template-columns: minmax(0, 1fr); }
  .report-head__top { flex-direction: column; }
  .report-head__badges { justify-content: flex-start; }
  .conflict-sides { grid-template-columns: minmax(0, 1fr); }
  .pager { flex-wrap: wrap; }
}
</style>
