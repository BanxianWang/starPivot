# -*- coding: utf-8 -*-
"""T24 单元测试：确定性比对规则（judge）。"""
import json
import unittest
from pathlib import Path

from verifier.judge import judge_answer, normalize_tool_entry, is_formula_constant
from verifier.extractor import extract_mentions

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8"))


def scenario(key):
    rec = CORPUS["scenarios"][key]
    tools = [{"tool": rec["sourceTool"], "result": rec["result"]}]
    return rec, tools, rec.get("segments") or []


class JudgeRealAnswersTests(unittest.TestCase):
    def test_t22_three_answers_pass(self):
        expected = {"S1": (146, 7), "S2": (141, 0), "S3": (148, 0)}
        for key, (required, exempt_formula) in expected.items():
            rec, tools, refs = scenario(key)
            v = judge_answer(rec["answer"], tools, refs)
            with self.subTest(scenario=key):
                self.assertTrue(v["passed"], v["reasons"])
                self.assertEqual(v["status"], "passed")
                self.assertEqual(v["reasons"], [])
                self.assertEqual(v["failures"], [])
                s = v["summary"]
                self.assertEqual(s["requiredClaims"], required)
                self.assertEqual(s["matched"], required)
                self.assertEqual(s["failed"], 0)
                self.assertEqual(s["citations"], required)
                self.assertEqual(len(v["citations"]), required)
                self.assertEqual(s["exemptFormula"], exempt_formula)
                self.assertEqual(s["uncoveredDigits"], 0)
                self.assertEqual(s["validTools"], 1)
                # T23 的 role=claim 数 = required + formula 豁免
                self.assertEqual(s["claimRole"], required + exempt_formula)

    def test_formula_constants_are_exempt_in_s1(self):
        rec, tools, refs = scenario("S1")
        v = judge_answer(rec["answer"], tools, refs)
        exempt = [e for e in v["exemptions"] if e["reason"] == "formula_constant"]
        self.assertEqual(len(exempt), 7)
        self.assertEqual([e["raw"] for e in exempt], ["1", "100", "1", "1", "0", "1", "100"])
        self.assertEqual([e["formula"] for e in exempt], [
            "unit_factor_constant", "percent_scale_constant", "ratio_constant", "ratio_constant",
            "boundary_constant", "unit_factor_constant", "percent_scale_constant"])
        # 公式常数不产生引用（不会把 /100 的 100 引用到某个库存字段）
        cited_ids = {c["mentionId"] for c in v["citations"]}
        for e in exempt:
            self.assertNotIn(e["mentionId"], cited_ids)

    def test_s1_formula_values_are_exempt_but_operands_are_checked(self):
        rec, tools, refs = scenario("S1")
        ans = rec["answer"]
        ms, _ = extract_mentions(ans)
        by_raw = {}
        for m in ms:
            by_raw.setdefault((m.raw, m.line), []).append(m)
        # 第 12 行：需求 600×3×(1+1.0%/100)
        line12 = [m for m in ms if m.line == 12]
        raws = [(m.raw, is_formula_constant(ans, m)) for m in line12]
        self.assertIn(("600", None), raws)
        self.assertIn(("3", None), raws)
        self.assertIn(("1", "unit_factor_constant"), raws)
        self.assertIn(("100", "percent_scale_constant"), raws)
        # 第 34 行：max(0, ...) 与 (1 + scrapRate/100)
        line34 = [(m.raw, is_formula_constant(ans, m)) for m in ms if m.line == 34]
        self.assertIn(("0", "boundary_constant"), line34)
        self.assertIn(("1", "unit_factor_constant"), line34)
        self.assertIn(("100", "percent_scale_constant"), line34)

    def test_derived_and_reference_citations(self):
        rec, tools, refs = scenario("S3")
        v = judge_answer(rec["answer"], tools, refs)
        by_raw = {}
        for c in v["citations"]:
            by_raw.setdefault(c["raw"], []).append(c)
        self.assertEqual(by_raw["4"][0]["match"], "group_count")
        self.assertEqual(by_raw["4"][0]["path"], "rows[recordType=PROCESS_DEFECT].count")
        self.assertTrue(by_raw["4"][0]["derived"])
        ref0 = [c for c in by_raw["0.12"] if c["match"] == "reference_value"]
        self.assertTrue(ref0)
        self.assertTrue(ref0[0]["document"].startswith("8D-2026-001"), ref0[0])
        # S1 派生数组长度
        rec1, tools1, refs1 = scenario("S1")
        v1 = judge_answer(rec1["answer"], tools1, refs1)
        c5 = [c for c in v1["citations"] if c["raw"] == "5" and c["kind"] == "number"][0]
        self.assertEqual(c5["match"], "length")
        self.assertEqual(c5["path"], "components#length")
        self.assertEqual(c5["sourceKind"], "derived")

    def test_ratio_percent_allowed(self):
        rec, tools, refs = scenario("S2")
        v = judge_answer("该工序完成比例为 100%。", tools, refs)
        self.assertTrue(v["passed"], v["failures"])
        cit = [c for c in v["citations"] if c["raw"] == "100"][0]
        self.assertEqual(cit["raw"], "100")
        self.assertEqual(cit["kind"], "percent")
        self.assertEqual(cit["match"], "ratio_percent")
        self.assertEqual(cit["sourceValue"], 1)

    def test_percent_scale_rate_field_allowed(self):
        rec, tools, refs = scenario("S1")
        v = judge_answer("其中 RM-0006 的损耗率为 1.0%。", tools, refs)
        self.assertTrue(v["passed"], v["failures"])
        cit = [c for c in v["citations"] if c["kind"] == "percent"][0]
        self.assertEqual(cit["raw"], "1.0")
        self.assertEqual(cit["match"], "exact_value")
        self.assertTrue(cit["path"].endswith(".scrapRate"), cit)


