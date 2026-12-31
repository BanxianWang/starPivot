# -*- coding: utf-8 -*-
"""starPivot Verifier · 降级为结构化表格直出（T24 / FR-24）。

当校验失败且一次重生成仍失败（或重生成不可用）时，不输出未经校验的模型结论，
改为把本次工具返回的 JSON 确定性渲染为 Markdown 表格。渲染不调用模型、不补值、
不做单位换算；单元格值全部来自工具返回（缺失保留 null）。
"""
from __future__ import annotations

import json
import re
from typing import Any

from .judge import normalize_tool_entry

__all__ = ["render_degraded_content", "render_tool_tables", "DEFAULT_NOTICE", "NOTICE_REGEN_UNAVAILABLE"]

DEFAULT_NOTICE = "模型输出两次未通过来源校验，已降级为结构化表格直出（以下内容直接取自工具返回，未经模型改写）。"
NOTICE_REGEN_UNAVAILABLE = "模型输出未通过来源校验且重生成不可用，已降级为结构化表格直出（以下内容直接取自工具返回，未经模型改写）。"

_SKIP_KEYS = {"retrievedAt", "caliber", "joinNote", "sourceCalls", "internalCalls", "message"}
_MAX_CELL = 220


def _esc(text: Any) -> str:
    s = str(text)
    s = s.replace("\r\n", "\n").replace("\r", "\n").replace("|", "\\|")
    s = s.replace("\n", "<br>")
    if len(s) > _MAX_CELL:
        head = s[:_MAX_CELL]
        # T28 回归发现：长 JSON 单元格在第 220 字硬切会把完整编号切成半截（如 IQC-2026-0030 -> IQC-2026…），
        # 读者与校验器都无法把半截编号回溯到工具返回。若切点位于 ASCII 编码/数字 token 内，回退到该 token 起点再补省略号。
        m = re.search(r"[A-Za-z0-9][A-Za-z0-9._/\-]*$", head)
        if m:
            nxt = s[len(head)] if len(s) > len(head) else ""
            if nxt and nxt.isascii() and (nxt.isalnum() or nxt in "._/-"):
                head = head[:m.start()]
        head = head.rstrip(" \t,;:|\"'([{")
        s = head + "…"
    return s


def _fmt_value(v: Any) -> str:
    if v is None:
        return "null"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, (int, float)):
        return str(v)
    if isinstance(v, dict):
        if "value" in v and isinstance(v.get("unit"), str):
            val = v.get("value")
            if val is None:
                return "null（missing=%s）" % ("true" if v.get("missing") else "false")
            return "%s %s" % (val, v.get("unit"))
        return json.dumps(v, ensure_ascii=False, separators=(",", ":"))
    if isinstance(v, list):
        return json.dumps(v, ensure_ascii=False, separators=(",", ":"))
    return str(v)


def _is_wrapper(v: Any) -> bool:
    return isinstance(v, dict) and "value" in v and isinstance(v.get("unit"), str)


def _kv_table(d: dict) -> list:
    keys = [k for k in d.keys()
            if k not in _SKIP_KEYS and (not isinstance(d.get(k), (dict, list)) or _is_wrapper(d.get(k)))]
    if not keys:
        return []
    out = ["| 字段 | 值 |", "| --- | --- |"]
    for k in keys:
        out.append("| %s | %s |" % (_esc(k), _esc(_fmt_value(d.get(k)))))
    return out


def _columns_of(rows: list) -> list:
    cols = []
    for row in rows:
        for k in row.keys():
            if k not in cols and k not in _SKIP_KEYS:
                cols.append(k)
    return cols


def _rows_table(rows: list) -> list:
    cols = _columns_of(rows)
    if not cols:
        return ["（空对象列表）"]
    out = ["| " + " | ".join(_esc(c) for c in cols) + " |",
           "| " + " | ".join("---" for _ in cols) + " |"]
    for row in rows:
        cells = []
        for c in cols:
            if c in row:
                cells.append(_esc(_fmt_value(row.get(c))))
            else:
                cells.append("—")
        out.append("| " + " | ".join(cells) + " |")
    return out


