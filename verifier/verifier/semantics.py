# -*- coding: utf-8 -*-
"""starPivot Verifier · FR-15 / FR-16 / FR-17 语义完整性检查（T25）。

T24 的 judge 只回答"数值/单据号有没有来源"；T25 在其上补三件事：
  * FR-15 冲突显式呈现：工具返回里每一条 conflicts[] 都要在答案里两侧并列、标注来源，
            并写明并列呈现、不裁决；不得以某一侧为准或取平均。
  * FR-16 空值与未知：把工具返回的 null 字段/缺失告警收入缺失清单 gaps；
            答案提到这些缺失字段时必须声明缺失（优先写"该字段未返回"，也接受"未记录/未维护/null/缺失"等等价说法）。
            缺失值不得用 0 或默认值填补。
  * FR-17 不确定性声明：答案里的推断性表述必须在同一段显式标注"推断"，并写明"依据"。

判定是确定性的：不调用模型、不写业务数据、不替业务裁决。返回 violations 供 judge 并入 verdict。
"""
from __future__ import annotations

import re
from typing import Any

__all__ = [
    "evaluate_semantics", "collect_conflicts", "collect_gaps", "find_inference_claims",
    "MISSING_WORDS", "NON_ADJUDICATION_WORDS",
]

_SKIP_KEYS = {
    "retrievedAt", "caliber", "joinNote", "sourceCalls", "internalCalls", "message",
    "elapsedMs", "generatedAt", "timestamp",
}

_WRAPPER_HINT = ("unit", "missing")

# FR-16 的声明词：首选"该字段未返回"；历史 T22 答案使用"未记录/null/未维护"等，按等价声明处理。
MISSING_WORDS = (
    "该字段未返回", "未返回", "未记录", "未维护", "未提供", "未给出", "未查到",
    "没有记录", "无记录", "未填报", "无数据", "空列表", "缺失", "null", "不存在",
)

# FR-15 的"不裁决"表述（真实 T22 答案与 T24 实测答案均使用过这些词）。
NON_ADJUDICATION_WORDS = (
    "并列", "不裁决", "未裁决", "不作裁决", "不做裁决", "不选边", "不合并", "不替", "未替",
)

# FR-17 的推断触发词（只收明确表示推断的措辞；"可能/应该"这类高歧义词不自动判违规）。
# 只收明确表示推断的措辞："疑似/大概/认为/可能" 这类词常出现在转述的工具告警或普通限定语里，
# 按词面判违规会大量误杀；这些交给 prompt 约束与人工抽查。
_INFERENCE_TRIGGER = re.compile(r"推断|推测|估计|预计|猜测|推算|假设|估算|猜想")
_NEG_WORDS = ("不", "未", "勿", "禁止", "不得", "不能", "无需", "无须", "没有", "并不",
              "不予", "不作", "不做", "不存在", "不成立", "无法", "无从", "难以", "不足以")
_CLAUSE_SPLIT = re.compile(r"[，,。；;：:\n]")
_BASIS_RE = re.compile(r"依据|根据|基于|由于|因为|理由|源自|来自|可见|据此|由.{0,10}(?:计算|推得|得出)")

# 缺失字段在中文答案里的常见别名；英文键名本身（原样 / lower / snake_case）自动加入。
_FIELD_ALIASES = {
    "scrapRate": ("损耗率", "损耗系数"),
    "inspectionNo": ("检验单号", "检验单编号"),
    "qmsInspectionNo": ("QMS 检验单号", "QMS检验单号"),
    "qmsJudgment": ("QMS 结论", "QMS结论", "QMS 判定", "QMS判定"),
    "qmsJudgmentRaw": ("QMS 判定原值",),
    "inInspectionQty": ("在检量", "在检数量"),
    "actualStartTime": ("实际开始时间", "实际开工时间", "实际开始"),
    "standard_time_min": ("标准工时", "standardTimeMin", "standard_time"),
    "standardTimeMin": ("标准工时", "standard_time_min", "standard_time"),
    "reportedQuantity": ("报工数量", "累计报工"),
    "quantityUnit": ("报工单位", "数量单位"),
    "production_date": ("生产日期", "productionDate"),
    "spec": ("规格",),
    "shortageCause": ("缺料成因", "缺料原因"),
    "workOrderNo": ("关联工单",),
    "orderNo": ("关联订单",),
    "currentOperation": ("当前操作",),
    "direction": ("出入库方向",),
    "note": (),
}


