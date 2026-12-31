/**
 * T56 报表导出前端纯函数：文件名、同步/后台阈值与导出排序映射。
 * 与后端 AiAdaptiveExportServiceImpl 的命名口径保持一致；不含业务数值。
 */
import type { RenderSortSpec } from './render'
import type { AdaptiveDashboardAdjustmentsParam, AdaptiveExportJobVO } from '@/api/ai/adaptive'

/** NFR-10：与后端 starpivot.ai.adaptive.export.sync-row-threshold 默认值一致。 */
export const EXPORT_SYNC_ROW_THRESHOLD = 5000

export interface ExportSortParams {
  sortKey?: string
  sortDirection?: 'asc' | 'desc'
  sortNulls?: 'first' | 'last'
}

export interface ExportJobSortParam {
  key: string
  direction: 'asc' | 'desc'
  nulls?: 'first' | 'last'
}

export function sanitizeFilePart(title: string): string {
  if (!title) return '未命名报表'
  let cleaned = ''
  for (const ch of title) {
    const code = ch.codePointAt(0) as number
    if (code < 32 || code === 127) continue
    if ('\\/:*?"<>|'.includes(ch)) continue
    cleaned += /\s/.test(ch) ? ' ' : ch
  }
  cleaned = cleaned.replace(/\s+/g, ' ').trim()
  if (!cleaned) return '未命名报表'
  const chars = Array.from(cleaned)
  if (chars.length > 40) cleaned = chars.slice(0, 40).join('').trim()
  return cleaned || '未命名报表'
}

