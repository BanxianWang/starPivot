# -*- coding: utf-8 -*-
"""starPivot Verifier · 来源字段候选匹配（T23）。

输入：extract_mentions() 的 mention 列表 + SourceIndex（工具返回摊平）+ ReferenceIndex（S3 检索片段）。
输出：为每个 claim 级 mention 附上按分值排序的来源字段候选（top_k）。

候选类型（match）：
  exact_value      工具返回某个数值叶子等于该数值
  ratio_percent    0..1 的比值叶子 ×100 等于该百分比（如 completionRatio=1 → 100%）
  text_value       长文本字段（basis / detail / warning）里出现同值数字
  length           数组长度（如 components#length=5 → 「5 个子件」）
  group_count      数组按某字段分组后的计数（如 rows[recordType=PROCESS_DEFECT].count=4）
  sum              同一数值字段在数组内的合计
  reference_value  S3 本次注入的检索片段里出现同值数字
  string_equal     字符串叶子恰好等于该单据号/编码
  string_token     长文本叶子或严格等值叶子中出现该单据号/编码
  date/datetime/time_*  时间字面量与来源字段相等 / 前缀匹配
  reference_text   单据号/编码出现在检索片段
  reference_temporal 时间字面量出现在检索片段

本模块只给候选、不给最终「通过/不通过」，也不触发重生成或降级 —— 那是 T24 的事。
"""
from __future__ import annotations

import math
import re
from collections import defaultdict
from datetime import datetime
from typing import Any, Optional

from .extractor import Mention

__all__ = ["attach_candidates", "TOP_K"]

TOP_K = 5

GENERIC_KEYS = {"value", "unit", "source", "basis", "missing", "code", "field", "detail",
                "action", "note", "status", "message", "key", "type", "count", "name",
                "text", "data", "items", "results", "error", "label"}

# 中文概念 → 候选路径里可能出现的英文字段词（小写子串）。只用于排序，不做判真。
CONCEPT_TERMS = {
    "缺料": ("shortage",),
    "需求": ("required",),
    "可用": ("available",),
    "冻结": ("frozen",),
    "在检": ("ininspection", "ininspectionqty"),
    "计划": ("planquantity", "planqty"),
    "损耗": ("scraprate",),
    "用量": ("qtyper",),
    "完成比例": ("completionratio",),
    "累计报工": ("reportedquantity", "reportquantity"),
    "报工": ("reportquantity", "reportedquantity", "reportrows", "workreport"),
    "良品": ("goodquantity",),
    "不良": ("defect", "mesqty", "qmsqty", "defectquantity"),
    "入库": ("inqty",),
    "出库": ("outqty",),
    "批次": ("batchno",),
    "工序": ("stepno", "currentstepno", "steps", "operationcode"),
    "检验": ("inspection", "judgment"),
    "处置": ("disposition",),
    "标准工时": ("standardtime",),
    "工单": ("workorderno",),
    "物料": ("materialcode", "material"),
    "库存": ("stock",),
    "子件": ("components", "componentcode"),
    "冲突": ("conflict",),
    "告警": ("warning",),
    "来源调用": ("sourcecalls", "internalcalls"),
}


def _nk(v: float) -> float:
    return round(float(v), 10)


def _isclose(a: float, b: float) -> bool:
    return math.isclose(float(a), float(b), rel_tol=1e-9, abs_tol=1e-12)


def _concept_hits(ctx: str, cand_text: str) -> list:
    ctx_l = ctx.lower()
    txt = cand_text.lower()
    hits = []
    for zh, terms in CONCEPT_TERMS.items():
        if zh in ctx_l and any(t in txt for t in terms):
            hits.append(zh)
    return hits


def _ctx_ascii_words(ctx: str) -> set:
    return {w.lower().replace("_", "") for w in re.findall(r"[A-Za-z_][A-Za-z0-9_]*", ctx or "")}


def _field_hint(ctx_words: set, key: str, parent_key: str) -> list:
    out = []
    for k in (key, parent_key):
        if k and k.lower() not in GENERIC_KEYS and len(k) >= 3 and k.lower().replace("_", "") in ctx_words:
            out.append(k)
    return out


