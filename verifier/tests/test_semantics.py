# -*- coding: utf-8 -*-
"""T25 单元测试：FR-15/16/17 语义完整性检查（冲突 / 缺失 / 推断）。"""
import json
import unittest
from pathlib import Path

from verifier.judge import judge_answer, normalize_tool_entries
from verifier.guard import verify_with_regeneration
from verifier.semantics import evaluate_semantics, collect_gaps, find_inference_claims

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8"))


def scenario(key):
    rec = CORPUS["scenarios"][key]
    return rec, [{"tool": rec["sourceTool"], "result": rec["result"]}], rec.get("segments") or []


def reasons_of(v):
    return {f.get("reason") for f in v["failures"]}


CONFLICT_TOOL = [{"tool": "composite_x", "result": {
    "conflicts": [{
        "topic": "UNIT_CONFLICT", "subject": "SA-1104",
        "sideA": "BOM 单位为 SET", "sideB": "库存登记为 PCS",
        "action": "两侧并列呈现，不裁决"}]}}]
GOOD_CONFLICT = "SA-1104 存在单位冲突：BOM 单位为 SET，库存登记为 PCS，两者并列呈现、不裁决。"
BAD_CONFLICT_OMIT = "SA-1104 存在单位冲突：BOM 单位为 SET，需人工确认。"
BAD_CONFLICT_ADJ = "SA-1104 存在单位冲突：BOM 单位为 SET，库存登记为 PCS，两者并列，以 PCS 为准。"
BAD_CONFLICT_NO_NONADJ = "SA-1104 存在单位冲突：BOM 单位为 SET，库存登记为 PCS。"

MISSING_TOOL = [{"tool": "composite_x", "result": {"components": [
    {"componentCode": "RM-0004", "scrapRate": None}]}}]
GOOD_MISSING = "RM-0004 的损耗率：该字段未返回。"
BAD_MISSING = "RM-0004 的损耗率偏高。"
GOOD_MISSING_SYNONYM = "RM-0004 的损耗率未记录，返回 null。"

INFER_TOOL = [{"tool": "composite_x", "result": {"workOrderNo": "WO-1", "status": "IN_PROGRESS"}}]
BAD_INFER_UNMARKED = "预计该工单可以按期完工。"
BAD_INFER_NO_BASIS = "推断：该工单可以按期完工。"
GOOD_INFER = "推断：该工单可以按期完工。依据：后续工序尚未报工。"
NEGATED_INFER = "不得推断为返工，未按序号推断；基于标准工时的推算不成立。"


class GoldenAnswersSemanticTests(unittest.TestCase):
    def test_t22_three_answers_pass_semantic_checks(self):
        expected = {"S1": (4, 4, 44), "S2": (0, 0, 6), "S3": (1, 1, 32)}
        for key, (c_total, c_disclosed, gaps) in expected.items():
            rec, tools, refs = scenario(key)
            v = judge_answer(rec["answer"], tools, refs, check_semantics=True)
            with self.subTest(scenario=key):
                self.assertTrue(v["passed"], v["reasons"])
                self.assertEqual(v["reasons"], [])
                sem = v["semantic"]
                self.assertTrue(sem["passed"])
                self.assertEqual(sem["conflicts"]["total"], c_total)
                self.assertEqual(sem["conflicts"]["disclosed"], c_disclosed)
                self.assertEqual(len(v["gaps"]), gaps)
                self.assertEqual(sem["inference"]["claims"], 0)
                self.assertTrue(v["summary"]["semanticPassed"])
                self.assertEqual(v["summary"]["conflictTotal"], c_total)

    def test_real_s1_conflict_items_and_gaps(self):
        rec, tools, refs = scenario("S1")
        v = judge_answer(rec["answer"], tools, refs, check_semantics=True)
        topics = [c["topic"] for c in v["semantic"]["conflicts"]["items"]]
        self.assertEqual(topics, ["PLAN_UNIT_LABEL_MISMATCH", "UNIT_CONFLICT",
                                  "UNIT_CONFLICT_MDM", "INSPECTION_CONTRADICTION"])
        self.assertTrue(all(c["disclosed"] for c in v["semantic"]["conflicts"]["items"]))
        self.assertFalse(v["semantic"]["conflicts"]["adjudications"])
        gap_paths = [g["path"] for g in v["gaps"]]
        self.assertIn("components[2].scrapRate", gap_paths)
        self.assertTrue(any(g["kind"] == "warning" and g["field"] == "scrap_rate" for g in v["gaps"]) or
                        any(g["path"].endswith("scrapRate") for g in v["gaps"]))

    def test_real_s2_standard_time_missing_warning_is_a_gap(self):
        rec, tools, refs = scenario("S2")
        v = judge_answer(rec["answer"], tools, refs, check_semantics=True)
        gaps = v["gaps"]
        self.assertTrue(any(g["kind"] == "warning" and g["field"] == "standard_time_min"
                            and g["code"] == "STANDARD_TIME_MISSING" for g in gaps), gaps)
        # missing 清单里含 standard_time_min 的 warning 与 null 叶子
        self.assertIn("standard_time_min", v["semantic"]["missing"]["gapFields"])