export function formatExportTimestamp(now: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${now.getFullYear()}${p(now.getMonth() + 1)}${p(now.getDate())}_${p(now.getHours())}${p(now.getMinutes())}${p(now.getSeconds())}`
}

export function buildExportFileName(title: string, now: Date = new Date()): string {
  return `starPivot_${sanitizeFilePart(title)}_${formatExportTimestamp(now)}.xlsx`
}

/** T59：看板 PDF 下载文件名，与后端 buildPdfFileName 同口径。 */
export function buildPdfExportFileName(title: string, now: Date = new Date()): string {
  return `starPivot_${sanitizeFilePart(title)}_${formatExportTimestamp(now)}.pdf`
}

export function shouldUseAsyncExport(totalRows: number, threshold: number = EXPORT_SYNC_ROW_THRESHOLD): boolean {
  return Number.isFinite(totalRows) && totalRows > threshold
}

/** 同步 GET 只带当前生效的首个排序覆盖（界面表头点击始终是单键）。 */
export function buildExportSortParams(sort: RenderSortSpec[] | null | undefined): ExportSortParams {
  if (!sort || sort.length === 0) return {}
  const first = sort[0]
  return { sortKey: first.key, sortDirection: first.direction, sortNulls: first.nulls ?? 'last' }
}

export function buildExportJobSort(sort: RenderSortSpec[] | null | undefined): ExportJobSortParam[] | undefined {
  if (!sort || sort.length === 0) return undefined
  return sort.map((s) => ({ key: s.key, direction: s.direction, nulls: s.nulls ?? 'last' }))
}

/** 触发浏览器下载；SSR/Node 环境下不执行 DOM 操作。 */
export function triggerBlobDownload(blob: Blob, fileName: string): void {
  if (typeof document === 'undefined' || typeof URL === 'undefined') return
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 1500)
}

export function exportErrorText(err: any): string {
  if (!err) return '请稍后重试'
  if (typeof err === 'string') {
    return err === 'error' ? '服务端拒绝了本次导出，请查看错误提示或重新提交' : err
  }
  return err.msg || err.message || '请稍后重试'
}

// ==================================================================== T59 / FR-49：看板 PDF 后台导出编排

export interface PdfExportProgress { phase: string; progress: number }

export interface PdfExportApi {
  createChartPdfExportJob(data: {
    conversationId: number
    turnId: number
    kind: 'chart'
    adjustments?: AdaptiveDashboardAdjustmentsParam
  }): Promise<AdaptiveExportJobVO>
  getChartPdfExportJob(jobId: string): Promise<AdaptiveExportJobVO>
  downloadChartPdfExportJob(jobId: string): Promise<Blob>
}

export interface DashboardPdfExportOptions {
  conversationId: number
  turnId: number
  adjustments: AdaptiveDashboardAdjustmentsParam
  cardCount: number
  title?: string
  api: PdfExportApi
  onProgress?: (p: PdfExportProgress) => void
  /** 取消检查（组件在卸载/结果切换后置真）：为真时不下载也不触发浏览器保存。 */
  isCancelled?: () => boolean
  pollMs?: number
  timeoutMs?: number
  now?: () => number
  delay?: (ms: number) => Promise<void>
}

export interface DashboardPdfExportResult {
  fileName: string
  pageCount: number
  cardCount: number
  elapsedMs: number
  message: string
  progressLog: PdfExportProgress[]
}

/**
 * T59：右栏导出 PDF 的统一后台任务链路（NFR-10）。
 * 点击即提交任务（不等同步渲染），轮询到 SUCCEEDED 后下载并触发 .pdf 保存；页数阈值由后端任务天然绕过。
 * 不在此函数内读取数据或改动方案；adjustments 仅透传当前查看态的类型覆盖/重排矩形。
 */
export async function runDashboardPdfExport(opts: DashboardPdfExportOptions): Promise<DashboardPdfExportResult> {
  const { conversationId, turnId, adjustments, cardCount, api } = opts
  const pollMs = Math.max(0, opts.pollMs ?? 300)
  const timeoutMs = opts.timeoutMs ?? 10 * 60 * 1000
  const now = opts.now ?? (() => Date.now())
  const delay = opts.delay ?? ((ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms)))
  const cancelled = () => !!(opts.isCancelled && opts.isCancelled())
  const progressLog: PdfExportProgress[] = []
  const emit = (phase: string, progress: number) => {
    const p = { phase, progress }
    progressLog.push(p)
    opts.onProgress?.(p)
  }
  const startedAt = now()
  emit('正在提交后台导出任务…', 0)
  let job = await api.createChartPdfExportJob({ conversationId, turnId, kind: 'chart', adjustments })
  if (cancelled()) throw new Error('导出已取消')
  const deadline = now() + timeoutMs
  while (job.status === 'QUEUED' || job.status === 'RUNNING') {
    const progress = Math.max(0, Math.min(99, Number(job.progress) || 0))
    emit(progress >= 40 ? '后台正在矢量绘制看板并嵌入中文字体…' : '后台导出任务已排队…', progress)
    if (now() > deadline) throw new Error('后台导出任务超时，请稍后重试')
    await delay(pollMs)
    if (cancelled()) throw new Error('导出已取消')
    job = await api.getChartPdfExportJob(job.jobId)
    if (cancelled()) throw new Error('导出已取消')
  }
  if (job.status !== 'SUCCEEDED') throw new Error(job.error || '后台导出失败')
  emit('正在下载 PDF 文件…', 100)
  const fileName = job.fileName || buildPdfExportFileName(opts.title || '未命名看板', new Date())
  const blob = await api.downloadChartPdfExportJob(job.jobId)
  if (cancelled()) throw new Error('导出已取消')
  triggerBlobDownload(blob, fileName)
  const elapsedMs = Math.max(0, now() - startedAt)
  const pagesText = job.pageCount ? ` · ${job.pageCount} 页` : ''
  const message = `已导出当前看板 ${cardCount} 张卡片${pagesText}（A4，内嵌中文字体）· 用时 ${(elapsedMs / 1000).toFixed(2)}s · ${fileName}`
  return { fileName, pageCount: job.pageCount || 0, cardCount, elapsedMs, message, progressLog }
}