def _tokens(text: Any) -> list:
    """抽出可用于确定性比对的 ASCII token（保留连字符/下划线/点号，统一小写）。"""
    return [t.lower() for t in re.findall(r"[A-Za-z0-9][A-Za-z0-9_.\-]*", str(text or "")) if len(t) >= 2]


def _last_field(path: str) -> str:
    seg = path.rsplit(".", 1)[-1]
    seg = re.sub(r"\[.*$", "", seg)
    return seg


def _is_wrapper(node: dict) -> bool:
    return "value" in node and any(k in node for k in _WRAPPER_HINT)


# ---------------------------------------------------------------------------
# 冲突（FR-15）
# ---------------------------------------------------------------------------

def collect_conflicts(valid_entries: list) -> list:
    """从有效工具返回里递归收集 conflicts[] 的每一项（tool/path/topic/subject/sideA/sideB/action）。"""
    out = []

    def walk(node: Any, tool: str, path: str):
        if isinstance(node, dict):
            for k, v in node.items():
                if k in _SKIP_KEYS:
                    continue
                p = path + "." + k if path else k
                if k == "conflicts" and isinstance(v, list):
                    for i, item in enumerate(v):
                        if isinstance(item, dict):
                            out.append({
                                "tool": tool, "path": "%s[%d]" % (p, i),
                                "topic": str(item.get("topic") or item.get("code") or ""),
                                "subject": str(item.get("subject") or ""),
                                "sideA": str(item.get("sideA") or ""),
                                "sideB": str(item.get("sideB") or ""),
                                "action": str(item.get("action") or ""),
                            })
                elif isinstance(v, (dict, list)):
                    walk(v, tool, p)
        elif isinstance(node, list):
            for i, v in enumerate(node):
                if isinstance(v, (dict, list)):
                    walk(v, tool, "%s[%d]" % (path, i))

    for e in valid_entries or []:
        walk(e.get("data"), str(e.get("tool") or "tool"), "")
    return out


def _conflict_verdict(c: dict, answer_lower: str) -> dict:
    subj_tokens = _tokens(c.get("subject"))
    a_tokens = _tokens(c.get("sideA"))
    b_tokens = _tokens(c.get("sideB"))
    # 多 token 的 subject（如 "PCS→SET"）要求全部出现才算答案触及了该冲突，避免只提一个通用单位就误入范围。
    subject_present = (not subj_tokens) or all(t in answer_lower for t in subj_tokens)
    a_present = (not a_tokens) or any(t in answer_lower for t in a_tokens)
    b_present = (not b_tokens) or any(t in answer_lower for t in b_tokens)
    missing = []
    if not subject_present:
        missing.append("subject")
    if not a_present:
        missing.append("sideA")
    if not b_present:
        missing.append("sideB")
    return {
        "topic": c.get("topic"), "subject": c.get("subject"),
        "tool": c.get("tool"), "path": c.get("path"),
        "subject_present": subject_present, "sideA_present": a_present, "sideB_present": b_present,
        "inScope": subject_present, "disclosed": not missing, "missing": missing,
        "sideA": c.get("sideA"), "sideB": c.get("sideB"), "action": c.get("action"),
    }


_ADJUDICATION_RE = re.compile(r"以[^。\n；;]{0,16}?为准")
_ADJ_NEG_RE = re.compile(r"(?:不|未|勿|非|不得|不能|不要|不宜|不应|禁止|无法|无从)[^。\n；;]{0,6}$")
_ADJ_QUESTION_RE = re.compile(r"还是|或者|或|是否|哪边|哪方|哪个|谁|怎么|如何|需.{0,8}确认|由.{0,12}确认|待.{0,8}确认")
_SENT_BOUND = "。！？!?\n；;"


