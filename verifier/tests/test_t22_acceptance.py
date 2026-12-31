# -*- coding: utf-8 -*-
"""T23 验收：对 T22 三条真实答案做「全部数值 + 单据号 + 来源字段候选」回归。"""
import copy
import json
import unittest
from pathlib import Path

from verifier.pipeline import extract_corpus
from verifier.source_index import build_source_index, build_reference_index

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8"))

EXPECTED = {
    "S1": {"mentions": 162, "claim": 153, "byKind": {"number": 96, "percent": 1, "date": 1, "datetime": 1,
                                                        "doc_no": 21, "code": 42},
           "byRole": {"claim": 153, "structural": 6, "metadata": 1, "task_ref": 2},
           "doc_no": {"B20261105004", "B20261110001", "B20261114003", "B20261117005", "BOM-FG-1202-V1",
                      "IQC-2026-0026", "IQC-2026-0030", "WO-20261126-001"}},
    "S2": {"mentions": 143, "claim": 141, "byKind": {"number": 66, "percent": 1, "datetime": 13,
                                                        "doc_no": 22, "code": 40, "path_index": 1},
           "byRole": {"claim": 141, "path": 1, "metadata": 1},
           "doc_no": {"B20261123001", "DF-0039", "DF-0040", "IQC-2026-0011", "QC-2026-0038", "QC-2026-0039",
                      "QC-2026-0040", "WO-20261123-002", "WR-0075", "WR-0076", "WR-0077", "WR-0078", "WR-0079"}},
    "S3": {"mentions": 151, "claim": 148, "byKind": {"number": 38, "percent": 3, "date": 3, "datetime": 2,
                                                        "doc_no": 49, "code": 54, "path_index": 2},
           "byRole": {"claim": 148, "path": 2, "metadata": 1},
           "doc_no": {"8D-2026-001", "8D-2026-002", "8D-2026-003", "8D-2026-004", "8D-2026-005",
                      "B20260812001", "B20260918001", "B20261116002", "CAPA-2026-0001", "DF-0001",
                      "DF-0002", "DF-0003", "DF-0004", "ECN-2026-001", "ECN-2026-002", "IQC-2026-0001",
                      "NCR-2026-0001", "NCR-2026-0005", "SO-2026-0101", "WO-20261116-001"}},
}

# Top-1 候选黄金样例：都是语义无歧义、单位/实体/字段提示齐全的典型值。
GOLD = [
    ("S1", "M0004", "exact_value", "components[1].shortage.value"),
    ("S1", "M0005", "exact_value", "components[1].frozen.value"),
    ("S1", "M0007", "exact_value", "shortages[0].required"),
    ("S1", "M0021", "length", "conflicts#length"),
    ("S1", "M0001", "length", "components#length"),
    ("S1", "M0060", "exact_value", "components[3].required.value"),
    ("S1", "M0061", "exact_value", "components[3].available.value"),
    ("S1", "M0029", "string_equal", "head.bomId"),
    ("S2", "M0003", "exact_value", "head.planQuantity.value"),
    ("S2", "M0008", "ratio_percent", "head.completionRatio"),
    ("S2", "M0016", "exact_value", "head.mesDefectTotal"),
    ("S2", "M0004", "exact_value", "steps[2].stepNo"),
    ("S2", "M0009", "exact_value", "head.currentStepNo"),
    ("S2", "M0021", "string_equal", "reportRows[4].reportId"),
    ("S2", "M0116", "string_equal", "inspectionRows[0].inspectionNo"),
    ("S3", "M0024", "exact_value", "head.inQty"),
    ("S3", "M0025", "exact_value", "head.outQty"),
    ("S3", "M0002", "group_count", "rows[recordType=PROCESS_DEFECT].count"),
    ("S3", "M0006", "exact_value", "rows[11].qty"),
    ("S3", "M0008", "exact_value", "rows[13].qty"),
    ("S3", "M0010", "exact_value", "rows[15].qty"),
    ("S3", "M0031", "exact_value", "links.workOrders[0].planQty"),
    ("S3", "M0064", "text_value", "warnings[1].detail"),
]

