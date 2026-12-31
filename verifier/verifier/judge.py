# -*- coding: utf-8 -*-
"""starPivot Verifier · 确定性比对（T24 / FR-24）。

输入：模型答案 + 本次对话的工具返回（一个或多个，含 composite 复合视图） + 本次注入的检索片段。
输出：通过 / 拦截判定、逐条 claim 的来源引用、失败明细与回灌重生成用的反馈。

判定规则（承接 T23 设计说明 §4「T24 接力约定」）：
  1. 没有任何有效工具返回 → 不得判通过（缺工具返回时不得判通过）；
  2. 答案里每个数字字符都必须被 mention 覆盖，否则拦截；
  3. 非 claim 角色（structural / path / metadata / task_ref）不要求来源；
  4. 公式常数（百分数换算 /100、×(1+…)、max(0,…)、1:1 比例）是算式结构而非业务数据，豁免、不生成引用；
  5. 数值 claim 允许的 match：exact_value（单位/百分比口径一致）、ratio_percent、text_value、
     length / group_count / sum（由返回确定性派生）、reference_value（检索原文同值）；
  6. 单据号 / 编码 claim 允许：string_equal、string_token、reference_text；
  7. 日期时间 claim 允许：date_equal、date_prefix、datetime_equal、time_equal、time_in_datetime、reference_temporal；
  8. 任一允许的候选命中即通过，按分值取主引用；否则失败并列出被拒的 match，供回灌重生成。

判定是确定性的：不调用模型、不写业务数据、不做单位换算、不替业务裁决。
"""
from __future__ import annotations

import json
import re
from collections import Counter
from typing import Any, Optional

from .extractor import extract_mentions
from .source_index import build_combined_source_index, build_reference_index
from .candidates import attach_candidates, TOP_K
from .semantics import evaluate_semantics

__all__ = ["judge_answer", "normalize_tool_entry", "normalize_tool_entries", "is_formula_constant",
           "ALLOWED_MATCHES", "MATCH_RULES_DOC"]

ALLOWED_MATCHES = {
    "number": ["exact_value", "text_value", "length", "group_count", "sum", "reference_value"],
    "percent": ["ratio_percent", "exact_value", "text_value", "reference_value"],
    "doc_no": ["string_equal", "string_token", "reference_text"],
    "code": ["string_equal", "string_token", "reference_text"],
    "date": ["date_equal", "date_prefix", "reference_temporal"],
    "datetime": ["datetime_equal", "reference_temporal"],
    "time": ["time_equal", "time_in_datetime", "reference_temporal"],
}

MATCH_RULES_DOC = {
    "number": "数值：exact_value/text_value 需单位兼容；length/group_count/sum 为返回数据的确定性派生；reference_value 需单位兼容",
    "percent": "百分比：ratio_percent（0..1 比值×100）；exact_value 仅单位 % 或字段名以 rate/ratio/percent/pct/proportion 结尾；text_value；reference_value 单位需为 %",
    "doc_no": "单据号：string_equal / string_token（长文本内完整 token）/ reference_text（检索原文）",
    "code": "编码：string_equal / string_token / reference_text",
    "date": "日期：date_equal / date_prefix / reference_temporal",
    "datetime": "日期时间：datetime_equal / reference_temporal",
    "time": "时刻：time_equal / time_in_datetime / reference_temporal",
}

_MATCH_PREF = {
    "exact_value": 0, "ratio_percent": 0, "string_equal": 0, "date_equal": 0, "datetime_equal": 0,
    "time_equal": 0, "time_in_datetime": 0,
    "length": 1, "group_count": 1, "date_prefix": 1, "string_token": 1,
    "sum": 2, "text_value": 2,
    "reference_value": 3, "reference_text": 3, "reference_temporal": 3,
}

_REASON_TEXT = {
    "no_tool_return": "本次没有取得任何有效工具返回，无法核对来源",
    "no_candidate": "工具返回与检索原文中都没有同值/同号候选",
    "no_allowed_match": "同值候选取自不允许的匹配方式或单位/口径不一致",
    "uncovered_digit": "数字未被任何抽取片段覆盖",
    "conflict_not_disclosed": "冲突未两侧并列披露（缺一侧的值/来源）",
    "conflict_non_adjudication_not_stated": "提到冲突但未写明“并列呈现、不裁决”",
    "conflict_adjudicated": "对冲突作了裁决（如“以…为准”）；应并列呈现、不裁决",
    "missing_not_declared": "缺失字段未声明缺失（应写“该字段未返回”）",
    "inference_unmarked": "推断性表述未在同一段显式标记为“推断”",
    "inference_no_basis": "推断性表述未写明依据",
}