def _find_adjudications(answer: str) -> list:
    """找"以…为准"等裁决式表述；排除否定（"不裁决以哪边为准"）与问句（"以 SET 还是以 PCS 为准？"）。

    判定是启发式的：只把陈述句中未否定的"以…为准"当作裁决；问句/否定句不算。
    """
    out = []
    text = answer or ""
    for m in _ADJUDICATION_RE.finditer(text):
        s_start = max([text.rfind(ch, 0, m.start()) for ch in _SENT_BOUND] or [-1]) + 1
        s_end = len(text)
        for idx in range(m.end(), len(text)):
            if text[idx] in _SENT_BOUND:
                s_end = idx + 1
                break
        sentence = text[s_start:s_end]
        before = sentence[: m.start() - s_start]
        after = sentence[m.end() - s_start:]
        if "？" in sentence or "?" in sentence:
            continue
        if _ADJ_NEG_RE.search(before):
            continue
        if _ADJ_QUESTION_RE.search(before + "|" + after):
            continue
        out.append({"phrase": m.group(0), "start": m.start()})
    return out


# ---------------------------------------------------------------------------
# 缺失（FR-16）
# ---------------------------------------------------------------------------

def _missing_warning(w: dict) -> bool:
    code = str(w.get("code") or "").upper()
    detail = str(w.get("detail") or "")
    if "MISSING" in code or "缺失" in detail or "未维护" in detail or "未记录" in detail \
            or "未返回" in detail or "未提供" in detail or "不补 0" in detail or "不补0" in detail:
        return True
    return bool(re.search(r"\bnull\b", detail, re.IGNORECASE))


def _warning_field(w: dict) -> str:
    detail = str(w.get("detail") or "")
    ids = re.findall(r"[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+", detail)
    if ids:
        return ids[0]
    fld = str(w.get("field") or "")
    last = re.split(r"[.\[\]]+", fld)[-1] if fld else ""
    if last and (re.search(r"[A-Za-z]", last) or "_" in last):
        return last
    return ""


def collect_gaps(valid_entries: list) -> list:
    """缺失清单（FR-24 验收："构造缺失字段进入缺失清单"）。

    来源两种：① 工具返回里的 null 叶子（含 value=null 的包装对象）；② warnings[] 里明说
    MISSING / null / 未维护 / 未记录 的缺失告警（如 standard_time_min）。
    """
    gaps = []
    seen = set()

    def add(tool: str, path: str, field: str, kind: str, extra: dict = None):
        key = (tool, path, field, kind)
        if key in seen:
            return
        seen.add(key)
        g = {"tool": tool, "path": path, "field": field or _last_field(path), "kind": kind}
        if extra:
            g.update(extra)
        gaps.append(g)

    def walk(node: Any, tool: str, path: str):
        if isinstance(node, dict):
            if _is_wrapper(node):
                if node.get("value") is None:
                    add(tool, path, _last_field(path), "null")
                return
            if "code" in node and ("detail" in node or "field" in node) and _missing_warning(node):
                add(tool, path, _warning_field(node), "warning",
                    {"code": str(node.get("code") or ""), "detail": str(node.get("detail") or "")[:300]})
            for k, v in node.items():
                if k in _SKIP_KEYS:
                    continue
                p = path + "." + k if path else k
                if v is None:
                    add(tool, p, k, "null")
                elif isinstance(v, (dict, list)):
                    walk(v, tool, p)
        elif isinstance(node, list):
            for i, v in enumerate(node):
                p = "%s[%d]" % (path, i)
                if v is None:
                    add(tool, p, "", "null")
                elif isinstance(v, (dict, list)):
                    walk(v, tool, p)

    for e in valid_entries or []:
        walk(e.get("data"), str(e.get("tool") or "tool"), "")
    return gaps


