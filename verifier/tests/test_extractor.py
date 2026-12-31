# -*- coding: utf-8 -*-
"""T23 数值/单据号抽取器单元测试（标准库 unittest）。"""
import json
import re
import unittest
from pathlib import Path

from verifier.extractor import (
    extract_mentions, identifier_tokens, code_type_of, DOC_NO_TYPES, _fold_homoglyphs,
)

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8")) if FIX.exists() else {}


def find(ms, raw, kind=None):
    return [m for m in ms if m.raw == raw and (kind is None or m.kind == kind)]


class ExtractorUnitTests(unittest.TestCase):
    def test_basic_kinds_and_units(self):
        text = "缺 850 SET、800 PCS，完成比例 100%，损耗 1.0%，厚度 0.12 mm，净差 −100.000 KG。"
        ms, diag = extract_mentions(text)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        m = find(ms, "850")[0]
        self.assertEqual((m.kind, m.value, m.unit, m.unit_kind), ("number", 850, "SET", "measure"))
        m = find(ms, "800")[0]
        self.assertEqual((m.value, m.unit, m.unit_kind), (800, "PCS", "measure"))
        m = find(ms, "100")[0]
        self.assertEqual((m.kind, m.value, m.unit, m.unit_kind), ("percent", 100, "%", "percent"))
        m = find(ms, "1.0")[0]
        self.assertEqual((m.kind, m.value, m.unit), ("percent", 1.0, "%"))
        m = find(ms, "0.12")[0]
        self.assertEqual((m.value, m.unit), (0.12, "mm"))
        m = find(ms, "−100.000")[0]
        self.assertEqual(m.value, -100.0)
        self.assertEqual(m.unit, "KG")

    def test_thousands_separator(self):
        ms, diag = extract_mentions("连续复查 3 批共 1,800 PCS，共 2,000 PCS。")
        self.assertEqual(diag["uncovered_digit_count"], 0)
        m = find(ms, "1,800")[0]
        self.assertEqual((m.value, m.unit), (1800, "PCS"))
        self.assertEqual(find(ms, "2,000")[0].value, 2000)
        self.assertFalse(find(ms, "800"))
        self.assertFalse(find(ms, "000"))

    def test_doc_numbers_not_split(self):
        text = "工单 WO-20261123-002 / 批次 B20261123001 / IQC-2026-0011 / NCR-2026-0005 / 8D-2026-001 / CAPA-2026-0001"
        ms, diag = extract_mentions(text)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        raws = {m.raw for m in ms if m.kind in ("doc_no", "code")}
        for want in ("WO-20261123-002", "B20261123001", "IQC-2026-0011", "NCR-2026-0005",
                     "8D-2026-001", "CAPA-2026-0001"):
            self.assertIn(want, raws)
        self.assertEqual([m.kind for m in ms if m.raw.startswith("WO-")], ["doc_no"])
        # 单据号内部的数字不再被数值提及重复抽取
        nums = [m.raw for m in ms if m.kind in ("number", "percent")]
        self.assertEqual(nums, [])

    def test_dates_datetimes_times(self):
        text = ("2026-11-23T10:00+08:00 报工；2026-11-15 10:07 检验；"
                "数据取回时间 2026-12-21 13:52:46 +08:00；日期 2026-08-30。")
        ms, diag = extract_mentions(text)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        kinds = [m.kind for m in ms]
        self.assertEqual(kinds.count("datetime"), 3)
        self.assertEqual(kinds.count("date"), 1)
        self.assertFalse([m for m in ms if m.kind == "number"])
        meta = [m for m in ms if m.role == "metadata"]
        self.assertEqual(len(meta), 1)
        self.assertIn("13:52:46", meta[0].raw)

    def test_path_index_and_structural(self):
        text = ("1. **单位冲突**\n2. **损耗率**\n\n"
                "来源 composite_get_batch_trace.inspections[0].judgmentRaw；字段 mes_routing_step.3；"
                "另有 2 项冲突。")
        ms, diag = extract_mentions(text)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        path = [m for m in ms if m.role == "path"]
        self.assertEqual([m.raw for m in path], ["0", "3"])
        self.assertTrue(all(m.kind == "path_index" for m in path))
        structural = [m for m in ms if m.role == "structural"]
        self.assertEqual([m.raw for m in structural], ["1", "2"])
        claim2 = [m for m in ms if m.raw == "2" and m.role == "claim"]
        self.assertEqual(len(claim2), 1)
        self.assertEqual(claim2[0].unit, "项")

    def test_homoglyph_folds_but_raw_preserved(self):
        # 西里尔 О（U+041E）出现在 S1 答案 WO 编号里；折叠只用于匹配，raw/offset 保持原文
        src = "工单 WO-20261126-001 已查。"
        text = src.replace("O", "\u041e", 1)
        self.assertIn("\u041e", text)
        self.assertEqual(len(_fold_homoglyphs(text)), len(text))
        ms, diag = extract_mentions(text)
        self.assertEqual(len(ms), 1)
        m = ms[0]
        self.assertEqual(m.kind, "doc_no")
        self.assertEqual(m.code_type, "work_order")
        self.assertEqual(m.normalized, "WO-20261126-001")
        self.assertEqual(m.raw, text[text.index("W"):text.index("已") - 1])
        self.assertEqual(text[m.start:m.end], m.raw)
        self.assertEqual(diag["uncovered_digit_count"], 0)
        self.assertEqual(diag["homoglyphs_folded"], 1)

    def test_code_types_and_doc_no_group(self):
        self.assertEqual(code_type_of("WO-20261126-001"), "work_order")
        self.assertEqual(code_type_of("B20261116002"), "batch")
        self.assertEqual(code_type_of("OP30"), "operation")
        self.assertEqual(code_type_of("D-04"), "defect_code")
        self.assertEqual(code_type_of("SA-1104"), "material")
        self.assertIn("work_order", DOC_NO_TYPES)
        self.assertNotIn("operation", DOC_NO_TYPES)

    def test_sections(self):
        text = "## 结论\n\n不齐套，缺 850。\n\n## 明细\n\n### 缺料清单\n\n- 缺 850 SET\n"
        ms, _ = extract_mentions(text)
        self.assertEqual(ms[0].section, "结论")
        self.assertEqual(ms[1].section, "明细 > 缺料清单")
        line = text[:ms[0].start].count("\n") + 1
        self.assertEqual(ms[0].line, line)
        self.assertEqual(text[ms[0].start:ms[0].end], "850")

    def test_t22_answers_digit_coverage_and_spans(self):
        self.assertEqual(set(CORPUS.get("scenarios", {})), {"S1", "S2", "S3"})
        for key, rec in CORPUS["scenarios"].items():
            ans = rec["answer"]
            ms, diag = extract_mentions(ans)
            with self.subTest(scenario=key):
                self.assertEqual(diag["uncovered_digit_count"], 0, diag["uncovered"][:3])
                self.assertEqual(diag["all_digits"], diag["covered_digits"])
                digits = {i for i, ch in enumerate(ans) if ch.isdigit()}
                covered = set()
                prev_end = 0
                for m in ms:
                    self.assertEqual(ans[m.start:m.end], m.raw)
                    self.assertGreaterEqual(m.start, prev_end)
                    self.assertLess(m.start, m.end)
                    prev_end = m.end
                    covered.update(i for i in range(m.start, m.end) if i in digits)
                self.assertEqual(covered, digits)
                # 所有含数字的字符都在某个提及里（独立于 diagnostics 再算一遍）
                self.assertEqual(len(digits), diag["all_digits"])

    def test_t22_specific_values(self):
        s1, _ = extract_mentions(CORPUS["scenarios"]["S1"]["answer"])
        s2, _ = extract_mentions(CORPUS["scenarios"]["S2"]["answer"])
        s3, _ = extract_mentions(CORPUS["scenarios"]["S3"]["answer"])
        self.assertEqual([m.unit for m in find(s1, "850")][:1], ["SET"])
        self.assertTrue(all(m.unit == "SET" for m in find(s1, "850")))
        self.assertTrue(any(m.kind == "percent" and m.raw == "1.0" for m in s1))
        self.assertEqual(find(s1, "1,800") if find(s1, "1,800") else [], [])
        self.assertIn("1,800", [m.raw for m in s3 if m.unit == "PCS"])
        self.assertEqual(find(s3, "1,800")[0].value, 1800)
        self.assertIn("−100.000", [m.raw for m in s3 if m.unit == "KG"])
        self.assertEqual(find(s3, "−100.000")[0].value, -100.0)
        self.assertEqual(len([m for m in s2 if m.kind == "datetime"]), 13)
        self.assertEqual(find(s2, "100")[0].kind, "percent")
        # S1 原文里 WO 编号带了一个西里尔 О——raw 保留，normalized 是 ASCII 规范号
        wo = [m for m in s1 if m.code_type == "work_order"]
        self.assertEqual(len(wo), 1)
        self.assertEqual(wo[0].normalized, "WO-20261126-001")
        self.assertIn("\u041e", wo[0].raw)
        # 单据号内部的数字不作为数值再抽
        for ms, bad in ((s1, ("1104", "0030", "1202")), (s2, ("0079", "20261123")), (s3, ("0001", "16002"))):
            nums = {m.raw for m in ms if m.kind in ("number", "percent")}
            for b in bad:
                self.assertNotIn(b, nums)

    def test_in_quote_and_doc_anchor(self):
        s3, _ = extract_mentions(CORPUS["scenarios"]["S3"]["answer"])
        m = find(s3, "0.12")[0]
        self.assertTrue(m.in_quote)
        self.assertTrue(m.doc_anchor.startswith("8D-2026-"))
        # 0.12 mm 属于 8D-2026-001 的引文
        self.assertEqual(m.doc_anchor, "8D-2026-001")