# ---------------------------------------------------------------------------
# 工具返回规范化（兼容 MCP content 块 / Spring AI 序列化字符串 / 已解析对象）
# ---------------------------------------------------------------------------

def _try_parse_json(text: Any):
    if not isinstance(text, str):
        return None, False
    stripped = text.strip()
    if not stripped:
        return None, False
    try:
        return json.loads(stripped), True
    except (ValueError, TypeError):
        return None, False


def _unwrap_mcp_content(value: Any):
    """把 MCP tools/call 的 content 块数组还原为业务 JSON；返回 (data, error)。"""
    if isinstance(value, dict):
        keys = set(value.keys())
        if isinstance(value.get("structuredContent"), (dict, list)):
            return value["structuredContent"], None
        if "content" in value and isinstance(value.get("content"), list) \
                and keys <= {"content", "isError", "structuredContent", "_meta", "meta"}:
            if value.get("isError") is True:
                return None, "工具返回 isError=true"
            return _unwrap_mcp_content(value["content"])
        return value, None
    if isinstance(value, list):
        if not value:
            return value, None
        blocks = [b for b in value if isinstance(b, dict)]
        if len(blocks) == len(value) and any(isinstance(b.get("text"), str) for b in blocks) \
                and all(("text" in b or "type" in b) for b in blocks):
            for block in blocks:
                if block.get("type") not in (None, "text"):
                    continue
                txt = block.get("text")
                if not isinstance(txt, str):
                    continue
                parsed, ok = _try_parse_json(txt)
                if ok and isinstance(parsed, (dict, list)):
                    return _unwrap_mcp_content(parsed)
            return None, "工具返回的文本不是结构化 JSON"
        return value, None
    return None, "工具返回不是对象或数组"


def normalize_tool_entry(entry: dict, default_name: str = "tool") -> dict:
    """规范一条工具调用记录：{tool, input, result|output, error} → {tool, input, data, error, valid}。"""
    name = entry.get("tool") or entry.get("name") or default_name
    raw = entry.get("result")
    if raw is None and entry.get("output") is not None:
        raw = entry.get("output")
    error = entry.get("error")
    if error:
        return {"tool": name, "input": entry.get("input"), "data": None, "error": str(error), "valid": False}
    if raw is None:
        return {"tool": name, "input": entry.get("input"), "data": None, "error": "工具没有返回内容", "valid": False}
    if isinstance(raw, str):
        parsed, ok = _try_parse_json(raw)
        if not ok:
            return {"tool": name, "input": entry.get("input"), "data": None,
                    "error": "工具返回不是合法 JSON", "valid": False}
        raw = parsed
    data, err = _unwrap_mcp_content(raw)
    if err is not None:
        return {"tool": name, "input": entry.get("input"), "data": None, "error": err, "valid": False}
    return {"tool": name, "input": entry.get("input"), "data": data, "error": None, "valid": True}


def normalize_tool_entries(tools: Any) -> list:
    out = []
    for i, entry in enumerate(tools or []):
        if isinstance(entry, dict):
            out.append(normalize_tool_entry(entry, "tool#%d" % (i + 1)))
        else:
            out.append({"tool": "tool#%d" % (i + 1), "input": None, "data": None,
                        "error": "工具调用记录不是对象", "valid": False})
    return out


# ---------------------------------------------------------------------------
# 公式常数识别（答案文本上的确定性语法规则，不改 T23 抽取结果）
# ---------------------------------------------------------------------------

def is_formula_constant(answer: str, m) -> Optional[str]:
    """判断 mention 是否是算式模板里的常数而非业务数据；是则返回原因键。"""
    if m.kind not in ("number", "percent"):
        return None
    val = m.value
    if not isinstance(val, (int, float)):
        return None
    raw = (m.raw or "").strip()
    if re.fullmatch(r"\d+", raw) is None:
        return None  # 只豁免整数写法（100 / 1 / 0），小数一律按数据核
    before = answer[:m.start]
    after = answer[m.end:]
    fv = float(val)
    if fv == 100.0 and re.search(r"[/÷×*]\s*$", before):
        return "percent_scale_constant"
    if fv == 1.0 and re.search(r"[(（]\s*$", before) and re.match(r"\s*[+＋]\s*", after):
        return "unit_factor_constant"
    if fv == 0.0 and re.search(r"(?:max|min|MAX|MIN)\s*\(\s*$", before) and re.match(r"\s*[,，]", after):
        return "boundary_constant"
    if fv == 1.0 and (re.match(r"\s*[:：]\s*1(?![\d.])", after)
                      or re.search(r"(?<![\d.])1\s*[:：]\s*$", before)):
        return "ratio_constant"
    return None


