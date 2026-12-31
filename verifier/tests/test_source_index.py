# -*- coding: utf-8 -*-
"""来源索引单元测试。"""
import json
import unittest
from pathlib import Path

from verifier.source_index import build_source_index, build_reference_index

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8"))


class SourceIndexUnitTests(unittest.TestCase):
    def setUp(self):
        self.data = {
            "found": True,
            "head": {"workOrderNo": "WO-1", "planQuantity": {"value": 600, "unit": "PCS"}},
            "components": [
                {"componentCode": "SA-1104",
                 "required": {"value": 1200, "unit": "SET"},
                 "shortage": {"value": 850, "unit": "SET"}},
                {"componentCode": "RM-0004",
                 "required": {"value": 2400, "unit": "PCS"},
                 "shortage": {"value": 800, "unit": "PCS"}},
            ],
            "counts": [{"k": "X", "v": 2}, {"k": "Y", "v": 3}, {"k": "X", "v": 5}],
            "warnings": [{"code": "MISSING", "detail": "规格未维护：返回 null（DT-001），共 3 条。"}],
            "sourceCalls": [{"tool": "wms_query_material_stock", "ok": True, "elapsedMs": 5}],
            "retrievedAt": "2026-12-21T10:00:00+08:00",
            "caliber": "口径里也有数字 600，但不是数据来源",
        }
        self.idx = build_source_index("S1", "composite_get_wo_kitting", self.data)

    def test_leaves_and_units(self):
        by_path = {l.path: l for l in self.idx.leaves}
        l = by_path["components[0].shortage.value"]
        self.assertEqual((l.value, l.unit, l.key, l.parent_key), (850, "SET", "value", "shortage"))
        self.assertIn("SA-1104", l.tokens)
        self.assertEqual(by_path["head.planQuantity.value"].unit, "PCS")
        self.assertEqual(by_path["head.planQuantity.value"].template, "head.planQuantity.value")

    def test_derived_length_group_count_sum(self):
        d = {(e.path): e for e in self.idx.derived}
        self.assertEqual(d["components#length"].value, 2)
        self.assertEqual(d["counts#length"].value, 3)
        # 按字段分组计数
        gc = [e for e in self.idx.derived if e.kind == "group_count" and e.path.startswith("counts[k=")]
        self.assertTrue(gc)
        self.assertEqual({e.label: e.value for e in gc}, {"k=X": 2, "k=Y": 1})
        sums = [e for e in self.idx.derived if e.kind == "sum" and e.path == "counts[].v.sum"]
        self.assertEqual(len(sums), 1)
        self.assertEqual(sums[0].value, 10)

    def test_text_numbers_and_tokens(self):
        # 长文本字段里的数字（600 在口径里不算；DT-001 里的数字也不是数值候选）
        vals = set()
        for k, lst in self.idx.text_nums.items():
            for te in lst:
                vals.add((te.leaf.path, te.value))
        self.assertIn(("warnings[0].detail", 3), vals)  # 文本里的 3 条
        self.assertFalse([v for p, v in vals if p == "warnings[0].detail" and v == 1])  # DT-001 是编号，不拆成数值
        self.assertIn("DT-001", self.idx.token_leaves)
        self.assertTrue(any(l.path == "warnings[0].detail" for l in self.idx.token_leaves["DT-001"]))

    def test_bookkeeping_skipped(self):
        paths = {l.path for l in self.idx.leaves}
        # T24：retrievedAt 是工具真实返回字段（模型引用取回时间时可核对），不再跳过；
        # caliber（口径说明）/ elapsedMs（耗时计量）仍不作为业务来源。
        self.assertTrue(any(p.startswith("retrievedAt") for p in paths))
        self.assertFalse(any(p.startswith("caliber") for p in paths))
        self.assertFalse(any(p.endswith("elapsedMs") for p in paths))
        # sourceCalls 的数组长度仍可作为「11 次调用」的来源候选
        self.assertTrue(any(e.path == "sourceCalls#length" and e.value == 1 for e in self.idx.derived))

    def test_item_no_and_seq_indexed(self):
        data = {"rows": [{"seq": 1, "itemNo": 10, "qty": 5}, {"seq": 2, "itemNo": 20, "qty": 6}]}
        idx = build_source_index("T", "tool", data)
        by_path = {l.path: l for l in idx.leaves}
        self.assertEqual(by_path["rows[0].itemNo"].value, 10)
        self.assertEqual(by_path["rows[1].seq"].value, 2)

    def test_real_index(self):
        s1 = build_source_index("S1", "composite_get_wo_kitting", CORPUS["scenarios"]["S1"]["result"])
        by_path = {l.path: l for l in s1.leaves}
        self.assertEqual(by_path["head.planQuantity.value"].value, 600)
        self.assertEqual(by_path["components[1].shortage.value"].value, 850)
        self.assertEqual(by_path["components[1].shortage.value"].unit, "SET")
        self.assertIn("SA-1104", by_path["components[1].shortage.value"].tokens)
        self.assertIn(4, [e.value for e in s1.derived if e.path == "conflicts#length"])
        self.assertIn(5, [e.value for e in s1.derived if e.path == "components#length"])
        s3 = build_source_index("S3", "composite_get_batch_trace", CORPUS["scenarios"]["S3"]["result"])
        self.assertTrue(any(e.path == "rows[recordType=PROCESS_DEFECT].count" and e.value == 4 for e in s3.derived))
        s3_by_path = {l.path: l for l in s3.leaves}
        self.assertEqual(s3_by_path["head.inQty"].value, 7416)
        self.assertEqual(s3_by_path["head.outQty"].value, 7516)
        self.assertEqual(s3_by_path["head.inQty"].unit, "KG")

    def test_reference_index(self):
        s3 = CORPUS["scenarios"]["S3"]
        ri = build_reference_index(s3["segments"])
        self.assertEqual(len(ri.docs), 6)
        # 0.12 只在 8D-2026-001 片段里
        docs = {doc.document.split("_")[0] for doc, m in ri.nums.get(0.12, [])}
        self.assertEqual(docs, {"8D-2026-001"})
        # 8D-2026-001 作为编号出现在片段
        self.assertTrue(any(d.document.startswith("8D-2026-001") for d, m in ri.doc_mentions.get("8D-2026-001", [])))


if __name__ == "__main__":
    unittest.main()