class T28IdentifierDigitTests(unittest.TestCase):
    def test_digits_inside_camel_case_field_name_are_structural(self):
        # T28 S29 降级表列名 fr15Expectation 中的 15 不是业务数值，不能被要求回溯。
        ms, diag = extract_mentions("| fr15Expectation | testCase |")
        hits = [m for m in ms if m.raw == "15"]
        self.assertEqual(len(hits), 1)
        self.assertEqual(hits[0].role, "structural")
        self.assertEqual(diag["uncovered_digit_count"], 0)
        # 正常数值仍是 claim
        ms2, _ = extract_mentions("缺 15 件")
        self.assertEqual([m.role for m in ms2 if m.raw == "15"], ["claim"])


class T29HeadingNumberTests(unittest.TestCase):
    def test_numbered_markdown_headings_are_structural(self):
        # T29 first-mode 真实验收：重生成答案的 "### 2.1/2.2/2.3" 是章节号，不是业务数值，不能要求回溯。
        text = "## 二、明细\n### 2.1 子件齐套表\n### 2.2 缺料清单\n### 2.3 在检/待判定批次\n"
        ms, _ = extract_mentions(text)
        for num in ("2.1", "2.2", "2.3"):
            hits = [m for m in ms if m.raw == num]
            self.assertEqual(len(hits), 1, num)
            self.assertEqual(hits[0].role, "structural", num)
        # 正文的正常小数 / 百分比 / 数量仍是 claim
        ms2, _ = extract_mentions("损耗率为 2.1%，缺 2.1 件")
        self.assertEqual(sorted(m.role for m in ms2 if m.raw == "2.1"), ["claim", "claim"])
        # 无 # 的普通行内章节引用不自动豁免
        ms3, _ = extract_mentions("详见 2.1 节")
        self.assertEqual([m.role for m in ms3 if m.raw == "2.1"], ["claim"])


if __name__ == "__main__":
    unittest.main()