# ---------------------------------------------------------------------------
# 匹配类型判定
# ---------------------------------------------------------------------------

def _unit_compatible(m, cand: dict) -> bool:
    mu = (m.unit or "").strip()
    cu = (cand.get("unit") or "").strip()
    if not mu or not cu:
        return True
    return mu.upper().replace("％", "%") == cu.upper().replace("％", "%")


def _path_key(path: Any) -> str:
    if not path:
        return ""
    last = str(path).split(".")[-1]
    last = re.sub(r"\[.*$", "", last)
    return last.lower()


def _candidate_allowed(m, cand: dict) -> bool:
    mt = cand.get("match") or ""
    if m.kind == "number":
        if mt in ("exact_value", "text_value"):
            return _unit_compatible(m, cand)
        if mt in ("length", "group_count"):
            return True
        if mt == "sum":
            return _unit_compatible(m, cand)
        if mt == "reference_value":
            return _unit_compatible(m, cand)
        return False
    if m.kind == "percent":
        if mt == "ratio_percent":
            return True
        if mt == "exact_value":
            if (cand.get("unit") or "").strip() in ("%", "％"):
                return True
            # 仅以 percent points 存储的 rate/percent/pct 字段可按同值命中；
            # completionRatio=1 这类 0..1 比值必须走 ratio_percent（×100），不能当 1%。
            return bool(re.search(r"(?:rate|percent|pct)$", _path_key(cand.get("path"))))
        if mt == "text_value":
            return (cand.get("unit") or "").strip() in ("", "%", "％")
        if mt == "reference_value":
            return (cand.get("unit") or "").strip() in ("", "%", "％")
        return False
    if m.kind in ("doc_no", "code"):
        return mt in ("string_equal", "string_token", "reference_text")
    if m.kind in ("date", "datetime", "time"):
        return mt in ("date_equal", "datetime_equal", "time_equal", "time_in_datetime",
                      "date_prefix", "reference_temporal")
    return False


def _citation_sort_key(c: dict):
    return (-float(c.get("score", 0.0)), _MATCH_PREF.get(c.get("match"), 9),
            str(c.get("tool") or c.get("document") or ""), str(c.get("path") or ""))


def _citation(m, c: dict) -> dict:
    cit = {
        "mentionId": m.id, "kind": m.kind, "raw": m.raw,
        "value": m.value if m.kind in ("number", "percent") else m.normalized,
        "unit": m.unit, "match": c.get("match"), "score": c.get("score"),
        "sourceKind": c.get("kind"), "sourceValue": c.get("value"), "path": c.get("path"),
    }
    if c.get("kind") == "reference":
        cit["document"] = c.get("document")
    else:
        cit["tool"] = c.get("tool")
        if c.get("kind") == "derived":
            cit["derived"] = True
    return cit


def _failure(m, reason: str, candidate_total: int, rejected_matches: list) -> dict:
    return {
        "mentionId": m.id, "kind": m.kind, "raw": m.raw,
        "value": m.value if m.kind in ("number", "percent") else m.normalized,
        "normalized": m.normalized, "unit": m.unit, "role": m.role,
        "line": m.line, "column": m.column, "section": m.section,
        "context": m.context, "reason": reason,
        "candidateTotal": candidate_total, "rejectedMatches": rejected_matches,
    }


