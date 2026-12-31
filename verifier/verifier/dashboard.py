# -*- coding: utf-8 -*-
"""starPivot T57 · DashboardPresentation v1.0 确定性校验、安全降级与指纹。

只做纯引用、数据形态匹配与栅格布局校验：不调用模型、不访问数据库、不改写业务值。
planFingerprint = SHA-256(canonicalJson(presentation))；与 datasetFingerprint 独立。
T58 才做全量确定性渲染与数值重算；本模块只校验“方案可以引用什么/布局是否合法”。
"""
from __future__ import annotations

import hashlib
import re
from typing import Any

from .dataset import canonical_json
from .plan import (EXTERNAL_RE, FORBIDDEN_KEYS, NUMERIC_OPS, OPS, OPERATORS, _scan_forbidden)

__all__ = ["DASHBOARD_PLAN_VERSION", "validate_dashboard_plan", "dashboard_plan_fingerprint",
           "fallback_dashboard_plan", "build_dashboard_plan_result"]

DASHBOARD_PLAN_VERSION = "1.0"
CARD_TYPES = ("bar", "line", "pie", "scatter", "kpi", "table")
ENCODING_KEYS = ("x", "y", "category", "value", "size", "color", "seriesBy", "columns")
OPTION_KEYS = ("stack", "horizontal", "showLegend", "showLabels")
PIE_MAX_CATEGORIES = 10

_DASHBOARD_KEYS = {"schemaVersion", "kind", "title", "subtitle", "dataRef", "grid", "cards",
                   "measures", "globalFilters", "dataAsOf", "sources", "notes"}
_DATA_REF_KEYS = {"turnId", "datasetFingerprint", "validatedAt"}
_GRID_KEYS = {"columns", "rowHeight", "gap"}
_CARD_KEYS = {"cardId", "type", "title", "layout", "encoding", "sort", "options", "note", "fallback"}
_LAYOUT_KEYS = {"x", "y", "w", "h"}
_SORT_KEYS = {"by", "direction"}
_FALLBACK_KEYS = {"type", "reason"}
_MEASURE_KEYS = {"measureId", "label", "op", "field", "unit", "decimals", "nullPolicy"}
_FILTER_KEYS = {"field", "operator", "value", "display"}
_VALUE_REF_KEYS = {"field", "measureId"}


def _is_nonempty_str(value: Any) -> bool:
    return isinstance(value, str) and len(value.strip()) > 0


def _is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def dashboard_plan_fingerprint(plan: dict) -> str:
    return hashlib.sha256(canonical_json(plan).encode("utf-8")).hexdigest()


def _allowed_sources(dataset: dict) -> list[str]:
    allowed: list[str] = []
    for src in dataset.get("sources") or []:
        if isinstance(src, dict) and src.get("status") == "SUCCESS" and isinstance(src.get("tool"), str):
            if src["tool"] not in allowed:
                allowed.append(src["tool"])
    if not allowed and isinstance(dataset.get("source"), dict) and dataset["source"].get("tool"):
        allowed.append(dataset["source"]["tool"])
    return allowed


def _overlap(a: dict, b: dict) -> bool:
    return (a["x"] < b["x"] + b["w"] and b["x"] < a["x"] + a["w"]
            and a["y"] < b["y"] + b["h"] and b["y"] < a["y"] + a["h"])


