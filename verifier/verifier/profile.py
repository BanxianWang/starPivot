# -*- coding: utf-8 -*-
"""starPivot T54 · 数据形态画像（DataShapeProfile v1.0，确定性，非 AI）。

只读取 ValidatedDataset v1.0（T53）已归一化的 rows/fields/dataRef/missing/conflicts，
不新增数据源、不访问数据库、不补充任何业务值。输出可用于 T54 报表规划与 T57 看板规划。
"""
from __future__ import annotations

import hashlib
import re
from collections import Counter, OrderedDict
from typing import Any

from .dataset import canonical_json

__all__ = ["PROFILE_SCHEMA_VERSION", "build_profile"]

PROFILE_SCHEMA_VERSION = "1.0"

# 仅用于呈现的常见字段中文名（显示元数据，不改变值）；未知字段按通用词表推导。
_LABELS = {
    "itemNo": "项次", "itemSeq": "项次", "itemName": "检验项目",
    "componentCode": "子件编码", "componentName": "子件名称", "spec": "规格型号",
    "qtyPer": "单位用量", "qtyUnit": "用量单位", "scrapRate": "损耗率",
    "required.value": "需求量", "required.unit": "需求单位",
    "available.value": "可用量", "available.unit": "可用单位",
    "frozen.value": "冻结量", "frozen.unit": "冻结单位",
    "inInspection.value": "在检量", "inInspection.unit": "在检单位",
    "shortage.value": "缺口量", "shortage.unit": "缺口单位",
    "unitStatus": "单位状态", "measuredValue": "实测值", "measuredUnit": "实测单位",
    "itemResult": "判定", "itemTime": "检验时间", "inspectionNo": "检验单号",
    "stepNo": "工序号", "stepLabel": "工序", "operationCode": "工序编码",
    "operationName": "工序名称", "workCenter": "工作中心", "inspectionPoint": "检验点",
    "reportedQuantity": "报工数量", "quantityUnit": "数量单位", "reportStatus": "报工状态",
    "defectCode": "缺陷编码", "defectDescription": "缺陷描述", "mesQty": "MES不良数量",
    "qmsQty": "QMS不良数量", "unit": "单位", "foundTime": "发现时间", "foundDate": "发现日期",
    "defectQty": "不良数量", "defectRecordCount": "不良记录数", "defectQtyTotal": "不良总数",
    "workOrderCount": "涉及工单数", "stepCount": "涉及工序数", "reportId": "报工单号",
    "operator": "操作工", "equipment": "设备", "shift": "班次",
    "seq": "序号", "time": "时间", "system": "系统", "recordType": "记录类型",
    "recordId": "记录号", "batchNo": "批号", "workOrderNo": "工单号", "orderNo": "订单号",
    "direction": "方向", "qty": "数量", "status": "状态", "detail": "明细",
    "sourceTool": "来源工具", "supplier": "供应商", "supplierCode": "供应商编码",
    "supplierName": "供应商名称", "materialCode": "物料编码", "materialName": "物料名称",
    "defectQtyTotal2": "不良总数",
}

_TOKENS = OrderedDict([
    ("workOrderNo", "工单号"), ("orderNo", "订单号"), ("batchNo", "批号"),
    ("item", "项"), ("seq", "序号"), ("name", "名称"), ("code", "编码"),
    ("qty", "数量"), ("quantity", "数量"), ("unit", "单位"), ("time", "时间"),
    ("date", "日期"), ("count", "数"), ("no", "号"), ("status", "状态"),
    ("type", "类型"), ("amount", "金额"), ("value", "值"), ("rate", "率"),
    ("label", "名称"), ("desc", "描述"), ("description", "描述"), ("id", "编号"),
])

_IDENTIFIER_SUFFIX = ("Code", "No", "Id", "No.", "编号")
_MEASURE_HINTS = ("Qty", "Quantity", "Count", "Amount", "Total", "Rate", "Stock",
                  "Price", "value", "Value", "Num")
_TEXT_HINTS = ("Name", "Desc", "Description", "Spec", "Remark", "Note", "Message",
               "Detail", "Cause", "Text", "Novel")


