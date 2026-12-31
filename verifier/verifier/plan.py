# -*- coding: utf-8 -*-
"""starPivot T54 · ReportPresentation v1.1 确定性校验与安全降级 + 指纹。

只做纯引用与形态约束校验：不调用模型、不访问数据库、不改写业务值。
planFingerprint = SHA-256(canonicalJson(presentation))；与 datasetFingerprint 独立。
"""
from __future__ import annotations

import hashlib
import re
from typing import Any

from .dataset import canonical_json

__all__ = ["REPORT_PLAN_VERSION", "validate_report_plan", "plan_fingerprint",
           "fallback_report_plan", "build_plan_result"]

REPORT_PLAN_VERSION = "1.1"
FORMS = ("detail_table", "grouped_summary", "time_series_table", "metric_summary", "crosstab")
OPS = ("sum", "avg", "min", "max", "count_rows", "count_non_null", "count_distinct")
NUMERIC_OPS = ("sum", "avg", "min", "max")
COLUMN_FORMATS = ("text", "number", "integer", "date", "datetime", "percent")
ALIGNS = ("left", "right", "center")
OPERATORS = ("eq", "neq", "in", "between", "gte", "lte", "contains")
GRANULARITIES = ("day", "week", "month")
FORBIDDEN_KEYS = {"rows", "rawRows", "dataset", "points", "seriesData", "dataRows", "data", "values", "records"}
EXTERNAL_RE = re.compile(r"(?i)(https?://|javascript:|vbscript:|data:text/html|<script|@import\s|url\s*\()")

_REPORT_KEYS = {"schemaVersion", "kind", "title", "subtitle", "dataRef", "form", "columns",
                "measures", "groups", "sort", "pagination", "filters", "totals", "dataAsOf",
                "sources", "notes", "timeBucket"}
_DATA_REF_KEYS = {"turnId", "datasetFingerprint", "validatedAt"}
_MEASURE_KEYS = {"measureId", "label", "op", "field", "unit", "decimals", "nullPolicy"}
_COLUMN_KEYS = {"columnId", "label", "kind", "field", "measureId", "unit", "format", "align", "sortable"}
_FORMAT_KEYS = {"type", "decimals"}
_GROUP_KEYS = {"by", "includeSubtotal"}
_SORT_KEYS = {"key", "direction", "nulls"}
_PAGINATION_KEYS = {"pageSize", "mode"}
_FILTER_KEYS = {"field", "operator", "value", "display"}
_TOTALS_KEYS = {"show", "label"}
_TIME_BUCKET_KEYS = {"field", "granularity"}


def plan_fingerprint(plan: dict) -> str:
    return hashlib.sha256(canonical_json(plan).encode("utf-8")).hexdigest()


def _is_nonempty_str(value: Any) -> bool:
    return isinstance(value, str) and len(value.strip()) > 0


def _is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _scan_forbidden(node: Any, errors: list, path: str = "") -> None:
    if isinstance(node, dict):
        for key, value in node.items():
            if key in FORBIDDEN_KEYS:
                errors.append("plan contains raw-data-like key: %s%s" % (path, key))
            _scan_forbidden(value, errors, path + str(key) + ".")
    elif isinstance(node, list):
        for i, value in enumerate(node):
            _scan_forbidden(value, errors, path + str(i) + ".")
    elif isinstance(node, str):
        if EXTERNAL_RE.search(node):
            errors.append("plan contains external URL/script-like text at %s" % path.rstrip("."))