def _field_aliases(field: str) -> list:
    field = field or ""
    out = {field, field.lower()}
    snake = re.sub(r"(?<!^)(?=[A-Z])", "_", field).lower()
    out.add(snake)
    out.add(snake.replace("_", ""))
    for a in _FIELD_ALIASES.get(field, ()):
        out.add(a)
    # 别名可能以另一形态登记（如 standard_time_min vs standardTimeMin）
    for k, vals in _FIELD_ALIASES.items():
        if k.lower() == field.lower():
            out.update(vals)
    return [a for a in out if a and len(a) >= 2]


# ---------------------------------------------------------------------------
# 推断（FR-17）
# ---------------------------------------------------------------------------

def _split_paragraphs(answer: str) -> list:
    """按空行分段；纯 Markdown 标题行与其后正文合并为一段（标题里的“推断”不能脱离正文判无依据）。"""
    raw = [p.strip() for p in re.split(r"\n\s*\n", answer or "") if p.strip()]
    out, pending = [], ""
    for p in raw:
        lines = [x for x in p.splitlines() if x.strip()]
        heading = bool(lines) and all(x.lstrip().startswith("#") for x in lines)
        # 加粗小标题（如 "**四、推断段**"）也会被单独成段：同样并入其后正文，避免把标题里的“推断”当成无依据断言。
        if not heading and len(lines) == 1:
            s = lines[0].strip()
            heading = (s.startswith("**") and s.endswith("**") and "。" not in s and "：" not in s
                       and len(s) <= 60)
        if heading:
            pending = (pending + "\n" + p).strip()
            continue
        if pending:
            p = pending + "\n" + p
            pending = ""
        out.append(p)
    if pending:
        out.append(pending)
    return out


def _clause_bounds(text: str, start: int, end: int):
    cs = 0
    for m in _CLAUSE_SPLIT.finditer(text, 0, start):
        cs = m.end()
    m = _CLAUSE_SPLIT.search(text, end)
    ce = m.start() if m else len(text)
    return cs, ce


def find_inference_claims(answer: str) -> list:
    """找出需要标注的推断性表述（排除"不得推断/未推算/…不成立"等否定句）。"""
    out = []
    for pi, para in enumerate(_split_paragraphs(answer)):
        marked = "推断" in para
        basis = bool(_BASIS_RE.search(para))
        for m in _INFERENCE_TRIGGER.finditer(para):
            cs, ce = _clause_bounds(para, m.start(), m.end())
            clause = para[cs:ce]
            if any(w in clause for w in _NEG_WORDS):
                continue
            out.append({
                "paragraph": pi, "trigger": m.group(0), "clause": clause.strip()[:160],
                "marked": marked, "basis": basis,
                "excerpt": para.replace("\n", " ")[:240],
            })
    # 同一段多个触发词只留一条（避免重复计数）
    dedup = {}
    for x in out:
        dedup.setdefault(x["paragraph"], x)
    return [dedup[k] for k in sorted(dedup)]


# ---------------------------------------------------------------------------
# 主入口
# ---------------------------------------------------------------------------

def _violation(kind: str, raw: str, reason: str, context: str = "", **extra) -> dict:
    v = {"mentionId": None, "kind": kind, "raw": raw, "value": None, "unit": None,
         "line": None, "column": None, "section": None, "context": context[:240],
         "reason": reason, "candidateTotal": 0, "rejectedMatches": []}
    v.update(extra)
    return v