def _build_feedback(failures: list, reasons: list, answer: str) -> dict:
    blocked = []
    for f in failures:
        if f.get("reason") == "uncovered_digit":
            blocked.append({"mentionId": None, "raw": f.get("raw"), "kind": "digit",
                            "reason": "uncovered_digit", "context": (f.get("context") or "")[:140]})
        else:
            blocked.append({"mentionId": f.get("mentionId"), "raw": f.get("raw"), "kind": f.get("kind"),
                            "value": f.get("value"), "unit": f.get("unit"), "line": f.get("line"),
                            "context": (f.get("context") or "")[:140], "reason": f.get("reason"),
                            "candidateTotal": f.get("candidateTotal", 0)})
    lines = []
    for i, b in enumerate(blocked[:40], start=1):
        if b.get("kind") == "digit":
            lines.append("%d. 未覆盖数字 %r（上下文：%s）" % (i, b.get("raw"), b.get("context") or ""))
        else:
            label = {"number": "数值", "percent": "百分比", "doc_no": "单据号", "code": "编码",
                     "date": "日期", "datetime": "日期时间", "time": "时刻"}.get(b.get("kind"), b.get("kind"))
            label = {"conflict": "冲突", "missing": "缺失字段", "inference": "推断"}.get(b.get("kind"), label)
            line_no = b.get("line") if b.get("line") is not None else "-"
            lines.append("%d. 「%s」（%s，第 %s 行，上下文：%s）；原因：%s" % (
                i, b.get("raw"), label, line_no, b.get("context") or "",
                _REASON_TEXT.get(b.get("reason"), b.get("reason"))))
    if len(blocked) > 40:
        lines.append("……另有 %d 项同类未通过项。" % (len(blocked) - 40))
    if "no_tool_return" in (reasons or []):
        lines.append("本次没有取得任何有效的工具返回，无法核对业务数值；不得给出无来源的业务数值或结论。")
    if not (answer or "").strip():
        lines.append("上一次回答为空。")
    header = ("上一次回答未通过 starPivot 输出校验（FR-24 / FR-15 / FR-16 / FR-17）："
              "下列项未满足来源或冲突/缺失/推断呈现要求：")
    instruction = (
        "请仅依据本次已获得的工具返回和 <Reference> 原文重新生成一份完整回答：\n"
        "- 只能使用工具返回字段或检索原文中确实出现过的数值、单据号、日期与编码，不得编造、猜测，不得把推算值写成事实；\n"
        "- 工具返回或检索原文中没有的字段，明确写“该字段未返回”，不得用 0 或默认值填补；\n"
        "- 工具返回的 conflicts[]（或同一事实多来源不一致）必须把两侧的值/结论与来源并列写出，并写明“并列呈现、不裁决”；不得只写一侧、择一、取平均或说以某系统为准；\n"
        "- 任何推断性表述必须在同一段显式标注“推断”并写明“依据”（所依据的已返回字段/原文）；没有依据就不要推断；\n"
        "- 保持结论、明细、来源三段结构，来源段标注对应的工具/字段路径或文档标识；\n"
        "- 不要复述或解释校验过程，不要提及上一版草稿，直接输出修正后的完整回答。"
    )
    text = header + "\n" + "\n".join(lines) + "\n\n" + instruction
    return {"blockedCount": len(blocked), "blockedMentions": blocked,
            "reasons": list(reasons or []), "text": text}


# ---------------------------------------------------------------------------
# 主判定入口
# ---------------------------------------------------------------------------