def validate_report_plan(plan: Any, dataset: dict, profile: dict) -> dict:
    """校验 ReportPresentation v1.1；返回 {valid, errors, planFingerprint}。"""
    errors: list[str] = []
    if not isinstance(plan, dict):
        return {"valid": False, "errors": ["plan is not a JSON object"], "planFingerprint": None}

    for key in plan:
        if key not in _REPORT_KEYS:
            errors.append("unknown top-level key: %s" % key)
    for key in ("schemaVersion", "kind", "title", "dataRef", "form", "columns", "measures",
                "groups", "sort", "pagination", "filters", "dataAsOf", "sources"):
        if key not in plan:
            errors.append("missing required key: %s" % key)

    if plan.get("schemaVersion") != REPORT_PLAN_VERSION:
        errors.append("schemaVersion must be %s" % REPORT_PLAN_VERSION)
    if plan.get("kind") != "report":
        errors.append("kind must be report")
    if not _is_nonempty_str(plan.get("title")):
        errors.append("title must be non-empty string")
    if "subtitle" in plan and not isinstance(plan.get("subtitle"), str):
        errors.append("subtitle must be string")

    # dataRef 必须与数据集/画像完全一致（含 turnId + datasetFingerprint + validatedAt）
    data_ref = plan.get("dataRef")
    if not isinstance(data_ref, dict) or set(data_ref.keys()) - _DATA_REF_KEYS:
        errors.append("dataRef invalid")
    else:
        if not _is_nonempty_str(data_ref.get("turnId")) or not isinstance(data_ref.get("datasetFingerprint"), str):
            errors.append("dataRef missing turnId/datasetFingerprint")
        if data_ref != dataset.get("dataRef") or data_ref != profile.get("dataRef"):
            errors.append("dataRef mismatch with validated dataset/profile")

    fields = {f.get("path"): f for f in (profile.get("fields") or []) if isinstance(f, dict)}
    dimensions = set(profile.get("dimensions") or [])
    measures_profile = set(profile.get("measures") or [])
    temporal = set(profile.get("temporalFields") or [])
    numeric_fields = {p for p, f in fields.items()
                      if f.get("dataType") in ("integer", "number")}
    form = plan.get("form")
    if form not in FORMS:
        errors.append("form invalid: %s" % form)
    if form == "crosstab":
        errors.append("crosstab is reserved and not enabled in T54")

    # measures
    measure_defs: dict[str, dict] = {}
    measures = plan.get("measures")
    if not isinstance(measures, list):
        errors.append("measures must be array")
        measures = []
    for m in measures:
        if not isinstance(m, dict):
            errors.append("measure must be object"); continue
        for k in m:
            if k not in _MEASURE_KEYS:
                errors.append("unknown measure key: %s" % k)
        mid = m.get("measureId")
        if not isinstance(mid, str) or not re.match(r"^m[0-9A-Za-z_]+$", mid):
            errors.append("invalid measureId: %s" % mid); continue
        if mid in measure_defs:
            errors.append("duplicate measureId: %s" % mid)
        measure_defs[mid] = m
        if not _is_nonempty_str(m.get("label")):
            errors.append("measure %s label invalid" % mid)
        op = m.get("op")
        if op not in OPS:
            errors.append("measure %s op invalid: %s" % (mid, op))
        field = m.get("field")
        if op == "count_rows":
            if field is not None:
                errors.append("measure %s count_rows field must be null" % mid)
        else:
            if not isinstance(field, str) or field not in fields:
                errors.append("measure %s field missing from profile: %s" % (mid, field))
            elif op in NUMERIC_OPS and field not in measures_profile:
                errors.append("measure %s numeric op requires a profile.measures field: %s" % (mid, field))
        if "unit" in m and m.get("unit") is not None and not isinstance(m.get("unit"), str):
            errors.append("measure %s unit invalid" % mid)
        decimals = m.get("decimals")
        if not _is_int(decimals) or not (0 <= decimals <= 6):
            errors.append("measure %s decimals invalid" % mid)
        if "nullPolicy" in m and m.get("nullPolicy") not in ("display_unknown", "exclude_from_aggregate"):
            errors.append("measure %s nullPolicy invalid" % mid)

    # columns
    columns = plan.get("columns")
    if not isinstance(columns, list) or not (1 <= len(columns) <= 40):
        errors.append("columns must be array of 1..40")
        columns = []
    column_defs: dict[str, dict] = {}
    measure_columns = set()
    dimension_columns = set()
    for col in columns:
        if not isinstance(col, dict):
            errors.append("column must be object"); continue
        for k in col:
            if k not in _COLUMN_KEYS:
                errors.append("unknown column key: %s" % k)
        cid = col.get("columnId")
        if not isinstance(cid, str) or not re.match(r"^c[0-9]{1,3}$", cid):
            errors.append("invalid columnId: %s" % cid); continue
        if cid in column_defs:
            errors.append("duplicate columnId: %s" % cid)
        column_defs[cid] = col
        if not _is_nonempty_str(col.get("label")):
            errors.append("column %s label invalid" % cid)
        kind = col.get("kind")
        if kind == "dimension":
            field = col.get("field")
            if not isinstance(field, str) or field not in fields:
                errors.append("column %s field missing from profile: %s" % (cid, field))
            elif field in measures_profile and form != "detail_table":
                errors.append("column %s dimension references a measure field: %s" % (cid, field))
            if "measureId" in col:
                errors.append("column %s dimension must not carry measureId" % cid)
            dimension_columns.add(cid)
        elif kind == "measure":
            mid = col.get("measureId")
            if not isinstance(mid, str) or mid not in measure_defs:
                errors.append("column %s measureId missing: %s" % (cid, mid))
            if "field" in col:
                errors.append("column %s measure must not carry raw field" % cid)
            measure_columns.add(cid)
        else:
            errors.append("column %s kind invalid: %s" % (cid, kind))
        if "unit" in col and col.get("unit") is not None and not isinstance(col.get("unit"), str):
            errors.append("column %s unit invalid" % cid)
        if "format" in col:
            fmt = col.get("format")
            if not isinstance(fmt, dict) or not fmt.get("type") in COLUMN_FORMATS or (set(fmt.keys()) - _FORMAT_KEYS):
                errors.append("column %s format invalid" % cid)
            elif "decimals" in fmt and (not _is_int(fmt.get("decimals")) or not (0 <= fmt.get("decimals") <= 6)):
                errors.append("column %s format.decimals invalid" % cid)
        if "align" in col and col.get("align") not in ALIGNS:
            errors.append("column %s align invalid" % cid)
        if "sortable" in col and not isinstance(col.get("sortable"), bool):
            errors.append("column %s sortable invalid" % cid)

    # 所有声明的 measure 必须在列中实际呈现（不产生无口径的隐藏度量）
    for mid in measure_defs:
        if not any(c.get("measureId") == mid for c in columns if isinstance(c, dict)):
            errors.append("measure %s is not referenced by any column" % mid)

    # groups
    groups = plan.get("groups")
    if not isinstance(groups, list):
        errors.append("groups must be array"); groups = []
    group_by_all = []
    for g in groups:
        if not isinstance(g, dict):
            errors.append("group must be object"); continue
        if set(g.keys()) - _GROUP_KEYS:
            errors.append("unknown group key")
        by = g.get("by")
        if not isinstance(by, list) or not by or not all(isinstance(x, str) for x in by):
            errors.append("group.by must be non-empty string array"); continue
        for field in by:
            if field not in fields:
                errors.append("group field missing from profile: %s" % field)
            elif field not in dimensions:
                errors.append("group field is not a profile dimension: %s" % field)
            if field not in {c.get("field") for c in columns if isinstance(c, dict) and c.get("kind") == "dimension"}:
                errors.append("group field is not present as a dimension column: %s" % field)
        if "includeSubtotal" in g and not isinstance(g.get("includeSubtotal"), bool):
            errors.append("group includeSubtotal invalid")
        group_by_all.extend(by)

    # timeBucket (v1.1)
    time_bucket = plan.get("timeBucket")
    tb_field = None
    if time_bucket is not None:
        if not isinstance(time_bucket, dict) or set(time_bucket.keys()) != _TIME_BUCKET_KEYS:
            errors.append("timeBucket invalid")
        else:
            tb_field = time_bucket.get("field")
            if tb_field not in fields or tb_field not in temporal:
                errors.append("timeBucket.field is not a temporal profile field: %s" % tb_field)
            if time_bucket.get("granularity") not in GRANULARITIES:
                errors.append("timeBucket.granularity invalid")
            if form != "time_series_table":
                errors.append("timeBucket is only allowed for time_series_table")

    # 形态与列/度量/分组的匹配（不是固定模板，而是契约语义）
    if form == "detail_table":
        if measure_defs:
            errors.append("detail_table must not declare aggregated measures")
        if groups:
            errors.append("detail_table must not declare groups")
        if columns and measure_columns:
            errors.append("detail_table columns must be raw dimension fields")
    elif form == "grouped_summary":
        if not measure_defs or not measures:
            errors.append("grouped_summary requires measures")
        if not groups:
            errors.append("grouped_summary requires at least one group")
        if not dimension_columns or not measure_columns:
            errors.append("grouped_summary requires both dimension and measure columns")
    elif form == "time_series_table":
        if not measure_defs:
            errors.append("time_series_table requires measures")
        col_fields = {c.get("field") for c in columns if isinstance(c, dict) and c.get("kind") == "dimension"}
        if not (col_fields & temporal):
            errors.append("time_series_table requires a temporal column from profile.temporalFields")
        if tb_field is not None and tb_field not in col_fields:
            errors.append("timeBucket.field must be present as a temporal column")
        if not measure_columns:
            errors.append("time_series_table requires measure columns")
        if not groups and len(col_fields - temporal) == 0 and tb_field is None:
            # 单时间列的原始日期序列可接受（如 T51 示例），不强制分组。
            pass
    elif form == "metric_summary":
        if not measure_defs:
            errors.append("metric_summary requires measures")
        if groups:
            errors.append("metric_summary must not declare groups")
        if dimension_columns:
            errors.append("metric_summary columns must be measure columns only")
        if not measure_columns:
            errors.append("metric_summary requires measure columns")

    # sort
    sorts = plan.get("sort")
    if not isinstance(sorts, list):
        errors.append("sort must be array"); sorts = []
    sort_keys = set(column_defs) | set(measure_defs)
    for s in sorts:
        if not isinstance(s, dict) or set(s.keys()) - _SORT_KEYS:
            errors.append("sort item invalid"); continue
        if s.get("key") not in sort_keys:
            errors.append("sort key does not reference columnId/measureId: %s" % s.get("key"))
        if s.get("direction") not in ("asc", "desc"):
            errors.append("sort direction invalid")
        if "nulls" in s and s.get("nulls") not in ("first", "last"):
            errors.append("sort nulls invalid")

    # pagination
    pag = plan.get("pagination")
    if not isinstance(pag, dict) or set(pag.keys()) != _PAGINATION_KEYS:
        errors.append("pagination invalid")
    else:
        if not _is_int(pag.get("pageSize")) or not (1 <= pag.get("pageSize") <= 200):
            errors.append("pagination.pageSize invalid")
        if pag.get("mode") not in ("client", "server"):
            errors.append("pagination.mode invalid")

    # filters（只允许已校验字段；值必须为标量或标量数组，不能携带行对象）
    filters = plan.get("filters")
    if not isinstance(filters, list):
        errors.append("filters must be array"); filters = []
    for flt in filters:
        if not isinstance(flt, dict) or set(flt.keys()) - _FILTER_KEYS:
            errors.append("filter item invalid"); continue
        for key in ("field", "operator", "display"):
            if key not in flt:
                errors.append("filter missing %s" % key)
        if flt.get("field") not in fields:
            errors.append("filter field missing from profile: %s" % flt.get("field"))
        if flt.get("operator") not in OPERATORS:
            errors.append("filter operator invalid: %s" % flt.get("operator"))
        if not _is_nonempty_str(flt.get("display")):
            errors.append("filter display invalid")
        if "value" in flt:
            val = flt.get("value")
            if isinstance(val, dict):
                errors.append("filter value must not be object")
            elif isinstance(val, list):
                if not all(isinstance(x, (str, int, float, bool)) or x is None for x in val):
                    errors.append("filter value array must contain scalars only")
            elif not (isinstance(val, (str, int, float, bool)) or val is None):
                errors.append("filter value invalid")

    if "totals" in plan:
        totals = plan.get("totals")
        if not isinstance(totals, dict) or set(totals.keys()) - _TOTALS_KEYS:
            errors.append("totals invalid")
        else:
            if not isinstance(totals.get("show"), bool):
                errors.append("totals.show must be boolean")
            if "label" in totals and not isinstance(totals.get("label"), str):
                errors.append("totals.label invalid")
            if totals.get("show") and not measure_defs:
                errors.append("totals.show requires measures")

    if plan.get("dataAsOf") is not None:
        errors.append("dataAsOf must be null: dataset has no retrieval-as-of metadata")
    if "notes" in plan:
        notes = plan.get("notes")
        if not isinstance(notes, list) or not all(isinstance(x, str) for x in notes):
            errors.append("notes must be array of strings")

    # sources：只能是本轮已校验数据集的成功工具来源，不允许编造
    allowed_sources = []
    for src in dataset.get("sources") or []:
        if isinstance(src, dict) and src.get("status") == "SUCCESS" and isinstance(src.get("tool"), str):
            if src["tool"] not in allowed_sources:
                allowed_sources.append(src["tool"])
    sources = plan.get("sources")
    if not isinstance(sources, list) or len(sources) < 1:
        errors.append("sources must be non-empty array")
    else:
        for s in sources:
            if not isinstance(s, str) or s not in allowed_sources:
                errors.append("source is not a successful dataset tool: %s" % s)

    _scan_forbidden(plan, errors)
    # 单一最大错误列表，供 AI 修复重试
    valid = not errors
    pg = None
    if valid:
        pg = plan_fingerprint(plan)
    return {"valid": valid, "errors": errors[:30], "planFingerprint": pg}