def _has_cjk(text: str) -> bool:
    return any("\u4e00" <= ch <= "\u9fff" for ch in text)


def _split_tokens(path: str) -> list[str]:
    tokens = []
    for part in re.split(r"[._]", path):
        tokens.extend(re.findall(r"[A-Z]+(?=[A-Z][a-z]|$)|[A-Z]?[a-z]+|[0-9]+", part) or [part])
    return [t for t in tokens if t]


def _label(path: str, fallback: str | None = None) -> str:
    if path in _LABELS:
        return _LABELS[path]
    last = path.split(".")[-1]
    if last in _LABELS:
        return _LABELS[last]
    tokens = _split_tokens(path)
    zh = []
    for token in tokens:
        low = token.lower()
        hit = None
        for key, val in _TOKENS.items():
            if key.lower() == low:
                hit = val
                break
        if hit:
            zh.append(hit)
        else:
            zh = []
            break
    if zh:
        return "".join(zh)
    if fallback and fallback != path:
        return fallback
    return last if last else path


def _distinct_key(value: Any) -> str:
    return type(value).__name__ + ":" + canonical_json(value)


def _cardinality(distinct: int) -> str:
    if distinct <= 1:
        return "single"
    if distinct <= 10:
        return "low"
    if distinct <= 50:
        return "medium"
    return "high"


def _is_numeric(dtype: str) -> bool:
    return dtype in ("integer", "number")


def _is_temporal(dtype: str) -> bool:
    return dtype in ("date", "datetime", "time")


def _unit_for(path: str, dtype: str, rows: list[dict], field_paths: set[str], last_segment: str):
    """从同源返回里的兄弟/全局单位字段推导单位；混合单位返回 None 并标记 mixed。"""
    if not _is_numeric(dtype):
        return None, None
    candidates = []
    if path.endswith(".value"):
        sib = path[:-6] + ".unit"
        if sib in field_paths:
            candidates.append(sib)
    if last_segment.endswith(("Qty", "Quantity")) or last_segment in ("qty", "value", "amount"):
        for cand in ("unit", "quantityUnit", "qtyUnit", "measuredUnit"):
            if cand in field_paths and cand not in candidates:
                candidates.append(cand)
        prefix = path.rsplit(".", 1)[0] + ".unit" if "." in path else None
        if prefix and prefix in field_paths and prefix not in candidates:
            candidates.append(prefix)
    for cand in candidates:
        vals = []
        for row in rows:
            v = row.get(cand)
            if v is not None and isinstance(v, (str, int, float)) and not isinstance(v, bool):
                vals.append(str(v))
        uniq = sorted(set(vals))
        if len(uniq) == 1:
            return uniq[0], None
        if len(uniq) > 1:
            return None, "mixed_unit"
    return None, None


def _semantic(path: str, dtype: str, distinct: int, last: str, rows: list[dict], total: int) -> str:
    if _is_temporal(dtype):
        return "temporal"
    low = last.lower()
    if last.endswith("Unit") or last in ("unitStatus", "measuredUnit", "qtyUnit") or low.endswith("unit"):
        return "dimension"
    if dtype == "boolean":
        return "flag"
    if last.endswith(("Seq", "Code", "No", "Id")) or last in ("seq", "itemNo"):
        return "identifier"
    if _is_numeric(dtype):
        if last.endswith(_MEASURE_HINTS) or any(h.lower() in low for h in ("qty", "count", "amount", "total", "rate", "stock", "price")):
            # 计数/度量：唯一值的序号类已在上面排除。
            return "measure"
        # 数值维度（如工序号）保留为 dimension，不误当作度量。
        return "dimension"
    if any(h.lower() in low for h in ("name", "desc", "spec", "remark", "note", "message", "detail", "cause")):
        if distinct <= 50 and low not in ("detail",):
            return "dimension"
        return "text"
    if low.endswith("value"):
        return "text"
    if distinct <= 50:
        return "dimension"
    return "text"


