import type { DataRef, PresentationMeasure, ValidatedDataset } from '../../../api/ai/adaptive/types'

/** 与 T51 §4 的 dataRef 绑定口径：只比较 turnId + datasetFingerprint；validatedAt 不参与身份。 */
export function isSameDataRef(a: Pick<DataRef, 'turnId' | 'datasetFingerprint'> | null | undefined,
                             b: Pick<DataRef, 'turnId' | 'datasetFingerprint'> | null | undefined): boolean {
  if (!a || !b) return false
  return String(a.turnId) === String(b.turnId) && a.datasetFingerprint === b.datasetFingerprint
}

export interface MeasureValue {
  op: PresentationMeasure['op']
  field: string | null
  /** 渲染值。null 表示未知（无数值/全缺失），不等同于 0。 */
  value: number | null
  nonNullCount: number
  nullCount: number
  totalRowCount: number
  ignoredNonNumeric: number
}

/**
 * 渲染层确定性派生计算（T53 基础 / FR-51）。
 *
 * 只从 dataset.rows 读取；null/缺失不补 0。sum/avg/min/max 在没有任何非空数值时返回 null，
 * count_rows 返回总行数（空结果也是 0 行），count_non_null / count_distinct 返回实际计数。
 * 不修改 rows，也不依赖任何 AI 数值。
 */
export function computeMeasure(dataset: ValidatedDataset,
                               measure: Pick<PresentationMeasure, 'op' | 'field'>): MeasureValue {
  const rows = dataset.rows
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
  else throw new Error('unsupported measure op: ' + String(measure.op))
  return { ...base, value, nonNullCount, nullCount, ignoredNonNumeric }
}
