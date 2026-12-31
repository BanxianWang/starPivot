# -*- coding: utf-8 -*-
"""starPivot Verifier · 校验 → 重生成一次 → 仍失败降级为表格（T24 / FR-24）。

编排契约（与 Java 基座解耦的纯 Python 实现）：
  - 第一次判定通过：原样输出模型答案（status=verified）；
  - 第一次拦截：把失败项与指令作为 feedback 交给 regenerate 回调，最多重生成一次；
    regenerate 返回新的答案（可同时给出新的工具返回/检索片段，对应基座重生成时重新调工具）；
  - 第二次判定通过：输出重生成后的答案（status=verified_after_regeneration）；
  - 第二次仍失败 / 重生成不可用或异常：输出由工具返回确定性渲染的结构化表格（status=degraded），
    绝不输出被拦截的模型答案。
"""
from __future__ import annotations

from typing import Any, Callable, Optional

from .judge import judge_answer
from .degrade import render_degraded_content, DEFAULT_NOTICE, NOTICE_REGEN_UNAVAILABLE

__all__ = ["verify_with_regeneration", "DEFAULT_NOTICE", "NOTICE_REGEN_UNAVAILABLE"]

MAX_REGENERATIONS = 1  # FR-24：失败只重生成一次


def _brief(verdict: dict) -> dict:
    return {
        "passed": verdict.get("passed"),
        "status": verdict.get("status"),
        "reasons": verdict.get("reasons"),
        "summary": verdict.get("summary"),
        "failures": [
            {"mentionId": f.get("mentionId"), "kind": f.get("kind"), "raw": f.get("raw"),
             "line": f.get("line"), "context": (f.get("context") or "")[:120],
             "reason": f.get("reason"), "rejectedMatches": f.get("rejectedMatches")}
            for f in (verdict.get("failures") or [])
        ],
    }


def verify_with_regeneration(answer: str, tools: Any = None, references: Any = None,
                             regenerate: Optional[Callable[[dict], Any]] = None,
                             max_regenerations: int = MAX_REGENERATIONS,
                             notice: str = None) -> dict:
    """执行「比对 →（失败）重生成一次 →（仍失败）降级为表格」。

    regenerate(feedback) 返回值：
      - str：重生成后的完整答案，沿用原工具返回与检索片段；
      - dict：{"answer": str, "tools"?: [...], "references"?: [...]}，可携带重生成时重新取回的证据。
    返回 dict 可 JSON 序列化，含 status/degraded/content/attempts/firstVerdict/finalVerdict/
    regenerationFeedback/degradation 等字段。
    """
    answer = answer or ""
    tools = list(tools or [])
    references = list(references or [])
    max_regenerations = max(0, min(int(max_regenerations or 0), MAX_REGENERATIONS))

    # T25：生产链路同时启用 FR-15/16/17 语义完整性检查（冲突并列、缺失声明、推断标记）。
    first = judge_answer(answer, tools, references, check_semantics=True)
    result = {
        "status": "verified",
        "degraded": False,
        "content": answer,
        "attempts": 1,
        "regenerated": False,
        "maxRegenerations": max_regenerations,
        "regenerationFeedback": None,
        "firstVerdict": first,
        "finalVerdict": first,
        "degradation": None,
    }
    if first["passed"]:
        return result

    feedback = first.get("feedback") or {}
    if max_regenerations < 1 or regenerate is None:
        return _degrade(result, first, tools, references, notice, "regeneration_unavailable", None)

    try:
        regen = regenerate(feedback)
    except Exception as err:  # noqa: BLE001 - 重生成失败即走安全降级
        return _degrade(result, first, tools, references, notice, "regeneration_error", str(err))

    if isinstance(regen, str):
        regen_answer, regen_tools, regen_refs = regen, tools, references
    elif isinstance(regen, dict):
        regen_answer = regen.get("answer") or ""
        regen_tools = list(regen["tools"]) if regen.get("tools") is not None else tools
        regen_refs = list(regen["references"]) if regen.get("references") is not None else references
    else:
        return _degrade(result, first, tools, references, notice, "regeneration_error",
                        "regenerate 回调必须返回字符串或对象")

    result["regenerated"] = True
    result["regenerationFeedback"] = feedback
    result["attempts"] = 2
    second = judge_answer(regen_answer, regen_tools, regen_refs, check_semantics=True)
    result["finalVerdict"] = second
    if second["passed"]:
        result["status"] = "verified_after_regeneration"
        result["content"] = regen_answer
        return result
    return _degrade(result, second, regen_tools, regen_refs, notice, "second_verification_failed", None)


def _degrade(result: dict, final_verdict: dict, tools: list, references: list,
             notice: Optional[str], reason: str, error: Optional[str]) -> dict:
    if notice:
        text_notice = notice
    elif reason == "second_verification_failed":
        text_notice = DEFAULT_NOTICE
    else:
        text_notice = NOTICE_REGEN_UNAVAILABLE
    content = render_degraded_content(tools, references, notice=text_notice, reason=reason)
    result.update({
        "status": "degraded",
        "degraded": True,
        "content": content,
        "attempts": result.get("attempts", 1),
        "finalVerdict": final_verdict,
        "degradation": {
            "reason": reason,
            "error": error,
            "failedMentions": _brief(final_verdict).get("failures") or [],
            "tableToolEntries": len(tools or []),
            "verdictReasons": final_verdict.get("reasons"),
        },
    })
    return result
