# -*- coding: utf-8 -*-
"""starPivot Verifier · 数值/单据号抽取器（T23）。

纯标准库、确定性：输入一段模型答案（Markdown 文本），输出带精确字符偏移的「提及」
（mention）列表。抽取的类别：

  number    数值（可带计量单位或量词，如 850 SET / 600 PCS / 4 条）
  percent   百分比（100%、8%、1.0%）
  date      日期（2026-11-26）
  datetime  日期时间（2026-11-23T10:00+08:00）
  time      时刻（10:07）
  doc_no    单据号 / 文档标识（WO-…、IQC-…、NCR-…、8D-…、B-批次 …）
  code      实体编码（物料 SA-…、工序 OP30、工作中心 WC-…、缺陷代码 D-04 …）
  path_index 字段路径里的索引（inspections[0] / mes_routing_step.3），不是业务数值

抽取遵循一条硬不变量：**答案里的每一个数字字符都必须被某个 mention 的 span 覆盖**
（covered_digits == all_digits，且 mention 两两不重叠）。这样「全部数值与单据号」
不靠关键词表，而靠字符级覆盖来验收。要点见
文档/AI文档/starPivot校验器设计说明_V1.0.md。
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field, asdict
from typing import Any, Optional

__all__ = ["Mention", "extract_mentions", "compute_sections", "DOC_NO_TYPES", "code_type_of"]


# ---------------------------------------------------------------------------
# 词法规则（全部为模块级常量，便于测试与审查）
# ---------------------------------------------------------------------------

DATETIME_RE = re.compile(
    r"(?<![\d.])\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?"
    r"(?:\s?(?:Z|[+-]\d{2}:?\d{2}))?(?!\d)"
)
DATE_RE = re.compile(r"(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)")
TIME_RE = re.compile(r"(?<!\d)\d{1,2}:\d{2}(?::\d{2})?(?!\d)")

BATCH_RE = re.compile(r"(?<![A-Za-z0-9_])B\d{11}(?![A-Za-z0-9_])")
HYPHEN_CODE_RE = re.compile(r"(?<![A-Za-z0-9_])[A-Za-z0-9]+(?:-[A-Za-z0-9]+)+(?![A-Za-z0-9_])")
ALNUM_CODE_RE = re.compile(r"(?<![A-Za-z0-9_])[A-Za-z0-9]+(?![A-Za-z0-9_])")
NUMBER_RE = re.compile(
    r"(?<!\d)(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?(?:[eE][+-]?\d+)?(?!\d)"
)

# 模型输出偶有同形异码（实测 S1 答案的 WO-20261126-001 里有一个西里尔字母 О）。
# 只在「匹配用的折叠副本」上折成 ASCII 等长字符，原文 raw / offset 一律保留原样。
_HOMOGLYPHS = {
    "\u041e": "O", "\u043e": "o", "\u0410": "A", "\u0430": "a", "\u0415": "E", "\u0435": "e",
    "\u0421": "C", "\u0441": "c", "\u0420": "P", "\u0440": "p", "\u0422": "T", "\u0442": "t",
    "\u041d": "H", "\u043d": "h", "\u041a": "K", "\u043a": "k", "\u041c": "M", "\u043c": "m",
    "\u0425": "X", "\u0445": "x", "\u0412": "B", "\u0432": "b",
}


def _fold_homoglyphs(text: str) -> str:
    """把常见西里尔同形字母折成 ASCII（等长、不改偏移），仅用于匹配。"""
    return text.translate(str.maketrans(_HOMOGLYPHS))

# 紧跟在数值之后的单位/量词。ASCII 单位走白名单，避免把后接英文句子单词当单位。
_ASCII_UNITS = {
    "PCS", "SET", "KG", "G", "MG", "T", "L", "ML", "M", "CM", "MM", "UM", "NM",
    "MIN", "H", "S", "MS", "MPA", "KPA", "PA", "V", "A", "W", "KW", "HZ", "RPM",
    "C", "N·M", "℃", "°C", "°", "M2", "M3", "PM",
}
_MEASURE_UNITS_CJK = ("小时", "分钟", "秒", "件")
_COUNT_CLASSIFIERS = ("个月", "个", "条", "项", "批", "道", "次", "人", "台", "套", "张",
                      "组", "份", "片", "块", "根", "只", "盒", "桶", "天", "年", "周", "月",
                      "期", "倍", "单", "行")

_ASCII_UNIT_TAIL_RE = re.compile(r"\s*([A-Za-zµμ°℃]+(?:[·/][A-Za-z]+)?)")
_CJK_UNIT_TAIL_RE = re.compile(r"\s*(" + "|".join(sorted(
    list(_MEASURE_UNITS_CJK) + list(_COUNT_CLASSIFIERS), key=len, reverse=True)) + r")")

# 单据（有正式编号的文档/记录）类型；其余 code_type 归 code（实体编码/分类码）
DOC_NO_TYPES = {
    "batch", "work_order", "sales_order", "purchase_order", "opening_balance",
    "material_issue", "iqc", "ipqc", "inspection", "ncr", "capa", "defect_record",
    "work_report", "ecn", "8d_report", "bom", "work_instruction",
}

_CLASSIFIERS = set(_COUNT_CLASSIFIERS) | {"件"}


def code_type_of(raw: str) -> str:
    """按字面前缀给编码分类（确定性的词法分类，不依赖上下文）。"""
    u = raw.upper()
    if re.fullmatch(r"B\d{11}", u):
        return "batch"
    if u.startswith("WO-"):
        return "work_order"
    if u.startswith("SO-"):
        return "sales_order"
    if u.startswith("PO-"):
        return "purchase_order"
    if u.startswith("OB-"):
        return "opening_balance"
    if u.startswith("MI-"):
        return "material_issue"
    if u.startswith("IPQC-"):
        return "ipqc"
    if u.startswith("IQC-"):
        return "iqc"
    if u.startswith("QC-"):
        return "inspection"
    if u.startswith("NCR-"):
        return "ncr"
    if u.startswith("CAPA-"):
        return "capa"
    if u.startswith("DF-"):
        return "defect_record"
    if u.startswith("WR-"):
        return "work_report"
    if u.startswith("ECN-"):
        return "ecn"
    if u.startswith("8D-"):
        return "8d_report"
    if u.startswith("BOM-"):
        return "bom"
    if u.startswith("WI-"):
        return "work_instruction"
    if u.startswith("MDM-"):
        return "mdm_key"
    if u.startswith("WMS-") or u.startswith("DT-"):
        return "issue_code"
    if u.startswith("CFL-"):
        return "conflict_code"
    if u.startswith("WC-"):
        return "work_center"
    if u.startswith("EQ-"):
        return "equipment"
    if u.startswith(("SA-", "RM-", "FG-")):
        return "material"
    if re.fullmatch(r"D-\d+", u):
        return "defect_code"
    if re.fullmatch(r"OP\d{2}", u):
        return "operation"
    if re.fullmatch(r"OP\d{4}", u):
        return "operator"
    if re.fullmatch(r"V\d+", u):
        return "version"
    if re.fullmatch(r"R-\d+", u):
        return "route"
    if re.fullmatch(r"T\d+", u):
        return "task"
    if re.fullmatch(r"[DS]\d+", u):
        return "step_code"
    if re.fullmatch(r"8D", u):
        return "report_type"
    return "code"


# ---------------------------------------------------------------------------
# 数据模型
# ---------------------------------------------------------------------------

@dataclass
class Mention:
    id: str
    kind: str                       # number / percent / date / datetime / time / doc_no / code / path_index
    raw: str
    start: int
    end: int
    value: Any = None               # 数值（number/percent 为 float；其他为归一化字符串）
    normalized: str = ""
    unit: Optional[str] = None
    unit_kind: Optional[str] = None  # percent / measure / count
    role: str = "claim"             # claim / structural / path / metadata
    code_type: Optional[str] = None
    section: str = ""
    line: int = 0
    column: int = 0
    context: str = ""
    entity_tokens: list = field(default_factory=list)
    in_quote: bool = False          # 是否位于「…」/“…”引文内（S3 历史引用多为引文）
    doc_anchor: str = ""            # 该提及之前最近出现的 8D/ECN/WI 文档标识（上下文锚点）
    candidates: list = field(default_factory=list)
    candidate_total: int = 0
    candidate_status: str = ""      # covered / unresolved / not_required

    def to_dict(self) -> dict:
        return asdict(self)


# ---------------------------------------------------------------------------
# 文本工具
# ---------------------------------------------------------------------------

_IDENT_TOKEN_RE = re.compile(
    r"(?<![A-Za-z0-9_])(?:[A-Za-z0-9]+(?:-[A-Za-z0-9]+)+|[A-Za-z0-9]+)(?![A-Za-z0-9_])"
)


def identifier_tokens(text: str) -> list:
    """从任意文本里抓「含数字的编码/单据号」候选（用于上下文实体识别）。

    与 extract_mentions 的差异：这里还会抓只出现在上下文里的编号；不含日期/时间。
    """
    out = []
    for m in _IDENT_TOKEN_RE.finditer(_fold_homoglyphs(text or "")):
        tok = m.group(0)
        if not any(ch.isdigit() for ch in tok) or not any(ch.isalpha() for ch in tok):
            continue
        if DATE_RE.fullmatch(tok) or TIME_RE.fullmatch(tok):
            continue
        out.append(tok)
    return out


def _normalize_number(raw: str) -> float:
    s = raw.replace(",", "").replace("−", "-").strip()
    return float(s)


def _num_out(x: float):
    return int(x) if float(x).is_integer() else x


def _clean_token(raw: str) -> bool:
    """hyphen/alnum 候选是否像一个编码（至少 1 字母 1 数字，且不以纯日期形态出现）。"""
    if not any(ch.isdigit() for ch in raw) or not any(ch.isalpha() for ch in raw):
        return False
    if DATE_RE.fullmatch(raw) or TIME_RE.fullmatch(raw) or DATETIME_RE.fullmatch(raw):
        return False
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}", raw):
        return False
    return True


def compute_sections(text: str):
    """返回 (headings, section_for_pos)。

    headings: [(start, level, title), ...]
    section_for_pos(pos): '结论' / '明细 > 缺料清单' 这样的层级标题串。
    """
    headings = []  # [(line_start, level, title)]
    in_fence = False
    cursor = 0
    for line in text.splitlines(keepends=True):
        stripped = line.strip()
        if stripped.startswith("\x60\x60\x60"):
            in_fence = not in_fence
        if not in_fence:
            m = re.match(r"^(#{1,6})\s+(.+?)\s*#*\s*$", line.rstrip("\r\n"))
            if m:
                headings.append((cursor, len(m.group(1)), m.group(2).strip()))
        cursor += len(line)

    def section_for_pos(pos: int) -> str:
        stack = []  # [(level, title)]
        for hstart, level, title in headings:
            if hstart > pos:
                break
            while stack and stack[-1][0] >= level:
                stack.pop()
            stack.append((level, title))
        return " > ".join(t for _, t in stack)

    return headings, section_for_pos


# ---------------------------------------------------------------------------
# 主抽取流程
# ---------------------------------------------------------------------------

def _line_col(text: str, pos: int):
    line = text.count("\n", 0, pos) + 1
    last_nl = text.rfind("\n", 0, pos)
    col = pos - last_nl  # 1-based
    return line, col


def _context(text: str, start: int, end: int, radius: int = 44) -> str:
    s = max(0, start - radius)
    e = min(len(text), end + radius)
    return re.sub(r"\s+", " ", text[s:e]).strip()


def _is_overlapped(spans, s: int, e: int) -> bool:
    for a, b in spans:
        if s < b and e > a:
            return True
    return False


def _quote_ranges(text: str) -> list:
    ranges = []
    stack = []
    for i, ch in enumerate(text):
        if ch in "「“":
            stack.append(i)
        elif ch in "」”" and stack:
            s = stack.pop()
            ranges.append((s, i + 1))
    return ranges


_DOC_ANCHOR_RE = re.compile(r"(?:8D|ECN|WI)-[A-Z0-9]+-?[0-9A-Z]+")


def extract_mentions(text: str) -> tuple:
    """抽出一段答案里的全部数值、日期时间、单据号与编码。

    返回 (mentions, diagnostics)。mentions 按 start 升序，id 形如 M0001。
    diagnostics: {"all_digits": n, "covered_digits": n, "uncovered": [{pos,char,context}]}
    """
    collected = []  # dicts before finalize
    scan = _fold_homoglyphs(text)  # 等长折叠副本：只用于匹配，raw 从 text 切片

    def add(start: int, end: int, kind: str, **extra):
        collected.append({"start": start, "end": end, "kind": kind, **extra})

    # 1) 日期时间
    for m in DATETIME_RE.finditer(scan):
        add(m.start(), m.end(), "datetime", raw=text[m.start():m.end()])
    spans = [(d["start"], d["end"]) for d in collected]

    # 2) 日期
    for m in DATE_RE.finditer(scan):
        if not _is_overlapped(spans, m.start(), m.end()):
            add(m.start(), m.end(), "date", raw=text[m.start():m.end()])
            spans.append((m.start(), m.end()))

    # 3) 时刻
    for m in TIME_RE.finditer(scan):
        if not _is_overlapped(spans, m.start(), m.end()):
            add(m.start(), m.end(), "time", raw=text[m.start():m.end()])
            spans.append((m.start(), m.end()))

    # 4) 单据号 / 编码：批次号 → 带连字符编码 → 字母数字混合编码
    for m in BATCH_RE.finditer(scan):
        if not _is_overlapped(spans, m.start(), m.end()):
            add(m.start(), m.end(), "code", raw=text[m.start():m.end()], code_type="batch")
            spans.append((m.start(), m.end()))

    for m in HYPHEN_CODE_RE.finditer(scan):
        folded = m.group(0)
        raw = text[m.start():m.end()]
        if _is_overlapped(spans, m.start(), m.end()):
            continue
        if not _clean_token(folded):
            continue
        if not (folded[0].isalpha() or folded.upper().startswith("8D-")):
            continue
        ct = code_type_of(folded)
        add(m.start(), m.end(), "code", raw=raw, code_type=ct)
        spans.append((m.start(), m.end()))

    for m in ALNUM_CODE_RE.finditer(scan):
        folded = m.group(0)
        raw = text[m.start():m.end()]
        if _is_overlapped(spans, m.start(), m.end()):
            continue
        if not _clean_token(folded):
            continue
        if not (folded[0].isupper() or folded[0].isdigit()):
            continue
        if folded[0].isdigit() and not re.fullmatch(r"\d+[A-Za-z]+", folded):
            continue
        ct = code_type_of(folded)
        add(m.start(), m.end(), "code", raw=raw, code_type=ct)
        spans.append((m.start(), m.end()))

    # 5) 数值（含百分比 / 单位 / 路径索引）
    for m in NUMBER_RE.finditer(scan):
        s, e = m.start(), m.end()
        if _is_overlapped(spans, s, e):
            continue
        raw = text[s:e]

        # 符号：仅当符号前一位不是字母数字（避免把 SA-1104 的连字符/算式 1+1 当负数符号）
        sign = ""
        if s > 0 and scan[s - 1] in "+-−":
            p = s - 2
            if p < 0 or not (scan[p].isalnum() or scan[p] in ")]）】"):
                sign = text[s - 1]
                s = s - 1
                raw = sign + raw
        val = _normalize_number(raw)

        # 路径索引：inspections[0] / links.workOrders[0] / mes_routing_step.3
        before = scan[:s]
        prev_ch = scan[s - 1] if s > 0 else ""
        is_path_index = False
        if prev_ch == "." and len(before) >= 2 and (before[-2].isalnum() or before[-2] == "_"):
            is_path_index = True
        elif prev_ch == "[" and e < len(scan) and scan[e] == "]":
            k = s - 2
            if k >= 0 and (scan[k].isalnum() or scan[k] in "_])"):
                is_path_index = True
        if is_path_index:
            add(s, e, "path_index", raw=raw, value=_num_out(val), normalized=str(_num_out(val)))
            spans.append((s, e))
            continue

        unit = None
        unit_kind = None
        tail = scan[e:e + 2]
        if tail.startswith("%") or tail.startswith("％"):
            unit, unit_kind = "%", "percent"
        else:
            am = _ASCII_UNIT_TAIL_RE.match(scan, e)
            if am:
                cand = am.group(1)
                if cand.upper() in _ASCII_UNITS:
                    unit = cand
                    unit_kind = "measure"
            if unit is None:
                cm = _CJK_UNIT_TAIL_RE.match(scan, e)
                if cm:
                    cand = cm.group(1)
                    if cand in _CLASSIFIERS:
                        unit, unit_kind = cand, "count"
                    else:
                        unit, unit_kind = cand, "measure"

        kind = "percent" if unit == "%" else "number"
        add(s, e, kind, raw=raw, value=_num_out(val), normalized=raw.replace(",", ""),
            unit=unit, unit_kind=unit_kind)
        spans.append((s, e))

    # 6) 补全：role / section / line / column / context / id
    # 5.1 兜底：极端上下文（如与其它 Unicode 数字相邻）下 NUMBER_RE 可能漏掉个别 ASCII 数字，
    #     把未被任何 span 覆盖的 ASCII 数字串补成 number 提及，保证「每个数字都被核」而不是直接漏检。
    _covered = set()
    for _d in collected:
        for _i in range(_d["start"], _d["end"]):
            _covered.add(_i)
    _fallback = 0
    _i = 0
    while _i < len(text):
        if "0" <= text[_i] <= "9" and _i not in _covered:
            _j = _i
            while _j < len(text) and "0" <= text[_j] <= "9" and _j not in _covered:
                _j += 1
            _raw = text[_i:_j]
            _val = _normalize_number(_raw)
            collected.append({"start": _i, "end": _j, "kind": "number", "raw": _raw,
                              "value": _num_out(_val), "normalized": _raw, "unit": None,
                              "unit_kind": None, "fallback": True})
            _fallback += 1
            _i = _j
        else:
            _i += 1

    # 6) 补全：role / section / line / column / context / id
    headings, section_for_pos = compute_sections(text)
    quote_ranges = _quote_ranges(text)
    anchor_matches = list(_DOC_ANCHOR_RE.finditer(text))
    collected.sort(key=lambda d: d["start"])
    mentions = []
    for i, d in enumerate(collected, start=1):
        s, e = d["start"], d["end"]
        raw = d["raw"]
        kind = d["kind"]
        line, col = _line_col(text, s)
        ctx = _context(text, s, e)
        role = "claim"
        if kind == "path_index":
            role = "path"
        # T28 抽样发现：降级表格的列名可能含数字（如 fr15Expectation），它不是业务数值。
        # 仅当数字两侧都是 ASCII 字母/下划线（嵌在标识符内部）时标为 structural 并豁免；正常「15 件」不受影响。
        if kind == "number":
            _pc = text[s - 1] if s > 0 else ""
            _nc = text[e] if e < len(text) else ""
            if (_pc and _nc and _pc.isascii() and (_pc.isalpha() or _pc == "_")
                    and _nc.isascii() and (_nc.isalpha() or _nc == "_")):
                role = "structural"
        # Markdown 有序列表的序号不是业务数值：行首到该数字只有空白，首个数字后紧跟 . ) 、
        line_start = text.rfind("\n", 0, s) + 1
        prefix = text[line_start:s]
        if (kind == "number" and re.fullmatch(r"\s*", prefix)
                and text[e:e + 1] in (".", "、", ")")):
            role = "structural"
        # T29 实测发现：Markdown 标题内的章节编号（如 "### 2.1 子件齐套表"）是结构标签，不是业务数值。
        # 仅当行首为 # 标题标记、且数字是点分章节号（2.1 / 2.1.3）时豁免；正文里的 2.1% / 缺 2.1 件仍是 claim。
        if (kind == "number" and re.fullmatch(r"[0-9]{1,3}(?:\.[0-9]{1,3})+", (raw or "").strip())
                and re.fullmatch(r"[ \t]{0,3}#{1,6}[ \t]*", prefix)):
            role = "structural"
        if kind in ("datetime", "date", "time"):
            # 只认「紧贴在时间字面量之前」的取数/生成时点提示词（可带 Markdown 强调、等号或空格）；
            # 避免把附近其它业务日期误标为元信息。
            prefix = text[max(0, s - 40):s]
            cleaned = re.sub(r"[*`_~\"'“”‘’]", "", prefix)
            if re.search(r"(?:取回时[点间]|取数时[点间](?:戳)?|数据取回时间|数据取数时间|"
                         r"生成(?:时[间点]|于)|生成时间戳|回答(?:时[间点]|于)|响应(?:时[间点]|于)|"
                         r"当前时[间点]|校验(?:时[间点]|于)|检索(?:时[间点]|于)|查询(?:时[间点]|于)|"
                         r"调用(?:时[间点]|于)|工具调用时间|报告(?:时[间点]|于)|时间戳|"
                         r"retrievedAt|generatedAt|timestamp)\s*[:：=]?\s*$",
                         cleaned, re.IGNORECASE):
                role = "metadata"
        entity_tokens = sorted(set(identifier_tokens(ctx)))
        in_quote = any(a <= s < b for a, b in quote_ranges)
        prev_anchors = [m.group(0) for m in anchor_matches if m.end() <= s]
        doc_anchor = prev_anchors[-1] if prev_anchors else ""

        value = d.get("value")
        if kind in ("datetime", "date", "time"):
            value = raw
            normalized = raw
        elif kind in ("doc_no", "code"):
            value = raw
            normalized = _fold_homoglyphs(raw)  # 候选匹配用的折叠写法；raw 仍是原文
        else:
            normalized = str(value)

        ct = d.get("code_type")
        if kind == "code":
            kind = "doc_no" if ct in DOC_NO_TYPES else "code"
        if ct == "task":
            role = "task_ref"   # 项目任务编号（如 T18）是内部引用，不是业务数值/单据号

        mentions.append(Mention(
            id="M%04d" % i, kind=kind, raw=raw, start=s, end=e,
            value=value, normalized=normalized,
            unit=d.get("unit"), unit_kind=d.get("unit_kind"),
            role=role, code_type=ct,
            section=section_for_pos(s), line=line, column=col,
            context=ctx, entity_tokens=entity_tokens,
            in_quote=in_quote, doc_anchor=doc_anchor,
        ))

    # 6.1 T24：单据号/编码的紧凑简写后缀（如 WMS-D-030/040、QC-2026-0038/0039/0040）。
    # 纯数字后缀会被数值扫描当作 number；若紧跟在前一条带连字符的编码/单据号后的列表分隔符之后，
    # 且保留 0 补齐（0 开头），还原为同前缀的完整单据号/编码，避免把编号片段当作业务数值核验。
    _prefix = None
    _prev_end = None
    for m in mentions:
        if _prev_end is not None:
            _gap = text[_prev_end:m.start]
            if not re.fullmatch(r"[\s、,，/／和及与\-–—~至]*", _gap):
                _prefix = None
        if m.kind in ("code", "doc_no") and "-" in (m.normalized or m.raw):
            _prefix = (m.normalized or m.raw).rsplit("-", 1)[0] + "-"
        elif (m.kind == "number" and m.unit is None and _prefix
              and re.fullmatch(r"0\d{1,}", m.raw or "")):
            full = _prefix + m.raw
            ct = code_type_of(full)
            m.kind = "doc_no" if ct in DOC_NO_TYPES else "code"
            m.code_type = ct
            m.normalized = _fold_homoglyphs(full)
            m.value = m.normalized
            m.unit = None
            m.unit_kind = None
        _prev_end = m.end

    # 7) 数字字符覆盖诊断
    # 仅把 ASCII 0-9 视为待覆盖的数字字符；中文序号（一/二/三…）等 Unicode 数字不是业务数值。
    digits = [i for i, ch in enumerate(text) if "0" <= ch <= "9"]
    covered = set()
    for m in mentions:
        for i in range(m.start, m.end):
            if i in digits:
                covered.add(i)
    uncovered_positions = [i for i in digits if i not in covered]
    uncovered = [{"pos": i, "char": text[i],
                  "context": text[max(0, i - 30):i + 30].replace("\n", " ")}
                 for i in uncovered_positions[:50]]
    diagnostics = {
        "all_digits": len(digits),
        "covered_digits": len(covered),
        "uncovered_digit_count": len(uncovered_positions),
        "uncovered": uncovered,
        "fallback_mentions": _fallback,
        "homoglyphs_folded": sum(1 for a, b in zip(text, scan) if a != b),
    }
    return mentions, diagnostics