def _leaf_text(leaf) -> str:
    return (leaf.template + " " + leaf.parent_key + " " + leaf.key).lower()


def _derived_text(entry) -> str:
    return (entry.path + " " + (entry.label or "")).lower()


def _tokens_intersect(mtokens, ltokens) -> list:
    return sorted(set(mtokens) & set(ltokens))


def _score_context(m: Mention, tokens, cand_text: str) -> tuple:
    """实体 + 概念 + 字段名提示的公共加分。"""
    score = 0.0
    reasons = []
    inter = _tokens_intersect(m.entity_tokens, tokens)
    if inter:
        score += 22.0 + min(12.0, 2.0 * (len(inter) - 1))
        reasons.append("实体匹配:" + ",".join(inter)[:70])
    hits = _concept_hits(m.context, cand_text)
    if hits:
        score += min(40.0, 20.0 * len(hits))
        reasons.append("概念:" + "/".join(hits[:4]))
    return score, reasons


# ---------------------------------------------------------------------------
# 匹配主入口
# ---------------------------------------------------------------------------

def attach_candidates(mentions: list, index, refs=None, top_k: int = TOP_K) -> dict:
    """就地给 mentions 填 candidates / candidate_total / candidate_status；返回统计。"""
    # ---- 建倒排（一次） ----
    by_val = defaultdict(list)
    for leaf in index.numeric_leaves:
        by_val[_nk(leaf.value)].append(leaf)
    ratio_by_val = defaultdict(list)
    for leaf in index.numeric_leaves:
        v = float(leaf.value)
        if 0.0 <= v <= 1.0:
            ratio_by_val[_nk(v * 100.0)].append(leaf)
    derived_by_val = defaultdict(list)
    for d in index.derived:
        derived_by_val[_nk(d.value)].append(d)
    str_exact = defaultdict(list)
    for leaf in index.string_leaves:
        if isinstance(leaf.value, str):
            str_exact[leaf.value].append(leaf)
    # 字符串里嵌的日期/时间：从 index.temporal 找（已含纯字符串叶子与文本叶子）
    temporal = index.temporal or []

    def finish(m: Mention, hits: list, top_k=top_k):
        # 去重：同 kind/tool/path/document/value 只留分最高
        best = {}
        for c in hits:
            key = (c["kind"], c.get("tool"), c.get("path"), c.get("document"), str(c.get("value")),
                   c.get("match"))
            if key not in best or c["score"] > best[key]["score"]:
                best[key] = c
        arr = sorted(best.values(), key=lambda c: (-c["score"], c.get("path") or "", c.get("document") or ""))
        m.candidate_total = len(arr)
        m.candidates = arr[:top_k]
        m.candidate_status = "covered" if arr else "unresolved"
        return arr

    for m in mentions:
        # 非 claim：结构序号 / 路径索引 / 取数时间元信息 / 项目任务编号 → 不要求候选
        if m.role in ("structural", "path", "metadata") or m.code_type == "task":
            m.candidates = []
            m.candidate_total = 0
            m.candidate_status = "not_required"
            continue

        hits = []
        ctx_words = _ctx_ascii_words(m.context)
        ctx_l = m.context.lower()

        if m.kind in ("number", "percent"):
            v = float(m.value)
            # 1) 工具返回的数值叶子：直接等值
            for leaf in by_val.get(_nk(v), []):
                score = 60.0
                reasons = ["值相等"]
                if m.kind == "percent":
                    # 百分比提及：命中带 % 单位或名字带 rate/ratio 的叶子才更像同口径
                    if leaf.unit == "%" or leaf.key.lower().endswith(("rate", "ratio")):
                        score += 15
                        reasons.append("百分比字段")
                    else:
                        score -= 20
                if m.unit_kind in ("measure", "percent") and leaf.unit:
                    if leaf.unit.upper() == m.unit.upper():
                        score += 20
                        reasons.append("单位一致 " + leaf.unit)
                    else:
                        score -= 30
                        reasons.append("单位不一致(" + leaf.unit + ")")
                extra, r2 = _score_context(m, leaf.tokens, _leaf_text(leaf))
                score += extra
                reasons += r2
                fh = _field_hint(ctx_words, leaf.key, leaf.parent_key)
                if fh:
                    score += 24
                    reasons.append("字段名:" + "/".join(fh))
                hits.append({"kind": "tool", "tool": leaf.tool, "path": leaf.path, "value": leaf.value,
                             "unit": leaf.unit, "match": "exact_value",
                             "score": round(score, 1), "reasons": reasons})

            # 2) 长文本字段（basis/detail/warning）里出现的同值数字
            for te in index.text_nums.get(_nk(v), []):
                leaf = te.leaf
                score = 30.0
                reasons = ["长文本字段内同值数字"]
                if m.unit_kind in ("measure", "percent") and te.unit:
                    if te.unit.upper() == m.unit.upper():
                        score += 10
                        reasons.append("单位一致")
                    else:
                        score -= 15
                extra, r2 = _score_context(m, leaf.tokens, _leaf_text(leaf))
                score += extra
                reasons += r2
                fh = _field_hint(ctx_words, leaf.key, leaf.parent_key)
                if fh:
                    score += 18
                    reasons.append("字段名:" + "/".join(fh))
                hits.append({"kind": "tool", "tool": leaf.tool, "path": leaf.path, "value": leaf.value,
                             "unit": te.unit, "match": "text_value",
                             "score": round(score, 1), "reasons": reasons})

            # 3) 派生候选：数组长度 / 分组计数 / 求和
            for de in derived_by_val.get(_nk(v), []):
                score = 45.0
                reasons = [{"length": "数组长度", "group_count": "分组计数", "sum": "同字段求和"}.get(de.kind, de.kind)]
                if m.unit_kind == "count" and de.kind in ("length", "group_count"):
                    score += 25
                    reasons.append("量词与数组/分组计数相符")
                if m.unit_kind == "measure" and de.unit and m.unit and de.unit.upper() == m.unit.upper():
                    score += 15
                    reasons.append("单位一致")
                extra, r2 = _score_context(m, de.tokens, _derived_text(de))
                score += extra
                reasons += r2
                # path 里的字段名/值提示（如 context 里有 recordType / PROCESS_DEFECT）
                for w in re.findall(r"[A-Za-z_][A-Za-z0-9_]{2,}", m.context):
                    if w.lower() in _derived_text(de) and w.lower() not in ("count", "sum"):
                        score += 8
                        reasons.append("路径词:" + w)
                        break
                hits.append({"kind": "derived", "tool": de.tool, "path": de.path, "value": de.value,
                             "unit": de.unit, "match": de.kind,
                             "score": round(score, 1), "reasons": reasons})

            # 4) 百分比：0..1 的比值字段 ×100
            if m.kind == "percent":
                for leaf in ratio_by_val.get(_nk(v), []):
                    if leaf.value in (0, 0.0, 1, 1.0) and _nk(v) not in (0.0, 100.0):
                        pass
                    score = 55.0
                    reasons = ["比例折算: %s→%s%%" % (leaf.value, m.raw)]
                    extra, r2 = _score_context(m, leaf.tokens, _leaf_text(leaf))
                    score += extra
                    reasons += r2
                    fh = _field_hint(ctx_words, leaf.key, leaf.parent_key)
                    if fh:
                        score += 24
                        reasons.append("字段名:" + "/".join(fh))
                    hits.append({"kind": "tool", "tool": leaf.tool, "path": leaf.path, "value": leaf.value,
                                 "unit": None, "match": "ratio_percent",
                                 "score": round(score, 1), "reasons": reasons})

            # 5) S3 检索片段（历史引用）里的同值数字
            if refs is not None:
                for doc, m2 in refs.nums.get(_nk(v), []):
                    score = 40.0
                    reasons = ["检索片段同值数字"]
                    if m2.kind == m.kind:
                        score += 5
                    if m.unit and m2.unit and m.unit.upper() == m2.unit.upper():
                        score += 8
                        reasons.append("单位一致")
                    # 片段文档标识出现在候选数字附近/提及上下文 → 加分
                    dcode = (doc.document or "").split("_")[0].split(" ")[0]
                    if dcode and dcode in m.context:
                        score += 25
                        reasons.append("文档标识在上下文:" + dcode)
                    if getattr(m, "in_quote", False):
                        score += 25
                        reasons.append("引文内历史数值")
                    if getattr(m, "doc_anchor", "") and (doc.document or "").startswith(m.doc_anchor):
                        score += 30
                        reasons.append("锚定文档:" + m.doc_anchor)
                    hits.append({"kind": "reference", "document": doc.document, "path": "content[%d:%d]" % (m2.start, m2.end),
                                 "value": m2.value, "unit": m2.unit, "match": "reference_value",
                                 "score": round(score, 1), "reasons": reasons})

        elif m.kind in ("date", "datetime", "time"):
            raw = m.raw.replace(" ", "T")
            for te in temporal:
                score = 0.0
                reasons = []
                match = None
                if m.kind == "date":
                    if te.kind == "date" and te.raw == m.raw:
                        score, match, reasons = 60.0, "date_equal", ["日期相等"]
                    elif te.kind == "datetime" and te.raw.startswith(m.raw):
                        score, match, reasons = 55.0, "date_prefix", ["日期前缀相等"]
                elif m.kind == "datetime":
                    if te.kind == "datetime" and _dt_eq(te.raw, m.raw):
                        score, match, reasons = 60.0, "datetime_equal", ["日期时间相等"]
                elif m.kind == "time":
                    if te.kind == "time" and te.raw[:5] == m.raw[:5]:
                        score, match, reasons = 55.0, "time_equal", ["时刻相等"]
                    elif te.kind == "datetime" and _time_in_dt(m.raw, te.raw):
                        score, match, reasons = 50.0, "time_in_datetime", ["日期时间含该时刻"]
                if match is None:
                    continue
                if te.leaf is not None:
                    score += 0.0
                    fh = _field_hint(ctx_words, te.leaf.key, te.leaf.parent_key)
                    if fh:
                        score += 20
                        reasons.append("字段名:" + "/".join(fh))
                    inter = _tokens_intersect(m.entity_tokens, te.leaf.tokens)
                    if inter:
                        score += 15
                        reasons.append("实体匹配:" + ",".join(inter)[:60])
                    hits.append({"kind": "tool", "tool": te.leaf.tool, "path": te.leaf.path,
                                 "value": te.raw, "unit": None, "match": match,
                                 "score": round(score, 1), "reasons": reasons})
            if refs is not None:
                for doc, m2 in refs.temporal:
                    if (m.kind == "date" and m2.kind == "date" and m2.raw == m.raw) or \
                       (m.kind == "datetime" and m2.kind == "datetime" and _dt_eq(m2.raw, m.raw)) or \
                       (m.kind == "time" and m2.kind == "time" and m2.raw[:5] == m.raw[:5]):
                        score = 45.0
                        reasons = ["检索片段时间相等"]
                        dcode = (doc.document or "").split("_")[0].split(" ")[0]
                        if dcode and dcode in m.context:
                            score += 25
                            reasons.append("文档标识在上下文:" + dcode)
                        if getattr(m, "in_quote", False):
                            score += 15
                            reasons.append("引文内历史日期")
                        if getattr(m, "doc_anchor", "") and (doc.document or "").startswith(m.doc_anchor):
                            score += 30
                            reasons.append("锚定文档:" + m.doc_anchor)
                        hits.append({"kind": "reference", "document": doc.document,
                                     "path": "content[%d:%d]" % (m2.start, m2.end),
                                     "value": m2.raw, "unit": None, "match": "reference_temporal",
                                     "score": round(score, 1), "reasons": reasons})

        elif m.kind in ("doc_no", "code"):
            norm = m.normalized or m.raw
            # 值完全相等的字符串叶子
            for leaf in str_exact.get(norm, []) + str_exact.get(m.raw, []):
                score = 85.0
                reasons = ["字符串叶子等值"]
                fh = _field_hint(ctx_words, leaf.key, leaf.parent_key)
                if fh:
                    score += 15
                    reasons.append("字段名:" + "/".join(fh))
                inter = _tokens_intersect(m.entity_tokens, leaf.tokens)
                if inter:
                    score += 8
                hits.append({"kind": "tool", "tool": leaf.tool, "path": leaf.path, "value": leaf.value,
                             "unit": None, "match": "string_equal",
                             "score": round(score, 1), "reasons": reasons})
            # 文本里出现的编号（token 倒排）
            seen_leaf = set()
            for leaf in index.token_leaves.get(norm, []):
                lid = id(leaf)
                if lid in seen_leaf:
                    continue
                seen_leaf.add(lid)
                if leaf.value == norm or leaf.value == m.raw:
                    continue  # 已由 string_equal 覆盖
                score = 65.0
                reasons = ["文本字段内含编号"]
                extra, r2 = _score_context(m, leaf.tokens, _leaf_text(leaf))
                score += extra
                reasons += r2
                fh = _field_hint(ctx_words, leaf.key, leaf.parent_key)
                if fh:
                    score += 15
                    reasons.append("字段名:" + "/".join(fh))
                hits.append({"kind": "tool", "tool": leaf.tool, "path": leaf.path, "value": leaf.value,
                             "unit": None, "match": "string_token",
                             "score": round(score, 1), "reasons": reasons})
            # 检索片段里的编号
            if refs is not None:
                for doc, m2 in refs.doc_mentions.get(norm, []):
                    score = 60.0
                    reasons = ["检索片段含该编号"]
                    if (doc.document or "").startswith(norm):
                        score += 20
                        reasons.append("文档标识命中")
                    dcode = (doc.document or "").split("_")[0].split(" ")[0]
                    if dcode and dcode in m.context:
                        score += 15
                        reasons.append("文档标识在上下文:" + dcode)
                    hits.append({"kind": "reference", "document": doc.document,
                                 "path": "content[%d:%d]" % (m2.start, m2.end),
                                 "value": m2.raw, "unit": None, "match": "reference_text",
                                 "score": round(score, 1), "reasons": reasons})

        finish(m, hits)

    # ---- 统计 ----
    stat = {"mentions": len(mentions), "claim": 0, "not_required": 0, "covered": 0,
            "unresolved": 0, "unresolvedSamples": []}
    for m in mentions:
        if m.candidate_status == "not_required":
            stat["not_required"] += 1
            continue
        stat["claim"] += 1
        if m.candidate_status == "covered":
            stat["covered"] += 1
        else:
            stat["unresolved"] += 1
            if len(stat["unresolvedSamples"]) < 60:
                stat["unresolvedSamples"].append({"id": m.id, "kind": m.kind, "raw": m.raw,
                                                  "line": m.line, "context": m.context[:120]})
    return stat


