# -*- coding: utf-8 -*-
"""starPivot Verifier · 来源索引（T23）。

把 composite-mcp 的结构化工具返回摊平成可检索的「来源字段叶子」：

  - SourceLeaf  每个标量叶子一条：tool / path（带真实下标）/ template（[] 归并）/
                value / unit / 该叶子所处的实体上下文（同一对象上的单据号、物料码等）
  - DerivedEntry 由返回数据可确定性重算的派生候选：数组长度、按字段分组计数、同字段求和
  - text_nums   长文本字段（basis / detail / warning）里出现的数值
  - temporal    字符串叶子里的日期/时间字面量
  - token_leaves 字符串叶子里的编码/单据号 → 叶子倒排（单据号候选）

候选只是「候选」，最终命中判定与重生成/降级属于 T24，本模块不下结论。
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass, field
from typing import Any, Optional

from .extractor import extract_mentions, identifier_tokens

__all__ = ["SourceLeaf", "DerivedEntry", "SourceIndex", "build_source_index", "build_combined_source_index",
           "RefDoc", "ReferenceIndex", "build_reference_index"]


# 运行期簿记/口径文本不作为「来源字段」候选（它们不是数据）。口径里出现的数字不入候选。
# T24：itemNo / seq / retrievedAt 也是工具真实返回字段（模型会以「项次」「序号」「取回时间」引用），
# 必须可被引用、可核对，不再当运行期簿记跳过；仅 elapsedMs 是耗时计量、不进入来源字段。
SKIP_TOP_KEYS = {"joinNote", "caliber", "message"}
SKIP_ANY_KEYS = {"elapsedMs"}


@dataclass
class SourceLeaf:
    source: str
    tool: str
    path: str
    template: str
    key: str
    parent_key: str
    value: Any
    value_type: str            # number / string / bool / null
    unit: Optional[str] = None
    tokens: tuple = ()


@dataclass
class DerivedEntry:
    source: str
    tool: str
    path: str
    kind: str                  # length / group_count / sum
    value: float
    label: str = ""
    unit: Optional[str] = None
    tokens: tuple = ()


@dataclass
class TempEntry:
    leaf: Optional[SourceLeaf]
    kind: str                  # date / datetime / time
    raw: str
    start: int
    end: int


@dataclass
class TextNumEntry:
    leaf: SourceLeaf
    value: float
    unit: Optional[str]
    unit_kind: Optional[str]
    raw: str


class SourceIndex:
    """一个场景的一份工具返回（可多份）摊平后的候选索引。"""

    def __init__(self, source: str):
        self.source = source
        self.tools: list = []
        self.leaves: list = []
        self.derived: list = []
        self.numeric_leaves: list = []
        self.string_leaves: list = []
        self.text_nums: dict = {}
        self.token_leaves: dict = {}
        self.temporal: list = []

    def add_tool(self, tool: str, data: Any):
        if tool not in self.tools:
            self.tools.append(tool)
        _flatten_tool(self, tool, data)


def _lookup_unit(node: dict) -> Optional[str]:
    for k in ("unit", "qtyUnit", "quantityUnit", "defectUnit", "unitOfMeasure"):
        v = node.get(k)
        if isinstance(v, str) and v.strip():
            return v.strip()
    return None


def _dict_identifier_tokens(node: dict) -> set:
    out = set()
    for k, v in node.items():
        if isinstance(v, str) and 0 < len(v) <= 80:
            out.update(identifier_tokens(v))
    return out


def _is_num(v: Any) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _flatten_tool(index: SourceIndex, tool: str, data: Any):
    source = index.source

    def add_leaf(path, template, key, parent_key, value, unit, tokens):
        if isinstance(value, bool):
            vt = "bool"
        elif value is None:
            vt = "null"
        elif _is_num(value):
            vt = "number"
        else:
            vt = "string"
        leaf = SourceLeaf(source=source, tool=tool, path=path, template=template,
                          key=key, parent_key=parent_key, value=value, value_type=vt,
                          unit=unit if vt == "number" else None,
                          tokens=tuple(sorted(tokens)))
        index.leaves.append(leaf)
        if vt == "number":
            index.numeric_leaves.append(leaf)
        elif vt == "string":
            index.string_leaves.append(leaf)
        return leaf

    def walk(node: Any, path: str, template: str, tokens: frozenset, unit: Optional[str], top: bool):
        if isinstance(node, dict):
            toks = tokens | _dict_identifier_tokens(node)
            u = _lookup_unit(node) or unit
            for k, v in node.items():
                if top and k in SKIP_TOP_KEYS:
                    continue
                if k in SKIP_ANY_KEYS:
                    continue
                cp = (path + "." + k) if path else k
                ct = (template + "." + k) if template else k
                walk(v, cp, ct, toks, u, False)
            return
        if isinstance(node, list):
            # 派生候选：数组长度
            index.derived.append(DerivedEntry(source, tool, path + "#length", "length", len(node),
                                               label=template + "#length", tokens=tuple(sorted(tokens))))
            # 派生候选：分组计数 + 同字段求和（数组元素为对象时）
            if node and all(isinstance(x, dict) for x in node):
                fields = []
                for item in node:
                    for k in item.keys():
                        if k in SKIP_ANY_KEYS or k not in fields:
                            fields.append(k)
                for f in fields:
                    vals = [it.get(f) for it in node]
                    if all(isinstance(v, (str, int, float, bool, type(None))) for v in vals):
                        cnt = {}
                        for v in vals:
                            kk = (type(v).__name__, v) if v is None or isinstance(v, bool) else v
                            cnt.setdefault(kk, [0, v])
                            cnt[kk][0] += 1
                        if 1 < len(cnt) <= 14:
                            for kk, (c, v) in cnt.items():
                                label = "%s=%s" % (f, "null" if v is None else v)
                                gtoks = set()
                                for it, vv in zip(node, vals):
                                    if (type(vv).__name__, vv) == kk:
                                        gtoks |= _dict_identifier_tokens(it)
                                gtoks |= set(tokens)
                                index.derived.append(DerivedEntry(
                                    source, tool,
                                    "%s[%s].count" % (path, label), "group_count", c,
                                    label=label, tokens=tuple(sorted(gtoks))))
                    elif all(isinstance(v, list) for v in vals):
                        # 数组字段是标量数组：跨行计数（如 defectRows[].dispositions）
                        flat = []
                        for it, vv in zip(node, vals):
                            for x in vv:
                                if isinstance(x, (str, int, float, bool)):
                                    flat.append((x, it))
                        if flat and len(flat) <= 200:
                            cnt = {}
                            for x, it in flat:
                                cnt.setdefault(x, [0, set()])
                                cnt[x][0] += 1
                                cnt[x][1].update(_dict_identifier_tokens(it))
                            for x, (c, gt) in cnt.items():
                                index.derived.append(DerivedEntry(
                                    source, tool,
                                    "%s[].%s=%s.count" % (path, f, x), "group_count", c,
                                    label="%s=%s" % (f, x), tokens=tuple(sorted(gt | set(tokens)))))
                    if all(_is_num(v) or v is None for v in vals) and any(_is_num(v) for v in vals):
                        nums = [v for v in vals if _is_num(v)]
                        if len(nums) >= 2:
                            us = _lookup_unit(node[0]) or None
                            index.derived.append(DerivedEntry(
                                source, tool, "%s[].%s.sum" % (path, f), "sum", sum(nums),
                                label="sum(%s)" % f, unit=us, tokens=tuple(sorted(tokens))))
            for i, item in enumerate(node):
                walk(item, "%s[%d]" % (path, i), template + "[]", tokens, unit, False)
            return
        # scalar
        key = template.split(".")[-1] if template else ""
        parts = template.split(".")
        parent_key = parts[-2] if len(parts) >= 2 else ""
        add_leaf(path, template, key, parent_key, node, unit, tokens)

    walk(data, "", "", frozenset(), None, True)


def _num_key(v: float) -> float:
    return round(float(v), 10)


def build_source_index(source: str, tool: str, data: Any) -> SourceIndex:
    """摊平一份工具返回并建倒排。"""
    return build_combined_source_index(source, [(tool, data)])


def build_combined_source_index(source: str, tool_results: list) -> SourceIndex:
    """摊平一次对话的多个工具返回（[(tool, data), ...]）并建统一倒排（T24）。"""
    index = SourceIndex(source)
    for tool, data in tool_results:
        index.add_tool(tool, data)
    # 文本数值 / 时间字面量索引（长文本字段与纯字符串字段一起）
    for leaf in index.string_leaves:
        s = leaf.value if isinstance(leaf.value, str) else ""
        if not s:
            continue
        ms, _ = extract_mentions(s)
        for m in ms:
            if m.kind in ("number", "percent"):
                v = float(m.value)
                index.text_nums.setdefault(_num_key(v), []).append(TextNumEntry(
                    leaf=leaf, value=v, unit=m.unit, unit_kind=m.unit_kind, raw=m.raw))
            elif m.kind in ("date", "datetime", "time"):
                index.temporal.append(TempEntry(leaf=leaf, kind=m.kind, raw=m.raw,
                                                start=m.start, end=m.end))
        for tok in identifier_tokens(s):
            index.token_leaves.setdefault(tok, []).append(leaf)
    return index


# ---------------------------------------------------------------------------
# 检索原文（S3 的 <Reference> 片段）
# ---------------------------------------------------------------------------

@dataclass
class RefDoc:
    document: str
    content: str
    score: Optional[float] = None
    segment_index: int = 0


class ReferenceIndex:
    """检索片段索引：历史引用的数值/单据号候选只能来自这些片段（FR-11 / FR-14）。"""

    def __init__(self):
        self.docs: list = []
        self.nums: dict = {}
        self.doc_mentions: dict = {}
        self.temporal: list = []

    def add_doc(self, document: str, content: str, score=None, segment_index: int = 0):
        doc = RefDoc(document=document, content=content, score=score, segment_index=segment_index)
        self.docs.append(doc)
        ms, _ = extract_mentions(content)
        for m in ms:
            if m.kind in ("number", "percent"):
                v = float(m.value)
                self.nums.setdefault(_num_key(v), []).append((doc, m))
            elif m.kind in ("date", "datetime", "time"):
                self.temporal.append((doc, m))
            elif m.kind in ("doc_no", "code"):
                self.doc_mentions.setdefault(m.normalized, []).append((doc, m))


def build_reference_index(segments: list) -> ReferenceIndex:
    ri = ReferenceIndex()
    for i, s in enumerate(segments or []):
        if not s:
            continue
        name = s.get("documentName") or s.get("document") or ("segment-%d" % i)
        ri.add_doc(name, s.get("content") or "", s.get("score"), i)
    return ri