def fallback_report_plan(dataset: dict, profile: dict, reason: str) -> dict:
    """确定性安全降级：基础明细表格（纯字段引用）+ 原因；不复用旧方案、不造数。"""
    data_ref = dataset.get("dataRef") or {}
    allowed_sources = []
    for src in dataset.get("sources") or []:
        if isinstance(src, dict) and src.get("status") == "SUCCESS" and isinstance(src.get("tool"), str):
            if src["tool"] not in allowed_sources:
                allowed_sources.append(src["tool"])
    if not allowed_sources and isinstance(dataset.get("source"), dict) and dataset["source"].get("tool"):
        allowed_sources.append(dataset["source"]["tool"])
    columns = []
    # 优先展示维度/标识/时间字段，再补数值字段；最多 12 列，全部是原始行字段（不做聚合）。
    order = list(profile.get("dimensions") or []) + list(profile.get("temporalFields") or []) + list(profile.get("measures") or [])
    seen = set()
    picked = []
    for path in order:
        if path not in seen:
            seen.add(path); picked.append(path)
    for f in profile.get("fields") or []:
        if f.get("path") not in seen:
            seen.add(f.get("path")); picked.append(f.get("path"))
    for path in picked[:12]:
        f = next((x for x in (profile.get("fields") or []) if x.get("path") == path), {})
        dtype = f.get("dataType") or "string"
        fmt = {"type": "text"}
        if dtype == "integer":
            fmt = {"type": "integer"}
        elif dtype == "number":
            fmt = {"type": "number", "decimals": 2}
        elif dtype in ("date", "datetime", "time"):
            fmt = {"type": "datetime" if dtype == "datetime" else dtype}
        elif dtype == "boolean":
            fmt = {"type": "text"}
        columns.append({
            "columnId": "c%d" % (len(columns) + 1), "label": f.get("label") or path,
            "kind": "dimension", "field": path, "format": fmt,
            "align": "right" if dtype in ("integer", "number") else "left", "sortable": True,
        })
    sort = []
    if columns:
        sort = [{"key": columns[0]["columnId"], "direction": "asc", "nulls": "last"}]
    title = "基础明细表格（降级）"
    return {
        "schemaVersion": REPORT_PLAN_VERSION,
        "kind": "report",
        "title": title,
        "dataRef": data_ref,
        "form": "detail_table",
        "columns": columns,
        "measures": [],
        "groups": [],
        "sort": sort,
        "pagination": {"pageSize": 20, "mode": "client"},
        "filters": [],
        "totals": {"show": False},
        "dataAsOf": None,
        "sources": allowed_sources[:1],
        "notes": ["呈现方案校验未通过，已安全降级为基础明细表格；原因：" + reason[:300]],
    }


