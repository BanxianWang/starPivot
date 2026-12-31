# -*- coding: utf-8 -*-
"""T23/T24 流水线：抽取 → 来源索引 → 候选匹配（T23）；确定性比对 → 判定（T24）；表格降级。"""
from __future__ import annotations

import datetime
from collections import Counter

from .extractor import extract_mentions
from .source_index import build_source_index, build_reference_index
from .candidates import attach_candidates, TOP_K
from .judge import judge_answer
from .degrade import render_degraded_content, DEFAULT_NOTICE
from .dataset import build_dataset
from .profile import build_profile
from .plan import validate_report_plan, plan_fingerprint, fallback_report_plan, build_plan_result
from .dashboard import (validate_dashboard_plan, dashboard_plan_fingerprint,
                        fallback_dashboard_plan, build_dashboard_plan_result)

__all__ = ["extract_scenario", "extract_corpus", "judge_payload", "degrade_payload",
           "dataset_payload", "profile_payload", "validate_plan_payload", "plan_result_payload",
           "validate_dashboard_plan_payload", "dashboard_plan_result_payload"]


def _summary(mentions):
    by_kind = Counter()
    by_role = Counter()
    by_code_type = Counter()
    for m in mentions:
        by_kind[m.kind] += 1
        by_role[m.role] += 1
        if m.code_type:
            by_code_type[m.code_type] += 1
    return {
        "byKind": dict(sorted(by_kind.items())),
        "byRole": dict(sorted(by_role.items())),
        "byCodeType": dict(sorted(by_code_type.items())),
    }


def extract_scenario(scenario_key: str, rec: dict, top_k: int = TOP_K) -> dict:
    """rec 需含 answer / sourceTool / result / segments（可缺）。返回可 JSON 序列化的结果。"""
    answer = rec.get("answer") or ""
    mentions, diag = extract_mentions(answer)
    idx = build_source_index(scenario_key, rec.get("sourceTool") or "", rec.get("result") or {})
    refs = build_reference_index(rec.get("segments") or [])
    stats = attach_candidates(mentions, idx, refs, top_k=top_k)
    return {
        "scenario": scenario_key,
        "role": rec.get("role"),
        "question": rec.get("question"),
        "answerLength": len(answer),
        "sourceTool": rec.get("sourceTool"),
        "arguments": rec.get("arguments"),
        "diagnostics": diag,
        "stats": stats,
        "summary": _summary(mentions),
        "mentions": [m.to_dict() for m in mentions],
    }


def extract_corpus(corpus: dict, top_k: int = TOP_K, only=None) -> dict:
    """corpus = 文档/AI脚本/documents/t23-verifier/t23_sources_20261221.json 的结构。"""
    scenarios = {}
    total_mentions = total_claims = total_covered = total_unresolved = 0
    all_digits = covered_digits = 0
    for key, rec in (corpus.get("scenarios") or {}).items():
        if only and key not in only:
            continue
        out = extract_scenario(key, rec, top_k=top_k)
        scenarios[key] = out
        total_mentions += out["stats"]["mentions"]
        total_claims += out["stats"]["claim"]
        total_covered += out["stats"]["covered"]
        total_unresolved += out["stats"]["unresolved"]
        all_digits += out["diagnostics"]["all_digits"]
        covered_digits += out["diagnostics"]["covered_digits"]
    return {
        "generatedAt": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
        "module": "T23 Verifier 设计 + 数值抽取",
        "corpus": corpus.get("answerSource"),
        "topK": top_k,
        "scenarios": scenarios,
        "total": {
            "mentions": total_mentions, "claim": total_claims,
            "covered": total_covered, "unresolved": total_unresolved,
            "allDigits": all_digits, "coveredDigits": covered_digits,
        },
    }


def _read_payload(path):
    import json
    import sys
    if path == "-":
        data = sys.stdin.buffer.read().decode("utf-8")
    else:
        with open(path, "r", encoding="utf-8") as fh:
            data = fh.read()
    return json.loads(data or "{}")


def _write_json(obj, path):
    import json
    import sys
    text = json.dumps(obj, ensure_ascii=False, indent=1)
    if path == "-":
        sys.stdout.buffer.write((text + "\n").encode("utf-8"))
        sys.stdout.buffer.flush()
    else:
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text)


def judge_payload(payload: dict) -> dict:
    """T24 judge 的 payload：{answer, tools|toolResults:[{tool,result|output,error}], references|segments}。"""
    answer = payload.get("answer") if "answer" in payload else payload.get("content", "")
    tools = payload.get("tools") if payload.get("tools") is not None else payload.get("toolResults")
    refs = payload.get("references") if payload.get("references") is not None else payload.get("segments")
    # CLI 是 Java 生产链路入口：启用 T25 的 FR-15/16/17 语义完整性检查。
    return judge_answer(answer or "", tools, refs, check_semantics=True)