def judge_answer(answer: str, tools: Any = None, references: Any = None,
                 top_k: int = TOP_K, source: str = "run", check_semantics: bool = False) -> dict:
    """对一份模型答案做确定性来源校验，返回可 JSON 序列化的 verdict。"""
    answer = answer or ""
    entries = normalize_tool_entries(tools or [])
    valid = [e for e in entries if e["valid"]]
    ref_list = list(references or [])
    mentions = []
    diag = {"all_digits": 0, "covered_digits": 0, "uncovered_digit_count": 0, "uncovered": [],
            "homoglyphs_folded": 0}
    if answer.strip():
        mentions, diag = extract_mentions(answer)
        if valid:
            idx = build_combined_source_index(source, [(e["tool"], e["data"]) for e in valid])
            refs = build_reference_index(ref_list)
            # 判定不依赖启发式 top5 截断：候选全量参与「允许的 match」筛选，避免正确来源字段因排序靠后漏判；
            # verdict.citations 仍只保留每条 claim 的主引用（分值最高且允许的候选）。
            attach_candidates(mentions, idx, refs, top_k=max(int(top_k), 64))
        else:
            for m in mentions:
                m.candidates = []
                m.candidate_total = 0
                if m.role in ("structural", "path", "metadata") or m.code_type == "task":
                    m.candidate_status = "not_required"
                else:
                    m.candidate_status = "unresolved"

    citations = []
    failures = []
    exemptions = []
    by_kind = Counter()
    required = matched = 0
    exempt_formula = exempt_nonclaim = 0
    for m in mentions:
        if m.role != "claim" or m.code_type == "task":
            exempt_nonclaim += 1
            exemptions.append({"mentionId": m.id, "raw": m.raw, "kind": m.kind,
                               "reason": m.role if m.role != "claim" else "task_ref"})
            continue
        # 内部需求/计划/风险条目编号（FR-24、AC-07、NFR-01、Q7、R-07、G3.5 等）是文档引用，不是业务单据；
        # 不要求也不能拿工具返回字段去匹配。
        if m.kind in ("code", "doc_no") and re.match(
                r"^(?:(?:FR|AC|NFR|R|T)-\d+(?:[.\-]\d+)*|[QG]\d+(?:\.\d+)*)$",
                (m.normalized or m.raw or "").strip(), re.IGNORECASE):
            exempt_nonclaim += 1
            exemptions.append({"mentionId": m.id, "raw": m.raw, "kind": m.kind,
                               "reason": "internal_reference"})
            continue
        formula = is_formula_constant(answer, m) if m.kind in ("number", "percent") else None
        if formula:
            exempt_formula += 1
            exemptions.append({"mentionId": m.id, "raw": m.raw, "kind": m.kind,
                               "reason": "formula_constant", "formula": formula})
            continue
        required += 1
        by_kind[m.kind] += 1
        if not valid:
            failures.append(_failure(m, "no_tool_return", m.candidate_total, []))
            continue
        allowed = [c for c in m.candidates if _candidate_allowed(m, c)]
        if allowed:
            best = sorted(allowed, key=_citation_sort_key)[0]
            citations.append(_citation(m, best))
            matched += 1
        else:
            rejected = sorted({c.get("match", "") for c in m.candidates if c.get("match")})
            reason = "no_allowed_match" if m.candidates else "no_candidate"
            failures.append(_failure(m, reason, m.candidate_total, rejected))

    if diag["uncovered_digit_count"] > 0:
        for u in diag["uncovered"]:
            failures.append({"mentionId": None, "kind": "digit", "raw": u.get("char"),
                             "pos": u.get("pos"), "context": u.get("context"),
                             "reason": "uncovered_digit"})

    # T25 / FR-15/16/17：冲突并列、缺失声明、推断标记。T24 的纯数值比对默认行为不变，
    # 生产链路（guard / CLI judge）与 T25 验收以 check_semantics=True 启用。
    semantic = evaluate_semantics(answer, valid)
    if check_semantics and not semantic["passed"]:
        for v in semantic["violations"]:
            if all(v != f for f in failures):
                failures.append(v)

    reasons = []
    if not answer.strip():
        reasons.append("empty_answer")
        failures.append({"mentionId": None, "kind": "answer", "raw": "", "reason": "empty_answer",
                         "context": ""})
    if not valid:
        reasons.append("no_tool_return")
    if diag["uncovered_digit_count"] > 0:
        reasons.append("uncovered_digits")
    if any(f.get("reason") in ("no_candidate", "no_allowed_match") for f in failures):
        reasons.append("unsourced_claims")
    if check_semantics:
        for r in semantic["reasons"]:
            if r not in reasons:
                reasons.append(r)
    passed = not reasons
    verdict = {
        "passed": passed,
        "status": "passed" if passed else "blocked",
        "reasons": reasons,
        "summary": {
            "mentions": len(mentions),
            "claimRole": sum(1 for m in mentions if m.role == "claim" and m.code_type != "task"),
            "requiredClaims": required, "matched": matched, "failed": required - matched,
            "exemptFormula": exempt_formula, "exemptNonClaim": exempt_nonclaim,
            "citations": len(citations), "uncoveredDigits": diag["uncovered_digit_count"],
            "validTools": len(valid), "toolEntries": len(entries),
            "toolErrors": len([e for e in entries if not e["valid"]]),
            "references": len(ref_list), "byKind": dict(sorted(by_kind.items())),
            "semanticPassed": semantic["passed"],
            "conflictTotal": semantic["conflicts"]["total"],
            "conflictDisclosed": semantic["conflicts"]["disclosed"],
            "gaps": semantic["missing"]["gapCount"],
            "inferenceClaims": semantic["inference"]["claims"],
        },
        "diagnostics": diag,
        "failures": failures,
        "citations": citations,
        "exemptions": exemptions,
        "gaps": semantic["gaps"],
        "semantic": semantic,
        "source": {
            "tools": [e["tool"] for e in valid],
            "toolErrors": [{"tool": e["tool"], "error": e["error"]} for e in entries if not e["valid"]],
            "referenceDocuments": [d.get("documentName") or d.get("document") or ("segment-%d" % i)
                                   for i, d in enumerate(ref_list)],
        },
        "feedback": _build_feedback(failures, reasons, answer),
    }
    return verdict
