# -*- coding: utf-8 -*-
"""T53 ValidatedDataset 构造器单元测试（纯合成输入，不依赖数据库/模型/服务）。"""
import json
import unittest

from verifier.dataset import build_dataset, canonical_json, dataset_fingerprint

AT = "2026-12-23T15:00:00+08:00"


def ds(tools, turn="t1", at=AT, mode="FIRST_PASS"):
    return build_dataset(turn, tools, validated_at=at, validation_mode=mode)


class DatasetBuilderTest(unittest.TestCase):

    def test_canonical_json_and_fingerprint(self):
        self.assertEqual(canonical_json({"b": 1, "a": "中"}), '{"a":"中","b":1}')
        self.assertEqual(dataset_fingerprint([{"b": 1, "a": 2}]), dataset_fingerprint([{"a": 2, "b": 1}]))
        self.assertNotEqual(dataset_fingerprint([{"a": 1}]), dataset_fingerprint([{"a": 2}]))

    def test_fingerprint_independent_of_validated_at_and_turn(self):
        tools = [{"tool": "composite_get_wo_kitting", "result": {"components": [{"x": 1}]}}]
        a = ds(tools, turn="1", at=AT)
        b = ds(tools, turn="2", at="2099-01-01T00:00:00+08:00")
        self.assertEqual(a["dataRef"]["datasetFingerprint"], b["dataRef"]["datasetFingerprint"])
        self.assertEqual(a["rows"], b["rows"])
        self.assertNotEqual(a["dataRef"], b["dataRef"])

    def test_flatten_nested_object_null_preserved_array_not_scalar(self):
        payload = {"components": [
            {"code": "A", "req": {"value": 5, "unit": "PCS"}, "tags": ["x", "y"]},
            {"code": "B", "req": {"value": None, "unit": "SET"}},
        ]}
        d = ds([{"tool": "composite_get_wo_kitting", "result": payload}])
        self.assertEqual([f["path"] for f in d["fields"]], ["code", "req.value", "req.unit"])
        self.assertEqual(d["rows"], [{"code": "A", "req.value": 5, "req.unit": "PCS"},
                                     {"code": "B", "req.value": None, "req.unit": "SET"}])
        self.assertEqual(d["missing"], {"nullCells": 1, "fieldsWithNull": ["req.value"]})
        self.assertEqual(d["source"], {"callSeq": 1, "tool": "composite_get_wo_kitting", "pointer": "/components", "rowCount": 2})
        self.assertEqual(d["rowPointers"], ["/components/0", "/components/1"])
        self.assertEqual(next(f for f in d["fields"] if f["path"] == "req.value")["pointer"], "req/value")

    def test_conflicts_preserved_by_pointer_and_deduped_across_retry(self):
        payload = {"components": [{"code": "A"}], "conflicts": [{"topic": "T", "sideA": "x", "sideB": "y"}],
                   "warnings": [{"code": "W", "detail": "d"}], "retrievedAt": "2026-12-23T00:00:00+08:00"}
        retry = json.loads(json.dumps(payload)); retry["retrievedAt"] = "2026-12-23T00:00:05+08:00"
        d = ds([{"tool": "composite_get_wo_kitting", "result": payload},
                {"tool": "composite_get_wo_kitting", "result": retry}], mode="REGENERATED_PASS")
        self.assertEqual(len(d["sources"]), 2)
        self.assertEqual(d["source"]["callSeq"], 2)
        self.assertEqual(len(d["conflicts"]), 1)
        self.assertEqual(d["conflicts"][0], {"callSeq": 1, "tool": "composite_get_wo_kitting",
                                             "pointer": "/conflicts/0", "value": {"topic": "T", "sideA": "x", "sideB": "y"}})
        self.assertEqual(len(d["warnings"]), 1)
        self.assertEqual(d["warnings"][0]["pointer"], "/warnings/0")

    def test_metadata_tool_never_primary_and_quality_prefers_defect_rows(self):
        meta = {"tool": "composite_get_sources", "result": {"views": {"kitting": "x"}, "rows": [{"fake": 1}]}}
        k = ds([{"tool": "composite_get_wo_kitting", "result": {"components": [{"code": "A"}]}}, meta])
        self.assertEqual(k["source"]["tool"], "composite_get_wo_kitting")
        self.assertEqual(k["rows"], [{"code": "A"}])
        q = ds([{"tool": "composite_get_wo_quality", "result": {"steps": [{"stepNo": 1}],
                                                              "defectRows": [{"defectCode": "D-1"}]}}])
        self.assertEqual(q["source"]["pointer"], "/defectRows")
        self.assertEqual(q["rows"], [{"defectCode": "D-1"}])

    def test_empty_invalid_and_missing_tools_states(self):
        self.assertEqual(ds([])["status"], "TOOL_MISSING")
        self.assertEqual(ds([{"tool": "x", "result": "not-json"}])["status"], "QUERY_FAILED")
        empty = ds([{"tool": "x", "result": {"rows": []}}])
        self.assertEqual(empty["status"], "EMPTY_RESULT")
        self.assertEqual(empty["rowCount"], 0)
        self.assertEqual(empty["dataRef"]["datasetFingerprint"], dataset_fingerprint([]))

    def test_all_null_numeric_measure_is_unknown_not_zero(self):
        d = ds([{"tool": "composite_get_wo_kitting", "result": {"components": [{"value": None}, {"value": None}]}}])
        self.assertTrue(all(r["value"] is None for r in d["rows"]))
        self.assertEqual(d["missing"]["nullCells"], 2)
        self.assertNotIn(0, d["rows"][0].values())


if __name__ == "__main__":
    unittest.main()
