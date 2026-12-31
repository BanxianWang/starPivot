# -*- coding: utf-8 -*-
"""starPivot T53 · 右栏自适应成果的已校验数据集（ValidatedDataset v1.0）。

职责边界：
  - 输入只限本次对话轮次已经产生的工具返回（T24/T25 校验时使用的 tools 数组）；
  - 不调用模型、不访问业务库、不新增 MCP / 数据源；
  - 只做确定性的结构归一化：从工具业务 JSON 中选取一张主表，按行展开为
    “行 × 字段路径”，保留 null、冲突、警告与来源指针；不做单位换算、不裁决冲突、
    不生成任何业务数值。

输出即 ValidatedDataset v1.0；`dataRef.datasetFingerprint` = SHA-256(canonicalJson(rows))。
canonicalJson 的定义见 `canonical_json`（UTF-8、键按 Unicode 码点排序、无空白、
不使用 ASCII 转义；数组保持原顺序）。行指针和字段相对指针让每个单元格可回溯到
该工具返回业务 JSON 的精确位置：cellPointer = rowPointers[i] + field.pointer。
"""
from __future__ import annotations

import datetime as _dt
import hashlib
import json
import re
from collections import OrderedDict
from typing import Any, Optional

from .judge import normalize_tool_entries

__all__ = ["DATASET_SCHEMA_VERSION", "build_dataset", "canonical_json", "dataset_fingerprint"]

DATASET_SCHEMA_VERSION = "1.0"

# 复合视图工具的主表字段：只声明确定性的“优先主表”，不在这里做任何业务汇总。
_TOOL_PREFERRED = {
    "composite_get_wo_kitting": ("components", "shortages"),
    "composite_get_wo_quality": ("defectRows", "reportRows", "steps", "inspectionRows", "ncrs"),
    "composite_get_batch_trace": ("rows", "ncrs", "inspections"),
}
# 纯服务发现 / 元数据工具，不产出可呈现的业务行集。
_NON_TABULAR_TOOLS = {"composite_get_sources"}
# 未知工具或复合工具回退：优先这些常见表字段；仍没有时选择元素为对象的最大数组。
_GENERIC_PREFERRED = ("rows", "items", "records", "list", "components", "data")

_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_DATETIME_RE = re.compile(r"^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}")
_TIME_RE = re.compile(r"^\d{2}:\d{2}(?::\d{2})?$")


def canonical_json(value: Any) -> str:
    """与语言无关的规范化 JSON：排序键、紧凑分隔符、不转义中文、拒绝 NaN/Infinity。"""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"),
                      allow_nan=False)


def dataset_fingerprint(rows: list) -> str:
    """规范化行集的 SHA-256；只绑定数据，不绑定标题/呈现方案/生成配置。"""
    return hashlib.sha256(canonical_json(rows).encode("utf-8")).hexdigest()


def _escape_pointer(token: str) -> str:
    return str(token).replace("~", "~0").replace("/", "~1")


def _table_pointer(key: str) -> str:
    return _pointer(key) if key else ""


def _pointer(*tokens: Any) -> str:
    if not tokens:
        return ""
    return "/" + "/".join(_escape_pointer(str(t)) for t in tokens)


def _is_scalar(value: Any) -> bool:
    return value is None or isinstance(value, (str, int, float, bool))


def _scalar_type(value: Any) -> Optional[str]:
    if value is None:
        return None
    if isinstance(value, bool):
        return "boolean"
    if isinstance(value, int):
        return "integer"
    if isinstance(value, float):
        return "number"
    if isinstance(value, str):
        s = value.strip()
        if _DATE_RE.match(s):
            return "date"
        if _DATETIME_RE.match(s):
            return "datetime"
        if _TIME_RE.match(s):
            return "time"
    return "string"


def _merge_types(types: set) -> str:
    if not types:
        return "string"
    if types <= {"integer", "number"}:
        return "integer" if types == {"integer"} else "number"
    if len(types) == 1:
        return next(iter(types))
    # 同一列混合多种结构（例如既有日期又有文本）时按文本保留原值，不做强制转换。
    return "string"