# ---------------------------------------------------------------------------
# 时间解析
# ---------------------------------------------------------------------------

def _parse_dt(s: str):
    t = s.strip().replace(" ", "T")
    t = t.replace("Z", "+00:00")
    # 补 :00 秒，便于 Python fromisoformat 兼容
    m = re.match(r"^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})([+-]\d{2}:?\d{2})?$", t)
    if m:
        t = m.group(1) + ":00" + (m.group(2) or "")
    t = re.sub(r"([+-]\d{2})(\d{2})$", r"\1:\2", t)
    try:
        return datetime.fromisoformat(t)
    except ValueError:
        return None


def _dt_eq(a: str, b: str) -> bool:
    da, db = _parse_dt(a), _parse_dt(b)
    if da is not None and db is not None:
        if (da.tzinfo is None) != (db.tzinfo is None):
            # 答案里可省略时区（如 2026-11-15 10:07），来源带 +08:00；按墙上时间比较
            return da.replace(tzinfo=None) == db.replace(tzinfo=None)
        return da == db
    return a.strip().replace(" ", "T") == b.strip().replace(" ", "T")


def _time_in_dt(hm: str, dt: str) -> bool:
    m = re.search(r"T(\d{2}:\d{2}(?::\d{2})?)", dt.replace(" ", "T"))
    if not m:
        return False
    return m.group(1)[:5] == hm[:5]