class JudgeFabricationTests(unittest.TestCase):
    def test_fabricated_number_is_blocked(self):
        rec, tools, refs = scenario("S1")
        fake = rec["answer"].replace("850 SET", "9999 SET", 1)
        self.assertNotEqual(fake, rec["answer"])
        v = judge_answer(fake, tools, refs)
        self.assertFalse(v["passed"])
        self.assertEqual(v["status"], "blocked")
        self.assertIn("unsourced_claims", v["reasons"])
        self.assertEqual(len(v["failures"]), 1)
        f = v["failures"][0]
        self.assertEqual(f["raw"], "9999")
        self.assertEqual(f["kind"], "number")
        self.assertEqual(f["reason"], "no_candidate")
        self.assertEqual(f["line"], 3)
        self.assertEqual(f["candidateTotal"], 0)
        self.assertIn("9999", f["context"])
        s = v["summary"]
        self.assertEqual(s["requiredClaims"], 146)
        self.assertEqual(s["matched"], 145)
        self.assertEqual(s["failed"], 1)
        self.assertEqual(len(v["citations"]), 145)
        self.assertIn("9999", v["feedback"]["text"])
        self.assertEqual(v["feedback"]["blockedCount"], 1)
        self.assertEqual(v["feedback"]["blockedMentions"][0]["raw"], "9999")
        self.assertIn("该字段未返回", v["feedback"]["text"])

    def test_fabricated_doc_no_is_blocked(self):
        rec, tools, refs = scenario("S1")
        fake = rec["answer"].replace("IQC-2026-0030", "IQC-2099-9999", 1)
        v = judge_answer(fake, tools, refs)
        self.assertFalse(v["passed"])
        hits = [f for f in v["failures"] if f["raw"] == "IQC-2099-9999"]
        self.assertEqual(len(hits), 1)
        self.assertEqual(hits[0]["kind"], "doc_no")
        self.assertEqual(hits[0]["reason"], "no_candidate")

    def test_fabricated_sentence_blocked(self):
        rec, tools, refs = scenario("S2")
        fake = rec["answer"] + "\n补充：累计报废 4321 PCS。"
        v = judge_answer(fake, tools, refs)
        self.assertFalse(v["passed"])
        self.assertEqual([f["raw"] for f in v["failures"]], ["4321"])
        self.assertEqual(v["failures"][0]["reason"], "no_candidate")

    def test_no_tool_return_never_passes(self):
        rec, tools, refs = scenario("S1")
        for t in ([], None, [{"tool": "composite_get_wo_kitting", "result": "{not json"}]):
            v = judge_answer(rec["answer"], t, refs)
            with self.subTest(tools=t):
                self.assertFalse(v["passed"])
                self.assertIn("no_tool_return", v["reasons"])
                self.assertGreater(v["summary"]["failed"], 0)
                self.assertEqual(v["citations"], [])

    def test_garbage_tool_error_recorded(self):
        e = normalize_tool_entry({"tool": "x", "result": "not-json"})
        self.assertFalse(e["valid"])
        self.assertIn("JSON", e["error"])
        rec, tools, refs = scenario("S1")
        v = judge_answer(rec["answer"], [{"tool": "x", "result": "not-json"}], refs)
        self.assertFalse(v["passed"])
        self.assertEqual(v["source"]["toolErrors"][0]["tool"], "x")

    def test_empty_answer_blocked(self):
        rec, tools, refs = scenario("S1")
        v = judge_answer("", tools, refs)
        self.assertFalse(v["passed"])
        self.assertIn("empty_answer", v["reasons"])

    def test_formula_exemption_does_not_hide_fabricated_operand(self):
        rec, tools, refs = scenario("S1")
        v = judge_answer("需求 = 600×3×(1+8500%/100)。", tools, refs)
        self.assertFalse(v["passed"])
        self.assertEqual([f["raw"] for f in v["failures"]], ["8500"])
        self.assertIn("no_candidate", v["failures"][0]["reason"])

    def test_formula_literals_exempt(self):
        rec, tools, refs = scenario("S1")
        text = "计算模板：×100、max(0, 需求量 − 可用量)、比例 1:1、(1 + x/100)。"
        v = judge_answer(text, tools, refs)
        self.assertTrue(v["passed"], v["failures"])
        exempt = [e for e in v["exemptions"] if e["reason"] == "formula_constant"]
        self.assertEqual([e["raw"] for e in exempt], ["100", "0", "1", "1", "1", "100"])
        self.assertEqual(v["summary"]["requiredClaims"], 0)
        self.assertEqual(v["summary"]["exemptFormula"], 6)

    def test_unit_mismatch_rejected(self):
        rec, tools, refs = scenario("S1")
        v_ok = judge_answer("SA-1104 缺 850 SET。", tools, refs)
        self.assertTrue(v_ok["passed"], v_ok["failures"])
        c850 = [c for c in v_ok["citations"] if c["raw"] == "850"][0]
        self.assertEqual(c850["match"], "exact_value")
        self.assertIn(c850["path"], ("shortages[0].shortage", "components[1].shortage.value"))
        v_bad = judge_answer("SA-1104 缺 850 PCS。", tools, refs)
        self.assertFalse(v_bad["passed"])
        f = [x for x in v_bad["failures"] if x["raw"] == "850"][0]
        self.assertEqual(f["raw"], "850")
        self.assertEqual(f["reason"], "no_allowed_match")
        self.assertIn("exact_value", f["rejectedMatches"])

    def test_percent_requires_percent_source(self):
        rec, tools, refs = scenario("S2")
        v = judge_answer("当前工序的完成比例为 1%。", tools, refs)
        # completionRatio=1 是 100%，ratio_percent 不会命中 1%；S2 中无 1% 字段
        self.assertFalse(v["passed"], v["citations"])

    def test_mcp_content_wrapper(self):
        rec, tools, refs = scenario("S1")
        wrapped = [{"tool": rec["sourceTool"], "result": json.dumps(
            [{"type": "text", "text": json.dumps(rec["result"], ensure_ascii=False)}], ensure_ascii=False)}]
        direct = judge_answer(rec["answer"], tools, refs)
        v = judge_answer(rec["answer"], wrapped, refs)
        self.assertEqual(v["summary"], direct["summary"])
        self.assertTrue(v["passed"])

    def test_wrong_document_historical_value_not_accepted(self):
        rec, tools, refs = scenario("S3")
        v = judge_answer("历史整改记录显示：点检磨损上限为 0.99 mm。", tools, [])
        self.assertFalse(v["passed"])
        self.assertEqual(v["failures"][0]["raw"], "0.99")
        # 同样的值若确实出现在注入的检索原文中则可作历史引用（用本次 S3 片段中的 0.03）
        v2 = judge_answer("历史整改记录显示：磨损上限为 0.03 mm。", tools, refs)
        self.assertTrue(v2["passed"], v2["failures"])
        self.assertEqual(v2["citations"][0]["match"], "reference_value")