def validate_dashboard_plan(plan: Any, dataset: dict, profile: dict) -> dict:
    """校验 DashboardPresentation v1.0；返回 {valid, errors, planFingerprint}。

    除 JSON Schema 的字段/类型约束外，重点校验：纯引用（不得出现业务数值/行）、
    dataRef 同源、图表类型与 profile 字段语义匹配（line x 必须 temporal；pie 必须低基数+非负度量；
    scatter 必须数值轴）、12 列栅格不越界不重叠、每个声明的度量至少被一张卡片使用。
    """
    errors: list[str] = []
    if not isinstance(plan, dict):
        return {"valid": False, "errors": ["plan is not a JSON object"], "planFingerprint": None}
    if not isinstance(dataset, dict) or not isinstance(profile, dict):
        return {"valid": False, "errors": ["dataset/profile must be objects"], "planFingerprint": None}

    for key in plan:
        if key not in _DASHBOARD_KEYS:
            errors.append("unknown top-level key: %s" % key)
    for key in ("schemaVersion", "kind", "title", "dataRef", "grid", "cards", "measures",
                "globalFilters", "dataAsOf", "sources"):
        if key not in plan:
            errors.append("missing required key: %s" % key)

    if plan.get("schemaVersion") != DASHBOARD_PLAN_VERSION:
        errors.append("schemaVersion must be %s" % DASHBOARD_PLAN_VERSION)
    if plan.get("kind") != "dashboard":
        errors.append("kind must be dashboard")
    if not _is_nonempty_str(plan.get("title")):
        errors.append("title must be non-empty string")
    if "subtitle" in plan and not isinstance(plan.get("subtitle"), str):
        errors.append("subtitle must be string")

    data_ref = plan.get("dataRef")
    if not isinstance(data_ref, dict) or set(data_ref.keys()) - _DATA_REF_KEYS:
        errors.append("dataRef invalid")
    else:
        if not _is_nonempty_str(data_ref.get("turnId")) or not isinstance(data_ref.get("datasetFingerprint"), str):
            errors.append("dataRef missing turnId/datasetFingerprint")
        if data_ref != dataset.get("dataRef") or data_ref != profile.get("dataRef"):
            errors.append("dataRef mismatch with validated dataset/profile")

    # grid（12 列栅格；rowHeight 40..240；gap 0..40）
    grid = plan.get("grid")
    if not isinstance(grid, dict) or set(grid.keys()) != _GRID_KEYS:
        errors.append("grid invalid (must be exactly columns/rowHeight/gap)")
    else:
        if grid.get("columns") != 12:
            errors.append("grid.columns must be 12")
        if not _is_number(grid.get("rowHeight")) or not (40 <= grid.get("rowHeight") <= 240):
            errors.append("grid.rowHeight invalid")
        if not _is_number(grid.get("gap")) or not (0 <= grid.get("gap") <= 40):
            errors.append("grid.gap invalid")

    fields = {f.get("path"): f for f in (profile.get("fields") or []) if isinstance(f, dict)}
    dimensions = set(profile.get("dimensions") or [])
    measures_profile = set(profile.get("measures") or [])
    temporal = set(profile.get("temporalFields") or [])
    numeric_by_field = {}
    for d in (profile.get("distribution") or {}).get("numeric") or []:
        if isinstance(d, dict) and isinstance(d.get("field"), str):
            numeric_by_field[d["field"]] = d

    # measures（与 ReportPresentation 同一口径）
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

    def field_is_measure(path: str) -> bool:
        return path in measures_profile

    def check_ref(ref: Any, ctx: str) -> tuple | None:
        """校验 valueRef：必须是 {field} 或 {measureId} 之一（不能同时/都不能）。"""
        if not isinstance(ref, dict):
            errors.append(ctx + " must be a value reference object"); return None
        keys = set(ref.keys())
        if keys - _VALUE_REF_KEYS:
            errors.append(ctx + " has unknown key(s): %s" % sorted(keys - _VALUE_REF_KEYS))
        has_field = "field" in ref
        has_mid = "measureId" in ref
        if has_field == has_mid:
            errors.append(ctx + " must carry exactly one of field/measureId"); return None
        if has_field:
            f = ref.get("field")
            if not isinstance(f, str) or f not in fields:
                errors.append(ctx + " field missing from profile: %s" % f); return None
            return ("field", f)
        mid = ref.get("measureId")
        if not isinstance(mid, str) or mid not in measure_defs:
            errors.append(ctx + " measureId missing from measures: %s" % mid); return None
        return ("measure", mid)

    def is_measure_ref(ref: tuple | None) -> bool:
        if not ref:
            return False
        kind, val = ref
        if kind == "measure":
            return val in measure_defs
        return field_is_measure(val)

    def is_dimension_ref(ref: tuple | None, allow_temporal: bool = False) -> bool:
        if not ref or ref[0] != "field":
            return False
        f = ref[1]
        return f in dimensions or (allow_temporal and f in temporal)

    def is_numeric_ref(ref: tuple | None) -> bool:
        if not ref:
            return False
        kind, val = ref
        if kind == "measure":
            m = measure_defs.get(val) or {}
            op = m.get("op")
            return op in ("sum", "avg", "min", "max", "count_rows", "count_non_null", "count_distinct")
        f = fields.get(val) or {}
        return f.get("dataType") in ("integer", "number")

    def measure_non_negative(ref: tuple | None) -> bool:
        """pie.value 必须为非负度量：计数类恒非负；数值聚合看 profile.distribution.numeric 的 min。"""
        if not is_measure_ref(ref):
            return False
        kind, val = ref
        if kind == "measure":
            m = measure_defs.get(val) or {}
            op = m.get("op")
            if op in ("count_rows", "count_non_null", "count_distinct"):
                return True
            fld = m.get("field")
        else:
            fld = val
        dist = numeric_by_field.get(fld)
        if not dist or dist.get("min") is None:
            return False
        return dist["min"] >= 0

    # cards
    cards = plan.get("cards")
    if not isinstance(cards, list) or not (1 <= len(cards) <= 24):
        errors.append("cards must be array of 1..24")
        cards = []
    card_ids: dict[str, dict] = {}
    referenced_measures: set[str] = set()
    valid_layouts: list[tuple[str, dict]] = []
    for idx, card in enumerate(cards):
        if not isinstance(card, dict):
            errors.append("card[%d] must be object" % idx); continue
        cid = card.get("cardId")
        label = cid if isinstance(cid, str) else ("card[%d]" % idx)
        for k in card:
            if k not in _CARD_KEYS:
                errors.append("card %s has unknown key: %s" % (label, k))
        if not isinstance(cid, str) or not re.match(r"^k[0-9A-Za-z_]+$", cid):
            errors.append("card[%d] invalid cardId: %s" % (idx, cid))
        elif cid in card_ids:
            errors.append("duplicate cardId: %s" % cid)
        else:
            card_ids[cid] = card
        ctype = card.get("type")
        if ctype not in CARD_TYPES:
            errors.append("card %s type invalid: %s" % (label, ctype))
        if not _is_nonempty_str(card.get("title")):
            errors.append("card %s title must be non-empty string" % label)

        # layout：每卡在 12 列栅格内，不得越界；稍后做矩形互不重叠检查
        layout = card.get("layout")
        layout_ok = False
        if not isinstance(layout, dict) or set(layout.keys()) != _LAYOUT_KEYS:
            errors.append("card %s layout invalid" % label)
        else:
            vals = [layout.get(k) for k in ("x", "y", "w", "h")]
            if not all(_is_int(v) for v in vals):
                errors.append("card %s layout values must be integers" % label)
            else:
                x, y, w, h = vals
                if not (0 <= x <= 11):
                    errors.append("card %s layout.x out of range" % label)
                elif not (1 <= w <= 12) or x + w > 12:
                    errors.append("card %s layout x+w exceeds 12 columns" % label)
                elif not (0 <= y <= 1000) or not (1 <= h <= 20):
                    errors.append("card %s layout.y/h out of range" % label)
                else:
                    layout_ok = True
        if layout_ok:
            valid_layouts.append((label, layout))

        # encoding
        enc = card.get("encoding")
        if not isinstance(enc, dict):
            errors.append("card %s encoding must be object" % label); continue
        for k in enc:
            if k not in ENCODING_KEYS:
                errors.append("card %s encoding has unknown key: %s" % (label, k))
        refs: dict[str, tuple | None] = {}
        for key in ("x", "y", "category", "value", "size", "color", "seriesBy"):
            if key in enc:
                r = check_ref(enc.get(key), "card %s encoding.%s" % (label, key))
                refs[key] = r
                if r and r[0] == "measure":
                    referenced_measures.add(r[1])
        columns = enc.get("columns")
        columns_ok = False
        if "columns" in enc:
            if not isinstance(columns, list) or not (1 <= len(columns) <= 40) or not all(isinstance(c, str) for c in columns):
                errors.append("card %s encoding.columns must be 1..40 field path strings" % label)
            else:
                missing_cols = [c for c in columns if c not in fields]
                if missing_cols:
                    errors.append("card %s encoding.columns references unknown fields: %s" % (label, missing_cols[:3]))
                if len(set(columns)) != len(columns):
                    errors.append("card %s encoding.columns has duplicates" % label)
                if not missing_cols and len(set(columns)) == len(columns):
                    columns_ok = True

        required = {"bar": ("x", "y"), "line": ("x", "y"), "pie": ("category", "value"),
                    "scatter": ("x", "y"), "kpi": ("value",), "table": ("columns",)}.get(ctype)
        if required:
            for need in required:
                if need not in enc:
                    errors.append("card %s type %s requires encoding.%s" % (label, ctype, need))

        # 各类型的语义 / 纯引用约束（不套固定模板，只按数据形态匹配）
        if ctype == "table":
            extra = [k for k in enc if k != "columns"]
            if extra:
                errors.append("card %s table encoding only allows columns; got %s" % (label, extra))
            if not columns_ok:
                errors.append("card %s table requires valid columns" % label)
        else:
            if "columns" in enc:
                errors.append("card %s encoding.columns is only allowed for table cards" % label)
        if ctype == "bar":
            if "x" in enc and not is_dimension_ref(refs.get("x"), allow_temporal=True):
                errors.append("card %s bar x must reference a dimension/temporal field" % label)
            if "y" in enc and not is_measure_ref(refs.get("y")):
                errors.append("card %s bar y must reference a measure" % label)
            if "seriesBy" in enc and not is_dimension_ref(refs.get("seriesBy")):
                errors.append("card %s bar seriesBy must reference a dimension field" % label)
            for k in ("category", "value", "size", "color"):
                if k in enc:
                    errors.append("card %s bar encoding.%s is not part of bar contract" % (label, k))
        elif ctype == "line":
            if "x" in enc:
                xr = refs.get("x")
                if not (xr and xr[0] == "field" and xr[1] in temporal):
                    errors.append("card %s line x must reference a profile.temporalFields field" % label)
            if "y" in enc and not is_measure_ref(refs.get("y")):
                errors.append("card %s line y must reference a measure" % label)
            if "seriesBy" in enc and not is_dimension_ref(refs.get("seriesBy")):
                errors.append("card %s line seriesBy must reference a dimension field" % label)
            for k in ("category", "value", "size", "color"):
                if k in enc:
                    errors.append("card %s line encoding.%s is not part of line contract" % (label, k))
        elif ctype == "pie":
            cr = refs.get("category")
            if "category" in enc:
                if not is_dimension_ref(cr) or (cr and cr[0] != "field"):
                    errors.append("card %s pie category must reference a dimension field" % label)
                else:
                    cinfo = fields.get(cr[1]) or {}
                    dc = cinfo.get("distinctCount")
                    if not isinstance(dc, int) or dc > PIE_MAX_CATEGORIES:
                        errors.append("card %s pie category is not low-cardinality (distinctCount<=%d): %s" % (label, PIE_MAX_CATEGORIES, dc))
            if "value" in enc and not measure_non_negative(refs.get("value")):
                errors.append("card %s pie value must be a non-negative measure provable from profile" % label)
            for k in ("y", "x", "size", "color", "seriesBy"):
                if k in enc:
                    errors.append("card %s pie encoding.%s is not part of pie contract" % (label, k))
        elif ctype == "scatter":
            for k in ("x", "y"):
                if k in enc and not is_numeric_ref(refs.get(k)):
                    errors.append("card %s scatter %s must reference a numeric measure/field" % (label, k))
            if "size" in enc and not is_numeric_ref(refs.get("size")):
                errors.append("card %s scatter size must reference a numeric measure/field" % label)
            for k in ("color", "seriesBy"):
                if k in enc and not is_dimension_ref(refs.get(k)):
                    errors.append("card %s scatter %s must reference a dimension field" % (label, k))
            for k in ("category", "value"):
                if k in enc:
                    errors.append("card %s scatter encoding.%s is not part of scatter contract" % (label, k))
        elif ctype == "kpi":
            if "value" in enc and not is_measure_ref(refs.get("value")):
                errors.append("card %s kpi value must reference a measure" % label)
            for k in ("x", "y", "category", "size", "color", "seriesBy"):
                if k in enc:
                    errors.append("card %s kpi encoding.%s is not part of kpi contract" % (label, k))

        # sort：by 必须是方案可引用的字段路径或已定义 measureId
        if "sort" in card:
            sort = card.get("sort")
            if not isinstance(sort, dict) or set(sort.keys()) != _SORT_KEYS:
                errors.append("card %s sort invalid" % label)
            else:
                if sort.get("by") not in fields and sort.get("by") not in measure_defs:
                    errors.append("card %s sort.by references no field/measureId: %s" % (label, sort.get("by")))
                if sort.get("direction") not in ("asc", "desc"):
                    errors.append("card %s sort.direction invalid" % label)
        # options：仅四个布尔开关
        if "options" in card:
            opts = card.get("options")
            if not isinstance(opts, dict):
                errors.append("card %s options must be object" % label)
            else:
                for k, v in opts.items():
                    if k not in OPTION_KEYS:
                        errors.append("card %s options has unknown key: %s" % (label, k))
                    elif not isinstance(v, bool):
                        errors.append("card %s options.%s must be boolean" % (label, k))
        # fallback
        if "fallback" in card:
            fb = card.get("fallback")
            if not isinstance(fb, dict) or set(fb.keys()) != _FALLBACK_KEYS:
                errors.append("card %s fallback invalid" % label)
            else:
                if fb.get("type") not in ("table", "kpi"):
                    errors.append("card %s fallback.type invalid" % label)
                if not _is_nonempty_str(fb.get("reason")):
                    errors.append("card %s fallback.reason must be non-empty string" % label)
        if "note" in card and not isinstance(card.get("note"), str):
            errors.append("card %s note must be string" % label)

    # 矩形互不重叠（逐对检查；错误信息指出两张卡）
    for i in range(len(valid_layouts)):
        for j in range(i + 1, len(valid_layouts)):
            la, lb = valid_layouts[i], valid_layouts[j]
            if _overlap(la[1], lb[1]):
                errors.append("cards overlap in grid: %s vs %s" % (la[0], lb[0]))

    # 每个声明的 measure 必须至少被一张卡片引用（不产生无口径的隐藏度量）
    for mid in measure_defs:
        if mid not in referenced_measures:
            errors.append("measure %s is not referenced by any card encoding" % mid)

    # globalFilters（只允许已校验字段；值必须为标量或标量数组）
    filters = plan.get("globalFilters")
    if not isinstance(filters, list):
        errors.append("globalFilters must be array"); filters = []
    for flt in filters:
        if not isinstance(flt, dict) or set(flt.keys()) - _FILTER_KEYS:
            errors.append("globalFilter item invalid"); continue
        for key in ("field", "operator", "display"):
            if key not in flt:
                errors.append("globalFilter missing %s" % key)
        if flt.get("field") not in fields:
            errors.append("globalFilter field missing from profile: %s" % flt.get("field"))
        if flt.get("operator") not in OPERATORS:
            errors.append("globalFilter operator invalid: %s" % flt.get("operator"))
        if not _is_nonempty_str(flt.get("display")):
            errors.append("globalFilter display invalid")
        if "value" in flt:
            val = flt.get("value")
            if isinstance(val, dict):
                errors.append("globalFilter value must not be object")
            elif isinstance(val, list):
                if not all(isinstance(x, (str, int, float, bool)) or x is None for x in val):
                    errors.append("globalFilter value array must contain scalars only")
            elif not (isinstance(val, (str, int, float, bool)) or val is None):
                errors.append("globalFilter value invalid")

    if plan.get("dataAsOf") is not None:
        errors.append("dataAsOf must be null: dataset has no retrieval-as-of metadata")
    if "notes" in plan:
        notes = plan.get("notes")
        if not isinstance(notes, list) or not all(isinstance(x, str) for x in notes):
            errors.append("notes must be array of strings")

    allowed_sources = _allowed_sources(dataset)
    sources = plan.get("sources")
    if not isinstance(sources, list) or len(sources) < 1:
        errors.append("sources must be non-empty array")
    else:
        for s in sources:
            if not isinstance(s, str) or s not in allowed_sources:
                errors.append("source is not a successful dataset tool: %s" % s)

    _scan_forbidden(plan, errors)
    valid = not errors
    pg = dashboard_plan_fingerprint(plan) if valid else None
    return {"valid": valid, "errors": errors[:40], "planFingerprint": pg}