def _flatten_row(row: dict) -> OrderedDict:
    """把一行对象摊平成 有序 {路径: (标量值, 相对 JSON 指针)}；数组字段不摊成标量列。"""
    out: OrderedDict = OrderedDict()

    def walk(node: Any, parts: list, ptrs: list):
        if isinstance(node, dict):
            for key, val in node.items():
                next_parts = parts + [str(key)]
                next_ptrs = ptrs + [str(key)]
                if isinstance(val, dict):
                    if val:
                        walk(val, next_parts, next_ptrs)
                elif isinstance(val, list):
                    # 嵌套数组（例如 inspections）不是单值列：保持原样在来源里，不虚构标量列。
                    continue
                elif _is_scalar(val):
                    path = ".".join(next_parts)
                    if path and path not in out:
                        out[path] = (val, _pointer(*next_ptrs)[1:] if next_ptrs else "")
        elif _is_scalar(node):
            out["value"] = (node, "")

    walk(row, [], [])
    return out


def _array_candidates(data: Any) -> dict:
    if isinstance(data, list):
        return {"": data}
    if isinstance(data, dict):
        return {k: v for k, v in data.items() if isinstance(v, list)}
    return {}


def _is_object_rows(rows: Any) -> bool:
    return isinstance(rows, list) and (len(rows) == 0 or all(isinstance(x, dict) for x in rows))


def _select_primary(normalized: list):
    """返回 (seq, normalized_entry, key, rows)；seq 为 1 起算的原始调用序号。"""
    empty_fallback = None
    generic_fallback = None
    # 取最后一条可用调用：重生成阶段重新取到的更新数据优先于首轮旧数据（不把旧结果冒充本轮）。
    for idx in range(len(normalized) - 1, -1, -1):
        norm = normalized[idx]
        if not norm.get("valid"):
            continue
        tool = str(norm.get("tool") or "")
        if tool in _NON_TABULAR_TOOLS:
            continue
        arrays = _array_candidates(norm.get("data"))
        preferred = _TOOL_PREFERRED.get(tool, _GENERIC_PREFERRED)
        for key in preferred:
            if key not in arrays:
                continue
            rows = arrays.get(key)
            if not _is_object_rows(rows):
                continue
            if rows:
                return idx + 1, norm, key, rows
            if empty_fallback is None:
                empty_fallback = (idx + 1, norm, key, rows)
        if tool not in _TOOL_PREFERRED:
            for key, rows in arrays.items():
                if not _is_object_rows(rows) or not rows:
                    continue
                if generic_fallback is None or len(rows) > len(generic_fallback[3]):
                    generic_fallback = (idx + 1, norm, key, rows)
    return generic_fallback or empty_fallback


def _collect_enveloped(normalized: list, field: str) -> list:
    """原样收集所有成功返回里的顶层数组字段（conflicts / warnings / undetermined）。"""
    out = []
    seen = set()
    for idx, norm in enumerate(normalized):
        if not norm.get("valid"):
            continue
        data = norm.get("data")
        if not isinstance(data, dict):
            continue
        arr = data.get(field)
        if not isinstance(arr, list):
            continue
        for j, item in enumerate(arr):
            # 重生成会重新调用工具；两次返回的 retrievedAt 等元数据可能不同，但同一条冲突 /
            # 警告内容相同。只按“字段 + 该条原对象”去重，避免把同一条冲突重复计数/重复展示。
            # 冲突对象本身不改写、不合并不同 topic；仅消除重复证据。
            dedupe = (field, canonical_json(item))
            if dedupe in seen:
                continue
            seen.add(dedupe)
            out.append({
                "callSeq": idx + 1,
                "tool": norm.get("tool"),
                "pointer": _pointer(field, j),
                "value": item,
            })
    return out


def _source_entry(idx: int, raw: Any, norm: dict, primary) -> dict:
    entry = {"callSeq": idx + 1, "tool": norm.get("tool") or f"tool#{idx + 1}",
             "status": "SUCCESS" if norm.get("valid") else "FAILED"}
    if isinstance(raw, dict):
        if isinstance(raw.get("elapsedMs"), (int, float)) and not isinstance(raw.get("elapsedMs"), bool):
            entry["elapsedMs"] = raw.get("elapsedMs")
        inp = raw.get("input")
        if inp is not None:
            if isinstance(inp, str):
                try:
                    parsed = json.loads(inp)
                    entry["arguments"] = parsed
                except (ValueError, TypeError):
                    entry["arguments"] = inp[:1000]
            else:
                entry["arguments"] = inp
    if norm.get("valid"):
        if primary is not None and primary[0] == idx + 1:
            entry["tablePointer"] = _table_pointer(primary[2])
            entry["rowCount"] = len(primary[3])
        else:
            entry["tablePointer"] = None
    else:
        entry["error"] = norm.get("error")
    return entry