# 检索片段候选：value + 文档标识（T22 S3 的 6 个 <Reference> 片段）
GOLD_REF = [
    ("S3", "M0081", "0.12", "8D-2026-001"),
    ("S3", "M0088", "0.03", "8D-2026-001"),
    ("S3", "M0093", "1,800", "8D-2026-001"),
    ("S3", "M0109", "480", "8D-2026-003"),
    ("S3", "M0115", "8", "8D-2026-003"),
    ("S3", "M0116", "10", "8D-2026-003"),
    ("S3", "M0120", "2,000", "8D-2026-003"),
]

GOLD_DOC = [
    ("S1", "WO-20261126-001", "head.workOrderNo"),
    ("S1", "BOM-FG-1202-V1", "head.bomId"),
    ("S1", "IQC-2026-0030", "components[2].inspections[0].inspectionNo"),
    ("S2", "WR-0079", "reportRows[4].reportId"),
    ("S2", "QC-2026-0038", "inspectionRows[0].inspectionNo"),
    ("S3", "NCR-2026-0001", "ncrs[0].ncrNo"),
    ("S3", "NCR-2026-0005", "ncrs[1].ncrNo"),
    ("S3", "CAPA-2026-0001", "ncrs[1].capas[0]"),
    ("S3", "B20261116002", "batchNo"),
    ("S3", "DF-0001", "rows[10].recordId"),
]