def evaluate_semantics(answer: str, valid_entries: list) -> dict:
    """对答案做 FR-15/16/17 的确定性检查；valid_entries 为 normalize_tool_entries 后的有效项。"""
    answer = answer or ""
    answer_lower = answer.lower()
    violations = []
    reasons = []

    def add_failure(v):
        violations.append(v)
        if v["reason"] not in reasons:
            reasons.append(v["reason"])

    # ---- FR-15 冲突 ----
    conflicts = collect_conflicts(valid_entries)
    conflict_results = []
    for c in conflicts:
        cv = _conflict_verdict(c, answer_lower)
        conflict_results.append(cv)
        # 只有答案触及该冲突的主题（subject 出现在答案里）时才要求披露：
        # 一张复合视图里常有多条与本问题无关的冲突，不能强迫每个窄问题都复述全部冲突。
        if cv["inScope"] and not cv["disclosed"]:
            add_failure(_violation(
                "conflict", c.get("subject") or c.get("topic") or "conflict",
                "conflict_not_disclosed",
                "冲突 %s / %s 未两侧并列披露（缺 %s）；sideA=%s；sideB=%s" % (
                    c.get("topic"), c.get("subject"), ",".join(cv["missing"]),
                    c.get("sideA"), c.get("sideB")),
                topic=c.get("topic"), subject=c.get("subject"), tool=c.get("tool"), path=c.get("path"),
            ))
    nonadj = any(w in answer for w in NON_ADJUDICATION_WORDS)
    in_scope_conflicts = [x for x in conflict_results if x["inScope"]]
    if in_scope_conflicts and not nonadj:
        for c in in_scope_conflicts:
            add_failure(_violation(
                "conflict", c.get("subject") or c.get("topic") or "conflict",
                "conflict_non_adjudication_not_stated",
                "冲突 %s / %s 未写明“并列呈现、不裁决”" % (c.get("topic"), c.get("subject")),
                topic=c.get("topic"), subject=c.get("subject"),
            ))
    adjudications = _find_adjudications(answer)
    for a in adjudications:
        add_failure(_violation(
            "conflict", a["phrase"], "conflict_adjudicated",
            "对冲突作了裁决式表述「%s」；应两侧并列、标注来源、不裁决" % a["phrase"],
        ))

    # ---- FR-16 缺失 ----
    gaps = collect_gaps(valid_entries)
    gap_fields = []
    for g in gaps:
        if g.get("field") and g["field"] not in gap_fields:
            gap_fields.append(g["field"])
    declared_words = [w for w in MISSING_WORDS if w in answer]
    declared = bool(declared_words)
    missing_fields_mentioned = []
    for f in gap_fields:
        if any(a in answer or a.lower() in answer_lower for a in _field_aliases(f)):
            missing_fields_mentioned.append(f)
    missing_undeclared = []
    if missing_fields_mentioned and not declared:
        missing_undeclared = list(missing_fields_mentioned)
        for f in missing_undeclared:
            add_failure(_violation(
                "missing", f, "missing_not_declared",
                "答案提到缺失字段 %s（工具返回为 null）但全文未声明缺失；应写“该字段未返回”，不得用 0/默认值填补" % f,
                field=f,
            ))

    # ---- FR-17 推断 ----
    inferences = find_inference_claims(answer)
    for inf in inferences:
        if not inf["marked"]:
            add_failure(_violation(
                "inference", inf["trigger"], "inference_unmarked",
                "推断性表述「%s」未在同一段显式标记为“推断”：%s" % (inf["trigger"], inf["excerpt"]),
                paragraph=inf["paragraph"],
            ))
        elif not inf["basis"]:
            add_failure(_violation(
                "inference", inf["trigger"], "inference_no_basis",
                "推断段落未写明“依据”：%s" % inf["excerpt"],
                paragraph=inf["paragraph"],
            ))

    passed = not violations
    return {
        "passed": passed,
        "reasons": reasons,
        "violations": violations,
        "gaps": gaps,
        "conflicts": {
            "total": len(conflict_results),
            "disclosed": sum(1 for x in conflict_results if x["disclosed"]),
            "inScope": len(in_scope_conflicts),
            "nonAdjudicationStated": nonadj,
            "items": conflict_results,
            "adjudications": adjudications,
        },
        "missing": {
            "gapCount": len(gaps),
            "gapFields": gap_fields,
            "declared": declared,
            "declarationWords": declared_words,
            "fieldsMentioned": missing_fields_mentioned,
            "undeclared": missing_undeclared,
        },
        "inference": {
            "claims": len(inferences),
            "items": inferences,
        },
    }