class JudgeRobustnessTests(unittest.TestCase):
    def test_shorthand_doc_suffix_restored_and_passes(self):
        from verifier.extractor import extract_mentions
        rec1, tools1, _ = scenario("S1")
        rec2, tools2, _ = scenario("S2")
        text = "依据 FR-24 与 AC-07：WMS-D-030/040 属已登记问题；QC-2026-0038/0039/0040 见检验记录。"
        ms, diag = extract_mentions(text)
        by_norm = {(m.kind, m.normalized, m.raw) for m in ms}
        self.assertIn(("code", "WMS-D-030", "WMS-D-030"), by_norm)
        self.assertIn(("code", "WMS-D-040", "040"), by_norm)
        self.assertIn(("doc_no", "QC-2026-0039", "0039"), by_norm)
        self.assertIn(("doc_no", "QC-2026-0040", "0040"), by_norm)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        v = judge_answer(text, tools1 + tools2, [])
        self.assertTrue(v["passed"], v["failures"])
        exempt = {e["raw"]: e["reason"] for e in v["exemptions"] if e["reason"] == "internal_reference"}
        self.assertEqual(set(exempt), {"FR-24", "AC-07"})
        cited_norms = {c["value"] for c in v["citations"]}
        self.assertEqual(cited_norms, {"WMS-D-030", "WMS-D-040", "QC-2026-0038", "QC-2026-0039", "QC-2026-0040"})

    def test_shorthand_with_enumeration_separator(self):
        from verifier.extractor import extract_mentions
        _, tools2, _ = scenario("S2")
        text = "检验单 QC-2026-0038、0039、0040 的处置见明细。"
        ms, _ = extract_mentions(text)
        self.assertEqual({m.normalized for m in ms if m.kind == "doc_no"},
                         {"QC-2026-0038", "QC-2026-0039", "QC-2026-0040"})
        v = judge_answer(text, tools2, [])
        self.assertTrue(v["passed"], v["failures"])

    def test_shorthand_fabricated_suffix_is_not_exempt(self):
        _, tools2, _ = scenario("S2")
        text = "检验单 QC-2026-0038/9999 见检验记录。"
        v = judge_answer(text, tools2, [])
        self.assertFalse(v["passed"])
        # 非 0 补齐的编造数字不会被当作简写后缀；作为无来源数值拦截即可（终判仍为 blocked）
        self.assertTrue(any(f["raw"] == "9999" and f["reason"] == "no_candidate" for f in v["failures"]), v["failures"])

    def test_metadata_phrases_markdown_and_wording(self):
        from verifier.extractor import extract_mentions
        rec1, tools1, _ = scenario("S1")
        text = "数据取回时间：2026-12-21T16:31:18+08:00；本报告生成于 **2026-12-21T16:31:20+08:00**。"
        ms, _ = extract_mentions(text)
        dts = [m for m in ms if m.kind == "datetime"]
        self.assertEqual(len(dts), 2)
        self.assertTrue(all(m.role == "metadata" for m in dts), [(m.raw, m.role) for m in dts])
        v = judge_answer(text, tools1, [])
        self.assertTrue(v["passed"], v["failures"])
        self.assertEqual(v["summary"]["requiredClaims"], 0)
        self.assertEqual(v["summary"]["exemptNonClaim"], 2)

    def test_full_doc_list_not_misclassified_as_shorthand_quantity(self):
        from verifier.extractor import extract_mentions
        _, tools1, _ = scenario("S1")
        text = "WMS-D-030、WMS-D-040 与 600 PCS 均在返回中。"
        ms, _ = extract_mentions(text)
        nums = [m for m in ms if m.kind == "number"]
        self.assertEqual([(m.raw, m.unit) for m in nums], [("600", "PCS")])
        v = judge_answer(text, tools1, [])
        self.assertTrue(v["passed"], v["failures"])


if __name__ == "__main__":
    unittest.main()