def build_plan_result(dataset: dict, profile: dict, plan: dict | None, validation_errors: list | None,
                      generation: dict) -> dict:
    """组装 T54 AdaptiveResult v1.1 响应；本函数不落库，由 Java 侧持久化。"""
    status = dataset.get("status") or "TOOL_MISSING"
    reason = None
    presentation = None
    gen = dict(generation or {})
    if status != "OK":
        # 数据集四态直接透传；不规划、不复用旧结果。
        gen.setdefault("stage", "DATASET_CAPTURED")
        gen["planFingerprint"] = None
        gen["planner"] = None
        gen["promptVersion"] = None
        gen["modelId"] = gen.get("modelId")
        reason = "数据集状态为 %s，未生成呈现方案" % status
    elif plan is not None and not validation_errors:
        presentation = plan
        gen["stage"] = gen.get("stage") or "VALIDATED"
        gen["planFingerprint"] = plan_fingerprint(plan)
    else:
        err_text = "; ".join(validation_errors or ["unknown"])
        presentation = fallback_report_plan(dataset, profile, err_text)
        gen["stage"] = "DEGRADED"
        gen["planFingerprint"] = plan_fingerprint(presentation)
        status = "INVALID_PLAN"
        reason = "AI 呈现方案校验失败，已降级为基础明细表格：" + err_text[:500]
    result = {
        "schemaVersion": "1.1",
        "kind": "report",
        "status": status,
        "dataRef": dataset.get("dataRef"),
        "dataset": dataset,
        "presentation": presentation,
        "generation": {
            "configVersion": "1.0",
            "stage": gen.get("stage"),
            "validationMode": gen.get("validationMode") or dataset.get("validationMode") or "DISABLED",
            "planner": gen.get("planner"),
            "modelId": gen.get("modelId"),
            "promptVersion": gen.get("promptVersion"),
            "attempt": int(gen.get("attempt") or 0),
            "generatedAt": gen.get("generatedAt"),
            "planFingerprint": gen.get("planFingerprint"),
        },
    }
    if reason is not None:
        result["reason"] = reason
    return result