def fallback_dashboard_plan(dataset: dict, profile: dict, reason: str) -> dict:
    """确定性安全降级：单张基础明细表格卡片（纯字段引用）+ 原因；不造数、不复用旧方案。"""
    data_ref = dataset.get("dataRef") or {}
    allowed = _allowed_sources(dataset)
    prof = profile or {}
    order = (list(prof.get("dimensions") or []) + list(prof.get("temporalFields") or [])
             + list(prof.get("measures") or []))
    seen = set()
    picked: list[str] = []
    for path in order:
        if path not in seen:
            seen.add(path); picked.append(path)
    for f in prof.get("fields") or []:
        path = f.get("path") if isinstance(f, dict) else None
        if path and path not in seen:
            seen.add(path); picked.append(path)
    columns = picked[:12]
    clean_reason = EXTERNAL_RE.sub("[已过滤]", str(reason or "unknown"))[:300]
    return {
        "schemaVersion": DASHBOARD_PLAN_VERSION,
        "kind": "dashboard",
        "title": "基础明细表格（看板降级）",
        "dataRef": data_ref,
        "grid": {"columns": 12, "rowHeight": 72, "gap": 12},
        "cards": [{
            "cardId": "k1_fallback",
            "type": "table",
            "title": "基础明细表格（降级）",
            "layout": {"x": 0, "y": 0, "w": 12, "h": 4},
            "encoding": {"columns": columns},
            "fallback": {"type": "table", "reason": "看板方案校验未通过，安全降级为基础明细表格"},
            "note": "未渲染空图或推测图形；缺失值显示未知，不补 0。",
        }],
        "measures": [],
        "globalFilters": [],
        "dataAsOf": None,
        "sources": allowed[:1],
        "notes": ["呈现方案校验未通过，已安全降级为基础明细表格；原因：" + clean_reason],
    }