def degrade_payload(payload: dict, notice=None) -> dict:
    tools = payload.get("tools") if payload.get("tools") is not None else payload.get("toolResults")
    refs = payload.get("references") if payload.get("references") is not None else payload.get("segments")
    content = render_degraded_content(tools, refs, notice=notice or DEFAULT_NOTICE)
    return {"format": "markdown", "content": content}


def dataset_payload(payload: dict) -> dict:
    """T53 dataset CLI：已校验工具返回 → ValidatedDataset v1.0（不调用模型、不取新数据）。"""
    tools = payload.get("tools") if payload.get("tools") is not None else payload.get("toolResults")
    return build_dataset(payload.get("turnId", ""), tools or [],
                         validated_at=payload.get("validatedAt"),
                         validation_mode=payload.get("validationMode"))


def profile_payload(payload: dict) -> dict:
    """T54 profile CLI：ValidatedDataset v1.0 → DataShapeProfile v1.0（确定性）。"""
    dataset = payload.get("dataset")
    if not isinstance(dataset, dict):
        raise ValueError("profile payload requires dataset object")
    return build_profile(dataset)


def validate_plan_payload(payload: dict) -> dict:
    """T54 validate-plan CLI：ReportPresentation v1.1 纯引用/形态/布局校验。

    payload: {dataset, profile, plan}；返回 {valid, errors, planFingerprint}。
    不调用模型、不查库、不改写方案或数据。
    """
    dataset = payload.get("dataset")
    profile = payload.get("profile")
    if not isinstance(dataset, dict) or not isinstance(profile, dict):
        raise ValueError("validate-plan payload requires dataset and profile objects")
    plan = payload.get("plan")
    return validate_report_plan(plan, dataset, profile)


def plan_result_payload(payload: dict) -> dict:
    """T54 plan-result CLI：数据集 + 画像 + AI 方案/校验错误 + 生成配置 → AdaptiveResult v1.1。"""
    dataset = payload.get("dataset")
    profile = payload.get("profile")
    if not isinstance(dataset, dict) or (profile is not None and not isinstance(profile, dict)):
        raise ValueError("plan-result payload requires dataset object and optional profile object")
    return build_plan_result(dataset, profile, payload.get("plan"), payload.get("errors") or [],
                             payload.get("generation") or {})


def validate_dashboard_plan_payload(payload: dict) -> dict:
    """T57 validate-dashboard-plan CLI：DashboardPresentation v1.0 纯引用/形态/栅格校验。"""
    dataset = payload.get("dataset")
    profile = payload.get("profile")
    if not isinstance(dataset, dict) or not isinstance(profile, dict):
        raise ValueError("validate-dashboard-plan payload requires dataset and profile objects")
    return validate_dashboard_plan(payload.get("plan"), dataset, profile)


def dashboard_plan_result_payload(payload: dict) -> dict:
    """T57 dashboard-plan-result CLI：数据集 + 画像 + 看板方案/校验错误 + 生成配置 → AdaptiveResult v1.1(chart)。"""
    dataset = payload.get("dataset")
    profile = payload.get("profile")
    if not isinstance(dataset, dict) or (profile is not None and not isinstance(profile, dict)):
        raise ValueError("dashboard-plan-result payload requires dataset object and optional profile object")
    return build_dashboard_plan_result(dataset, profile, payload.get("plan"),
                                      payload.get("errors") or [], payload.get("generation") or {})