def _shape_tags(row_count: int, dims: list, measures: list, temporal: list):
    tags: list[str] = []
    if not measures:
        tags.append("detail")
    elif row_count == 1 and not dims:
        tags.append("metric_summary")
    elif temporal and measures:
        tags.extend(["time_series", "grouped_summary"])
    elif dims and measures:
        tags.extend(["grouped_summary", "comparison"])
    elif measures:
        tags.append("metric_summary")
    else:
        tags.append("detail")
    if temporal:
        tags.append("time_series")
    if measures:
        tags.append("distribution")
    if dims and measures:
        tags.append("composition")
    # 去重保序
    seen = set()
    tags = [t for t in tags if not (t in seen or seen.add(t))]

    if "metric_summary" in tags and not dims:
        forms = ["metric_summary"]
        charts = ["kpi"]
        notes = ["指标摘要：单行 / 无分组维度，适合按度量汇总；不得据空值补 0。"]
    elif "time_series" in tags and temporal and measures:
        forms = ["time_series_table", "grouped_summary"]
        charts = ["line", "bar"]
        notes = ["时间序列：存在时间字段 %s，可按时间排序/分桶；未返回的时间点不补 0。" % ",".join(temporal)]
    elif "grouped_summary" in tags and dims and measures:
        forms = ["grouped_summary", "metric_summary"]
        charts = ["bar", "pie", "scatter", "kpi"]
        notes = ["分组汇总：存在维度与度量；汇总/计数由渲染层从同源 rows 重算。"]
    else:
        forms = ["detail_table"]
        charts = ["table"]
        notes = ["明细：无度量字段，按原始行呈现；图表页无法判断合适表达时显式降级为基础表格。"]
    if row_count == 1 and not dims and "metric_summary" not in tags:
        tags.append("metric_summary")
    return tags, forms, charts, notes