class T22AcceptanceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.out = extract_corpus(CORPUS)

    def test_totals(self):
        t = self.out["total"]
        self.assertEqual((t["mentions"], t["claim"], t["covered"], t["unresolved"]), (456, 442, 442, 0))
        self.assertEqual((t["allDigits"], t["coveredDigits"]), (1842, 1842))

    def test_per_scenario_counts(self):
        for key, exp in EXPECTED.items():
            s = self.out["scenarios"][key]
            with self.subTest(scenario=key):
                self.assertEqual(s["stats"]["mentions"], exp["mentions"])
                self.assertEqual(s["stats"]["claim"], exp["claim"])
                self.assertEqual(s["stats"]["covered"], exp["claim"])
                self.assertEqual(s["stats"]["unresolved"], 0)
                self.assertEqual(s["summary"]["byKind"], exp["byKind"])
                self.assertEqual(s["summary"]["byRole"], exp["byRole"])
                self.assertEqual(s["diagnostics"]["uncovered_digit_count"], 0)
                self.assertEqual(s["diagnostics"]["all_digits"], s["diagnostics"]["covered_digits"])

    def test_doc_no_sets(self):
        for key, exp in EXPECTED.items():
            ms = self.out["scenarios"][key]["mentions"]
            got = {m["normalized"] for m in ms if m["kind"] == "doc_no"}
            self.assertEqual(got, exp["doc_no"], key)
            self.assertEqual(sum(1 for m in ms if m["kind"] == "doc_no"),
                             {"S1": 21, "S2": 22, "S3": 49}[key])
            # 每个单据号提及都有候选
            for m in ms:
                if m["kind"] == "doc_no":
                    self.assertEqual(m["candidate_status"], "covered", (key, m["id"], m["raw"]))
                    self.assertGreaterEqual(len(m["candidates"]), 1)

    def test_all_claims_have_candidates(self):
        for key, s in self.out["scenarios"].items():
            for m in s["mentions"]:
                if m["role"] == "claim":
                    self.assertEqual(m["candidate_status"], "covered", (key, m["id"], m["raw"]))
                    self.assertGreaterEqual(len(m["candidates"]), 1)
                    self.assertLessEqual(len(m["candidates"]), self.out["topK"])
                    c = m["candidates"][0]
                    self.assertIn("match", c)
                    self.assertIn("score", c)
                    self.assertIn("reasons", c)
                    self.assertTrue(c.get("path") or c.get("document"))
                    self.assertIn(c["match"], {
                        "exact_value", "ratio_percent", "text_value", "length", "group_count", "sum",
                        "reference_value", "string_equal", "string_token", "date_equal", "date_prefix",
                        "datetime_equal", "time_equal", "time_in_datetime", "reference_text", "reference_temporal"})
                else:
                    self.assertEqual(m["candidate_status"], "not_required", (key, m["id"], m["raw"]))
                    self.assertEqual(m["candidates"], [])

    def test_gold_top1_candidates(self):
        for key, mid, match, path in GOLD:
            with self.subTest(scenario=key, id=mid):
                m = [x for x in self.out["scenarios"][key]["mentions"] if x["id"] == mid][0]
                c = m["candidates"][0]
                self.assertEqual(c["match"], match)
                self.assertEqual(c.get("path"), path)

    def test_gold_reference_candidates(self):
        for key, mid, raw, doc in GOLD_REF:
            with self.subTest(id=mid):
                m = [x for x in self.out["scenarios"][key]["mentions"] if x["id"] == mid][0]
                self.assertEqual(m["raw"], raw)
                c = m["candidates"][0]
                self.assertEqual(c["kind"], "reference")
                self.assertTrue(c["document"].startswith(doc), c["document"])
                self.assertEqual(c["match"], "reference_value")

    def test_gold_doc_candidates(self):
        for key, norm, path in GOLD_DOC:
            with self.subTest(k=key, doc=norm):
                ms = [x for x in self.out["scenarios"][key]["mentions"]
                      if x["kind"] == "doc_no" and x["normalized"] == norm]
                self.assertTrue(ms)
                ok = False
                for m in ms:
                    c = m["candidates"][0]
                    if c.get("path") == path:
                        ok = True
                self.assertTrue(ok, [(m["id"], m["candidates"][0].get("path")) for m in ms])

    def test_homoglyph_work_order_and_units(self):
        s1 = self.out["scenarios"]["S1"]["mentions"]
        wo = [m for m in s1 if m["code_type"] == "work_order"]
        self.assertEqual(len(wo), 1)
        self.assertEqual(wo[0]["normalized"], "WO-20261126-001")
        self.assertIn("\u041e", wo[0]["raw"])
        self.assertEqual(wo[0]["candidates"][0]["path"], "head.workOrderNo")
        # 单位/数值/千分位/百分比/负号
        by_raw_unit = {}
        for m in s1:
            by_raw_unit.setdefault((m["raw"], m["unit"]), []).append(m)
        self.assertIn(("850", "SET"), by_raw_unit)
        self.assertIn(("300", "SET"), by_raw_unit)
        self.assertIn(("1.0", "%"), by_raw_unit)
        s2 = self.out["scenarios"]["S2"]["mentions"]
        self.assertIn(("100", "%"), {(m["raw"], m["unit"]) for m in s2})
        s3 = self.out["scenarios"]["S3"]["mentions"]
        vals = {(m["raw"], m["value"], m["unit"]) for m in s3 if m["kind"] in ("number", "percent")}
        self.assertIn(("1,800", 1800, "PCS"), vals)
        self.assertIn(("2,000", 2000, "PCS"), vals)
        self.assertIn(("−100.000", -100.0, "KG"), vals)
        self.assertIn(("0.12", 0.12, "mm"), vals)
        self.assertIn(("8", 8, "%"), vals)
        self.assertIn(("10", 10, "%"), vals)

    def test_deterministic(self):
        again = extract_corpus(CORPUS)
        self.assertEqual(again["scenarios"], self.out["scenarios"])
        self.assertEqual(again["total"], self.out["total"])

    def test_answer_untouched_and_offsets_roundtrip(self):
        for key, rec in CORPUS["scenarios"].items():
            ans = rec["answer"]
            for m in self.out["scenarios"][key]["mentions"]:
                self.assertEqual(ans[m["start"]:m["end"]], m["raw"])
                self.assertEqual(m["id"], "M%04d" % (self.out["scenarios"][key]["mentions"].index(m) + 1))


if __name__ == "__main__":
    unittest.main()