def build_dataset(turn_id: Any, tools: Any, validated_at: Optional[str] = None,
                  validation_mode: Optional[str] = None) -> dict:
    """把一轮已校验的工具返回构造成 ValidatedDataset v1.0（纯函数，可重复运行）。"""
    raw_tools = list(tools or [])
    normalized = normalize_tool_entries(raw_tools)
    primary = _select_primary(normalized)
    rows: list = []
    fields: list = []
    row_pointers: list = []
    source = None
    if primary is not None:
        seq, norm, key, raw_rows = primary
        flattened = [_flatten_row(r if isinstance(r, dict) else {"value": r}) for r in raw_rows]
        # 字段并集按首次出现顺序；所有行都带相同字段集合，缺失写 null（显示未知，不补默认值）。
        union: OrderedDict = OrderedDict()
        for fm in flattened:
            for path, (value, ptr) in fm.items():
                if path not in union:
                    union[path] = {"ptr": ptr, "types": set(), "nulls": 0, "present": 0}
                if value is None:
                    union[path]["nulls"] += 1
                else:
                    union[path]["types"].add(_scalar_type(value))
                # present 包含显式 null；缺席（该行没有此路径）另由 len(rows)-present 计入缺失。
                union[path]["present"] += 1
        for fm in flattened:
            row = OrderedDict()
            for path in union.keys():
                row[path] = fm[path][0] if path in fm else None
            rows.append(row)
        for path, meta in union.items():
            fields.append({
                "path": path,
                "label": path.split(".")[-1],
                "dataType": _merge_types(meta["types"]),
                "nullable": meta["nulls"] > 0 or meta["present"] < len(rows),
                "nullCount": meta["nulls"] + (len(rows) - meta["present"]),
                "pointer": meta["ptr"],
            })
        row_pointers = [_pointer(key, i) if key else _pointer(i) for i in range(len(raw_rows))]
        source = {"callSeq": seq, "tool": norm.get("tool") or f"tool#{seq}",
                  "pointer": _table_pointer(key), "rowCount": len(raw_rows)}

    # 原始数据 / 无效返回分类。
    any_valid = any(n.get("valid") for n in normalized)
    if rows:
        status = "OK"
    elif any_valid:
        status = "EMPTY_RESULT"
    elif normalized:
        status = "QUERY_FAILED"
    else:
        status = "TOOL_MISSING"

    validated_at = validated_at or _dt.datetime.now().astimezone().isoformat(timespec="seconds")
    null_cells = sum(int(f["nullCount"]) for f in fields)
    fields_with_null = [f["path"] for f in fields if f["nullCount"] > 0]
    conflicts = _collect_enveloped(normalized, "conflicts")
    warnings = _collect_enveloped(normalized, "warnings")
    undetermined = _collect_enveloped(normalized, "undetermined")
    sources = [_source_entry(i, raw, n, primary) for i, (raw, n) in enumerate(zip(raw_tools, normalized))]
    failed_tools = [{"callSeq": i + 1, "tool": n.get("tool"), "error": n.get("error")}
                    for i, n in enumerate(normalized) if not n.get("valid")]
    dataset = {
        "schemaVersion": DATASET_SCHEMA_VERSION,
        "status": status,
        "dataRef": {
            "turnId": str(turn_id),
            "datasetFingerprint": dataset_fingerprint(rows),
            "validatedAt": validated_at,
        },
        "rowCount": len(rows),
        "columnCount": len(fields),
        "fields": fields,
        "rows": rows,
        "rowPointers": row_pointers,
        "source": source,
        "sources": sources,
        "missing": {"nullCells": null_cells, "fieldsWithNull": fields_with_null},
        "conflicts": conflicts,
        "warnings": warnings,
        "undetermined": undetermined,
        "failedTools": failed_tools,
    }
    if validation_mode:
        dataset["validationMode"] = validation_mode
    return dataset