def build_profile(dataset: dict) -> dict:
    """ValidatedDataset → DataShapeProfile v1.0（纯函数、可重复、确定性）。"""
    data_ref = dataset.get("dataRef") or {}
    rows = list(dataset.get("rows") or [])
    fields_src = list(dataset.get("fields") or [])
    row_count = len(rows)
    paths = [f.get("path") for f in fields_src]
    field_paths = set(paths)

    fields = []
    dimensions = []
    measures = []
    temporal_fields = []
    dist_numeric = []
    dist_categorical = []
    dist_time = []

    conflict_text = canonical_json(dataset.get("conflicts") or [])

    for fsrc in fields_src:
        path = fsrc.get("path")
        dtype = fsrc.get("dataType") or "string"
        last = path.split(".")[-1] if path else path
        values = [r.get(path) for r in rows]
        nonnull = [v for v in values if v is not None]
        distinct_keys = {_distinct_key(v) for v in nonnull}
        distinct = len(distinct_keys)
        semantic = _semantic(path, dtype, distinct, last, rows, row_count)
        unit, unit_flag = _unit_for(path, dtype, rows, field_paths, last)
        null_count = sum(1 for v in values if v is None)
        # 以 dataset 字段元数据 nullCount 为权威（两者规则一致）；缺失统计以 dataset 为准。
        if isinstance(fsrc.get("nullCount"), int):
            null_count = fsrc.get("nullCount")
        flags = []
        if null_count > 0:
            flags.append("nulls")
        if conflict_text != "[]" and path and (path in conflict_text or last in conflict_text):
            flags.append("conflict")
        if unit_flag:
            flags.append(unit_flag)
        card = _cardinality(distinct)
        entry = {
            "path": path, "label": _label(path, fsrc.get("label")),
            "dataType": dtype, "semantic": semantic, "unit": unit,
            "nullable": bool(fsrc.get("nullable")) or null_count > 0,
            "nullCount": int(null_count), "distinctCount": distinct,
            "cardinality": card,
        }
        if semantic == "identifier" and row_count > 0 and distinct == row_count and null_count == 0:
            entry["isKey"] = True
        if flags:
            entry["qualityFlags"] = flags
        fields.append(entry)

        if semantic == "temporal":
            temporal_fields.append(path)
        elif semantic in ("dimension", "identifier"):
            dimensions.append(path)
        elif semantic == "measure":
            measures.append(path)

        if _is_numeric(dtype):
            nums = [v for v in nonnull if isinstance(v, (int, float)) and not isinstance(v, bool)]
            dist_numeric.append({
                "field": path,
                "min": min(nums) if nums else None,
                "max": max(nums) if nums else None,
                "zeroCount": sum(1 for v in nums if v == 0),
                "distinctCount": distinct,
            })
        if dtype in ("string", "boolean") and distinct <= 50 and not _is_temporal(dtype):
            cnt = Counter()
            for v in nonnull:
                cnt[str(v).lower() if isinstance(v, bool) else str(v)] += 1
            top = sorted(cnt.items(), key=lambda kv: (-kv[1], kv[0]))[:5]
            dist_categorical.append({
                "field": path, "distinctCount": distinct,
                "topValues": [{"value": k, "count": c} for k, c in top],
            })
        if semantic == "temporal":
            strvals = sorted(str(v) for v in nonnull)
            if not strvals:
                hint = "unknown"
            elif all(re.match(r"^\d{4}-\d{2}$", v) for v in strvals):
                hint = "month"
            else:
                hint = "day" if re.search(r"\d{4}-\d{2}-\d{2}", strvals[0]) else "unknown"
            dist_time.append({
                "field": path, "min": strvals[0] if strvals else None,
                "max": strvals[-1] if strvals else None, "granularityHint": hint,
            })

    tags, forms, charts, extra_notes = _shape_tags(row_count, dimensions, measures, temporal_fields)
    missing = dataset.get("missing") or {
        "nullCells": sum(int(f.get("nullCount") or 0) for f in fields_src),
        "fieldsWithNull": [f.get("path") for f in fields_src if (f.get("nullCount") or 0) > 0],
    }
    conflicts_raw = dataset.get("conflicts") or []
    subjects = []
    for item in conflicts_raw:
        val = item.get("value") if isinstance(item, dict) else None
        if isinstance(val, dict):
            topic = val.get("topic") or val.get("code") or val.get("field")
            subject = val.get("subject") or val.get("field")
            if topic and subject:
                subjects.append(str(topic) + ":" + str(subject))
            elif topic:
                subjects.append(str(topic))
            elif subject:
                subjects.append(str(subject))
        elif isinstance(item, dict) and item.get("pointer"):
            subjects.append(str(item.get("pointer")))
    subjects = list(dict.fromkeys(subjects))

    profile_notes = [
        "数据形态：%d 行 × %d 列；measure=%d、dimension=%d、temporal=%d。" % (
            row_count, len(fields), len(measures), len(dimensions), len(temporal_fields)),
    ]
    if int(missing.get("nullCells") or 0) > 0:
        profile_notes.append("缺失单元格 %d 个，保留为 null；渲染显示未知，不补 0。" % int(missing.get("nullCells") or 0))
    if conflicts_raw:
        profile_notes.append("顶层冲突 %d 条，原样保留并列，不裁决。" % len(conflicts_raw))
    profile_notes.extend(extra_notes)

    seed = canonical_json({"dataRef": data_ref, "rows": rows}).encode("utf-8")
    profile_id = "prof-" + hashlib.sha256(seed).hexdigest()[:20]
    profile = {
        "schemaVersion": PROFILE_SCHEMA_VERSION,
        "profileId": profile_id,
        "dataRef": data_ref,
        "rowCount": row_count,
        "columnCount": len(fields),
        "fields": fields,
        "dimensions": dimensions,
        "measures": measures,
        "temporalFields": temporal_fields,
        "shapeTags": tags,
        "missing": missing,
        "conflicts": {"count": len(conflicts_raw), "subjects": subjects},
        "distribution": {"numeric": dist_numeric, "categorical": dist_categorical, "time": dist_time},
        "suggestedReportForms": forms,
        "suggestedChartTypes": charts,
        "profileNotes": profile_notes,
    }
    return profile