def _render_value(key: str, val: Any, out: list):
    if isinstance(val, list):
        if not val:
            out.append("（空列表）")
        elif all(isinstance(x, dict) for x in val):
            out.extend(_rows_table(val))
        elif all(not isinstance(x, (dict, list)) for x in val):
            out.append("、".join(_esc(_fmt_value(x)) for x in val))
        else:
            out.append("```json")
            out.append(json.dumps(val, ensure_ascii=False, indent=1))
            out.append("```")
    elif isinstance(val, dict):
        scalars = {k: v for k, v in val.items()
                   if k not in _SKIP_KEYS and (not isinstance(v, (dict, list)) or _is_wrapper(v))}
        if scalars:
            out.extend(_kv_table(scalars))
        for k, v in val.items():
            if k in _SKIP_KEYS or _is_wrapper(v) or not isinstance(v, (dict, list)):
                continue
            title = "%s（%d 行）" % (k, len(v)) if isinstance(v, list) else k
            out.append("**%s**" % _esc(title))
            out.append("")
            _render_value(k, v, out)
            out.append("")
    else:
        out.append(_esc(_fmt_value(val)))


def render_tool_tables(tool_name: str, data: Any) -> list:
    """把一个工具返回渲染为 Markdown 片段列表（不含外层标题）。"""
    out = []
    if isinstance(data, dict):
        scalars = {k: v for k, v in data.items()
                   if k not in _SKIP_KEYS and (not isinstance(v, (dict, list)) or _is_wrapper(v))}
        if scalars:
            out.extend(_kv_table(scalars))
            out.append("")
        for k, v in data.items():
            if k in _SKIP_KEYS or _is_wrapper(v) or not isinstance(v, (dict, list)):
                continue
            if isinstance(v, list):
                out.append("#### %s（%d 行）" % (_esc(k), len(v)))
            else:
                out.append("#### %s" % _esc(k))
            out.append("")
            _render_value(k, v, out)
            out.append("")
    elif isinstance(data, list):
        out.append("#### 返回列表（%d 行）" % len(data))
        out.append("")
        _render_value("root", data, out)
        out.append("")
    else:
        out.append(_esc(_fmt_value(data)))
        out.append("")
    return out


def render_degraded_content(tools: Any = None, references: Any = None, notice: str = None,
                            reason: str = None) -> str:
    """渲染降级直出的最终答案内容（Markdown）。不包含任何模型原文/被拒草稿。"""
    entries = []
    for e in (tools or []):
        if isinstance(e, dict):
            entries.append(normalize_tool_entry(e))
        else:
            entries.append({"tool": "tool", "data": None, "error": "工具调用记录不是对象", "valid": False})
    valid = [e for e in entries if e["valid"]]
    invalid = [e for e in entries if not e["valid"]]
    out = ["> ⚠️ " + (notice or DEFAULT_NOTICE), "",
           "## 结构化表格（降级直出）", ""]
    if not valid:
        out.append("本次没有取得可解析的工具返回数据，无法生成经校验的结构化表格；不输出未经校验的模型结论。")
        if invalid:
            out.append("")
            out.append("### 未成功的工具调用")
            out.append("")
            for e in invalid:
                out.append("- `%s`：%s" % (_esc(e["tool"]), _esc(e.get("error") or "无有效返回")))
    else:
        for i, e in enumerate(valid, start=1):
            out.append("### 来源 %d：`%s`" % (i, _esc(e["tool"])))
            out.append("")
            out.extend(render_tool_tables(e["tool"], e["data"]))
        if invalid:
            out.append("### 未成功的工具调用")
            out.append("")
            for e in invalid:
                out.append("- `%s`：%s" % (_esc(e["tool"]), _esc(e.get("error") or "无有效返回")))
            out.append("")
    refs = list(references or [])
    if refs:
        docs = [str(r.get("documentName") or r.get("document") or ("segment-%d" % i))
                for i, r in enumerate(refs) if isinstance(r, dict)]
        if docs:
            out.append("")
            out.append("> 本次注入的检索参考片段：%s" % "、".join(docs))
    while out and out[-1] == "":
        out.pop()
    return "\n".join(out)