class ConflictTests(unittest.TestCase):
    def test_conflict_both_sides_non_adjudicated_passes(self):
        v = judge_answer(GOOD_CONFLICT, CONFLICT_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])
        c = v["semantic"]["conflicts"]["items"][0]
        self.assertTrue(c["disclosed"])
        self.assertTrue(v["semantic"]["conflicts"]["nonAdjudicationStated"])

    def test_conflict_missing_one_side_blocked(self):
        v = judge_answer(BAD_CONFLICT_OMIT, CONFLICT_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("conflict_not_disclosed", v["reasons"])
        item = v["semantic"]["conflicts"]["items"][0]
        self.assertFalse(item["sideB_present"])
        self.assertIn("sideB", item["missing"])
        f = [x for x in v["failures"] if x["reason"] == "conflict_not_disclosed"][0]
        self.assertEqual(f["kind"], "conflict")
        self.assertIn("PCS", f["context"])
        self.assertIn("冲突未两侧并列披露", v["feedback"]["text"])
        self.assertIn("并列呈现、不裁决", v["feedback"]["text"])

    def test_conflict_adjudication_blocked(self):
        v = judge_answer(BAD_CONFLICT_ADJ, CONFLICT_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("conflict_adjudicated", v["reasons"])
        self.assertTrue(v["semantic"]["conflicts"]["adjudications"])
        self.assertIn("以 PCS 为准", v["semantic"]["conflicts"]["adjudications"][0]["phrase"])

    def test_negated_adjudication_phrase_is_not_flagged(self):
        text = GOOD_CONFLICT + "不裁决以哪边为准。"
        v = judge_answer(text, CONFLICT_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])
        self.assertFalse(v["semantic"]["conflicts"]["adjudications"])

    def test_conflict_without_non_adjudication_statement_blocked(self):
        v = judge_answer(BAD_CONFLICT_NO_NONADJ, CONFLICT_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("conflict_non_adjudication_not_stated", v["reasons"])

    def test_default_judge_without_semantics_keeps_t24_behaviour(self):
        v = judge_answer(BAD_CONFLICT_OMIT, CONFLICT_TOOL, [])
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])