def main(argv=None):
    import argparse
    import json
    import sys

    for _stream in (sys.stdout, sys.stderr):
        try:
            _stream.reconfigure(encoding="utf-8")
        except Exception:
            pass
    parser = argparse.ArgumentParser(prog="python -m verifier",
                                     description="starPivot Verifier · 数值抽取 · 确定性比对 · 表格降级")
    sub = parser.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("extract", help="对 T23 来源语料逐个场景抽取并附候选")
    p.add_argument("--corpus", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--top-k", type=int, default=TOP_K)
    p.add_argument("--scenario", action="append", help="只跑指定场景（可多次）")
    pj = sub.add_parser("judge", help="T24 确定性比对：答案 + 工具返回 + 检索片段 → 判定/引用/失败反馈")
    pj.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pj.add_argument("--out", default="-", help="verdict JSON 输出；- 表示 stdout")
    pd = sub.add_parser("degrade", help="T24 降级：工具返回 → 结构化表格 Markdown")
    pd.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pd.add_argument("--out", default="-", help="JSON 输出；- 表示 stdout")
    pd.add_argument("--notice", default=None)
    pds = sub.add_parser("dataset", help="T53 同源绑定：已校验工具返回 → ValidatedDataset v1.0")
    pds.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pds.add_argument("--out", default="-", help="dataset JSON 输出；- 表示 stdout")
    pp = sub.add_parser("profile", help="T54 数据形态画像：ValidatedDataset v1.0 → DataShapeProfile v1.0")
    pp.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pp.add_argument("--out", default="-", help="profile JSON 输出；- 表示 stdout")
    pv = sub.add_parser("validate-plan", help="T54 呈现方案校验：ReportPresentation v1.1 纯引用/形态/布局")
    pv.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pv.add_argument("--out", default="-", help="校验结果 JSON 输出；- 表示 stdout")
    pr = sub.add_parser("plan-result", help="T54 组装 AdaptiveResult v1.1（合法方案或确定性降级）")
    pr.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pr.add_argument("--out", default="-", help="AdaptiveResult JSON 输出；- 表示 stdout")
    pvd = sub.add_parser("validate-dashboard-plan", help="T57 看板方案校验：DashboardPresentation v1.0 纯引用/形态/栅格")
    pvd.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    pvd.add_argument("--out", default="-", help="校验结果 JSON 输出；- 表示 stdout")
    prd = sub.add_parser("dashboard-plan-result", help="T57 组装 AdaptiveResult v1.1 kind=chart（合法看板方案或确定性降级）")
    prd.add_argument("--input", default="-", help="payload JSON 文件；- 表示 stdin")
    prd.add_argument("--out", default="-", help="AdaptiveResult JSON 输出；- 表示 stdout")
    args = parser.parse_args(argv)

    if args.cmd == "extract":
        with open(args.corpus, "r", encoding="utf-8") as fh:
            corpus = json.load(fh)
        result = extract_corpus(corpus, top_k=args.top_k, only=args.scenario)
        with open(args.out, "w", encoding="utf-8") as fh:
            json.dump(result, fh, ensure_ascii=False, indent=1)
        t = result["total"]
        print("T23 extract: scenarios=%d mentions=%d claim=%d covered=%d unresolved=%d digits=%d/%d" % (
            len(result["scenarios"]), t["mentions"], t["claim"], t["covered"], t["unresolved"],
            t["coveredDigits"], t["allDigits"]))
        print("written:", args.out)
        return 0
    if args.cmd == "judge":
        payload = _read_payload(args.input)
        verdict = judge_payload(payload)
        _write_json(verdict, args.out)
        s = verdict.get("summary", {})
        print("T24 judge: %s reasons=%s required=%d matched=%d failed=%d citations=%d" % (
            verdict.get("status"), verdict.get("reasons"), s.get("requiredClaims", 0),
            s.get("matched", 0), s.get("failed", 0), s.get("citations", 0)), file=sys.stderr)
        return 0
    if args.cmd == "degrade":
        payload = _read_payload(args.input)
        result = degrade_payload(payload, notice=args.notice)
        _write_json(result, args.out)
        print("T24 degrade: format=%s chars=%d" % (result["format"], len(result["content"])), file=sys.stderr)
        return 0
    if args.cmd == "dataset":
        payload = _read_payload(args.input)
        result = dataset_payload(payload)
        _write_json(result, args.out)
        print("T53 dataset: status=%s rows=%d cols=%d fingerprint=%s" % (
            result.get("status"), result.get("rowCount", 0), result.get("columnCount", 0),
            (result.get("dataRef") or {}).get("datasetFingerprint")), file=sys.stderr)
        return 0
    if args.cmd == "profile":
        payload = _read_payload(args.input)
        result = profile_payload(payload)
        _write_json(result, args.out)
        print("T54 profile: rows=%d cols=%d forms=%s profileId=%s" % (
            result.get("rowCount", 0), result.get("columnCount", 0),
            result.get("suggestedReportForms"), result.get("profileId")), file=sys.stderr)
        return 0
    if args.cmd == "validate-plan":
        payload = _read_payload(args.input)
        result = validate_plan_payload(payload)
        _write_json(result, args.out)
        print("T54 validate-plan: valid=%s errors=%d fingerprint=%s" % (
            result.get("valid"), len(result.get("errors") or []),
            result.get("planFingerprint")), file=sys.stderr)
        return 0
    if args.cmd == "plan-result":
        payload = _read_payload(args.input)
        result = plan_result_payload(payload)
        _write_json(result, args.out)
        print("T54 plan-result: status=%s stage=%s presentation=%s planFingerprint=%s" % (
            result.get("status"), (result.get("generation") or {}).get("stage"),
            result.get("presentation") is not None,
            (result.get("generation") or {}).get("planFingerprint")), file=sys.stderr)
        return 0
    if args.cmd == "validate-dashboard-plan":
        payload = _read_payload(args.input)
        result = validate_dashboard_plan_payload(payload)
        _write_json(result, args.out)
        print("T57 validate-dashboard-plan: valid=%s errors=%d fingerprint=%s" % (
            result.get("valid"), len(result.get("errors") or []),
            result.get("planFingerprint")), file=sys.stderr)
        return 0
    if args.cmd == "dashboard-plan-result":
        payload = _read_payload(args.input)
        result = dashboard_plan_result_payload(payload)
        _write_json(result, args.out)
        print("T57 dashboard-plan-result: status=%s stage=%s presentation=%s planFingerprint=%s" % (
            result.get("status"), (result.get("generation") or {}).get("stage"),
            result.get("presentation") is not None,
            (result.get("generation") or {}).get("planFingerprint")), file=sys.stderr)
        return 0
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