def build_dashboard_plan_result(dataset: dict, profile: dict | None, plan: dict | None,
                               validation_errors: list | None, generation: dict | None) -> dict:
    """组装 T57 AdaptiveResult v1.1（kind=chart）；本函数不落库，由 Java 侧持久化。"""
    status = dataset.get("status") or "TOOL_MISSING"
    reason = None
    presentation = None
    gen = dict(generation or {})
    if status != "OK":
        gen.setdefault("stage", "DATASET_CAPTURED")
        gen["planFingerprint"] = None
        gen["planner"] = None
        gen["promptVersion"] = None
        reason = "数据集状态为 %s，未生成看板呈现方案" % status
    elif plan is not None and not validation_errors:
        presentation = plan
        gen["stage"] = gen.get("stage") or "VALIDATED"
        gen["planFingerprint"] = dashboard_plan_fingerprint(plan)
    else:
        err_text = "; ".join(validation_errors or ["unknown"])
        presentation = fallback_dashboard_plan(dataset, profile or {}, err_text)
        gen["stage"] = "DEGRADED"
        gen["planFingerprint"] = dashboard_plan_fingerprint(presentation)
        status = "INVALID_PLAN"
        reason = "AI 看板呈现方案校验失败，已降级为基础明细表格：" + err_text[:500]
    result = {
        "schemaVersion": "1.1",
        "kind": "chart",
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