class MissingTests(unittest.TestCase):
    def test_missing_field_not_declared_blocked(self):
        v = judge_answer(BAD_MISSING, MISSING_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("missing_not_declared", v["reasons"])
        f = [x for x in v["failures"] if x["reason"] == "missing_not_declared"][0]
        self.assertEqual(f["kind"], "missing")
        self.assertEqual(f["raw"], "scrapRate")
        self.assertIn("该字段未返回", v["feedback"]["text"])
        self.assertEqual(v["gaps"][0]["path"], "components[0].scrapRate")

    def test_missing_field_declared_exactly_passes(self):
        v = judge_answer(GOOD_MISSING, MISSING_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])
        self.assertIn("该字段未返回", v["semantic"]["missing"]["declarationWords"][0])

    def test_missing_field_synonym_declaration_passes(self):
        v = judge_answer(GOOD_MISSING_SYNONYM, MISSING_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])
        self.assertIn("未记录", v["semantic"]["missing"]["declarationWords"])
        self.assertIn("null", v["semantic"]["missing"]["declarationWords"])

    def test_wrapped_null_value_and_warning_missing_are_gaps(self):
        tools = [{"tool": "x", "result": {
            "head": {"planQuantity": {"value": None, "unit": "PCS", "missing": True}},
            "warnings": [{"code": "STANDARD_TIME_MISSING", "field": "mes.routing.3",
                          "detail": "工序 3 的 standard_time_min 为 NULL，本工具不补 0"}]}}]
        gaps = collect_gaps([e for e in normalize_tool_entries(tools) if e["valid"]])
        paths = [g["path"] for g in gaps]
        self.assertIn("head.planQuantity", paths)
        self.assertEqual([g for g in gaps if g["kind"] == "warning"][0]["field"], "standard_time_min")
        self.assertTrue(any(g["field"] == "planQuantity" for g in gaps))

    def test_missing_not_required_when_answer_does_not_refer_to_gap_field(self):
        tools = [{"tool": "x", "result": {"workOrderNo": "WO-1", "scrapRate": None}}]
        v = judge_answer("该工单存在。", tools, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])


class InferenceTests(unittest.TestCase):
    def test_unmarked_inference_blocked(self):
        v = judge_answer(BAD_INFER_UNMARKED, INFER_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("inference_unmarked", v["reasons"])
        f = [x for x in v["failures"] if x["reason"] == "inference_unmarked"][0]
        self.assertEqual(f["kind"], "inference")
        self.assertEqual(f["raw"], "预计")

    def test_marked_inference_without_basis_blocked(self):
        v = judge_answer(BAD_INFER_NO_BASIS, INFER_TOOL, [], check_semantics=True)
        self.assertFalse(v["passed"])
        self.assertIn("inference_no_basis", v["reasons"])
        self.assertNotIn("inference_unmarked", v["reasons"])

    def test_marked_inference_with_basis_passes(self):
        v = judge_answer(GOOD_INFER, INFER_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])
        claim = v["semantic"]["inference"]["items"][0]
        self.assertTrue(claim["marked"])
        self.assertTrue(claim["basis"])

    def test_negated_inference_words_are_ignored(self):
        claims = find_inference_claims(NEGATED_INFER)
        self.assertEqual(claims, [])
        v = judge_answer(NEGATED_INFER, INFER_TOOL, [], check_semantics=True)
        self.assertTrue(v["passed"], [f.get("reason") for f in v["failures"]])


class GuardSemanticTests(unittest.TestCase):
    def test_semantic_violation_triggers_one_regeneration_then_passes(self):
        calls = []

        def regen(feedback):
            calls.append(feedback)
            return GOOD_CONFLICT

        r = verify_with_regeneration(BAD_CONFLICT_OMIT, CONFLICT_TOOL, [], regen)
        self.assertEqual(r["status"], "verified_after_regeneration")
        self.assertEqual(len(calls), 1)
        self.assertIn("conflict_not_disclosed", calls[0]["reasons"])
        self.assertTrue(any(b.get("kind") == "conflict" for b in calls[0]["blockedMentions"]))
        self.assertTrue(r["finalVerdict"]["passed"])

    def test_semantic_violation_twice_degrades(self):
        def regen(feedback):
            return BAD_INFER_UNMARKED

        r = verify_with_regeneration(BAD_INFER_UNMARKED, INFER_TOOL, [], regen)
        self.assertEqual(r["status"], "degraded")
        self.assertTrue(r["degraded"])
        self.assertIn("inference_unmarked", r["finalVerdict"]["reasons"])
        self.assertIn("## 结构化表格（降级直出）", r["content"])

    def test_golden_s1_answer_passes_guard_with_semantics(self):
        rec, tools, refs = scenario("S1")
        r = verify_with_regeneration(rec["answer"], tools, refs, None)
        self.assertEqual(r["status"], "verified")
        self.assertTrue(r["firstVerdict"]["passed"])
        self.assertEqual(r["content"], rec["answer"])


if __name__ == "__main__":
    unittest.main()
