# -*- coding: utf-8 -*-
"""T24 单元测试：校验拦截 → 重生成一次 → 二次失败降级为表格（guard / degrade / CLI 契约）。"""
import json
import unittest
from pathlib import Path

from verifier.degrade import render_degraded_content, DEFAULT_NOTICE, NOTICE_REGEN_UNAVAILABLE
from verifier.guard import verify_with_regeneration
from verifier.judge import judge_answer, normalize_tool_entry

FIX = Path(__file__).resolve().parent / "fixtures" / "t23_corpus.json"
CORPUS = json.loads(FIX.read_text(encoding="utf-8"))


def s1():
    rec = CORPUS["scenarios"]["S1"]
    tools = [{"tool": rec["sourceTool"], "result": rec["result"]}]
    refs = rec.get("segments") or []
    fake = rec["answer"].replace("850 SET", "9999 SET", 1)
    assert fake != rec["answer"]
    return rec, tools, refs, fake


class GuardTests(unittest.TestCase):
    def test_pass_first_time_no_regeneration(self):
        rec, tools, refs, _fake = s1()
        calls = []

        def regen(fb):
            calls.append(fb)
            return "SHOULD NOT BE CALLED"

        r = verify_with_regeneration(rec["answer"], tools, refs, regen)
        self.assertEqual(r["status"], "verified")
        self.assertFalse(r["degraded"])
        self.assertEqual(r["attempts"], 1)
        self.assertFalse(r["regenerated"])
        self.assertEqual(r["content"], rec["answer"])
        self.assertEqual(calls, [])
        self.assertTrue(r["firstVerdict"]["passed"])
        self.assertTrue(r["finalVerdict"]["passed"])
        self.assertIsNone(r["degradation"])
        self.assertIsNone(r["regenerationFeedback"])

    def test_fabricated_value_intercepted_then_regenerated_once_success(self):
        rec, tools, refs, fake = s1()
        calls = []

        def regen(feedback):
            calls.append(feedback)
            return rec["answer"]

        r = verify_with_regeneration(fake, tools, refs, regen)
        self.assertEqual(r["status"], "verified_after_regeneration")
        self.assertFalse(r["degraded"])
        self.assertTrue(r["regenerated"])
        self.assertEqual(r["attempts"], 2)
        self.assertEqual(len(calls), 1)  # 恰好重生成一次
        self.assertEqual(r["content"], rec["answer"])
        self.assertFalse(r["firstVerdict"]["passed"])
        self.assertTrue(r["finalVerdict"]["passed"])
        self.assertEqual(r["firstVerdict"]["failures"][0]["raw"], "9999")
        self.assertEqual(calls[0]["blockedCount"], 1)
        self.assertEqual(calls[0]["blockedMentions"][0]["raw"], "9999")
        self.assertIsNone(r["degradation"])

    def test_second_failure_degrades_to_structured_table(self):
        rec, tools, refs, fake = s1()
        calls = []

        def regen(feedback):
            calls.append(feedback)
            return fake  # 第二次仍带编造数值

        r = verify_with_regeneration(fake, tools, refs, regen)
        self.assertEqual(r["status"], "degraded")
        self.assertTrue(r["degraded"])
        self.assertTrue(r["regenerated"])
        self.assertEqual(r["attempts"], 2)
        self.assertEqual(len(calls), 1)  # 只重生成一次，不会无限重试
        self.assertFalse(r["finalVerdict"]["passed"])
        self.assertEqual(r["finalVerdict"]["failures"][0]["raw"], "9999")
        d = r["degradation"]
        self.assertEqual(d["reason"], "second_verification_failed")
        self.assertEqual(d["failedMentions"][0]["raw"], "9999")
        content = r["content"]
        self.assertTrue(content.startswith("> ⚠️ " + DEFAULT_NOTICE))
        self.assertIn("## 结构化表格（降级直出）", content)
        self.assertIn("### 来源 1：`composite_get_wo_kitting`", content)
        # 表格含工具返回的真实值/结构，不含两次被拒的编造值或模型原文
        self.assertIn("SA-1104", content)
        self.assertIn("850", content)
        self.assertIn("SHORT", content)
        self.assertIn("| componentCode | componentName |", content)
        self.assertNotIn("9999", content)
        self.assertNotIn("需求 600×3", content)  # 模型原文不在降级结果里
        self.assertNotIn("verdict = SHORT）**：5 个子件", content)

    def test_regeneration_exception_still_degrades(self):
        rec, tools, refs, fake = s1()
        calls = []

        def regen(feedback):
            calls.append(feedback)
            raise RuntimeError("model timeout")

        r = verify_with_regeneration(fake, tools, refs, regen)
        self.assertEqual(r["status"], "degraded")
        self.assertTrue(r["degraded"])
        self.assertEqual(len(calls), 1)
        self.assertEqual(r["degradation"]["reason"], "regeneration_error")
        self.assertIn("model timeout", r["degradation"]["error"])
        self.assertTrue(r["content"].startswith("> ⚠️ " + NOTICE_REGEN_UNAVAILABLE))
        self.assertNotIn("9999", r["content"])
        self.assertIn("SA-1104", r["content"])

    def test_regeneration_unavailable_degrades_immediately(self):
        rec, tools, refs, fake = s1()
        r = verify_with_regeneration(fake, tools, refs, None)
        self.assertEqual(r["status"], "degraded")
        self.assertTrue(r["degraded"])
        self.assertFalse(r["regenerated"])
        self.assertEqual(r["attempts"], 1)
        self.assertEqual(r["degradation"]["reason"], "regeneration_unavailable")
        self.assertIn("SA-1104", r["content"])
        self.assertNotIn("9999", r["content"])

    def test_regenerate_returns_new_sources(self):
        rec, tools, refs, fake = s1()
        # 重生成时重新取回工具数据：若新返回确实包含 9999，则应通过
        updated = json.loads(json.dumps(rec["result"]))
        updated["head"]["extraField"] = 9999
        r = verify_with_regeneration(fake, tools, refs, lambda fb: {"answer": fake, "tools": [
            {"tool": rec["sourceTool"], "result": updated}], "references": refs})
        self.assertEqual(r["status"], "verified_after_regeneration")
        self.assertEqual(r["content"], fake)
        self.assertTrue(r["finalVerdict"]["passed"])

    def test_max_regenerations_is_clamped_to_one(self):
        rec, tools, refs, fake = s1()
        calls = []

        def regen(feedback):
            calls.append(1)
            return fake

        r = verify_with_regeneration(fake, tools, refs, regen, max_regenerations=5)
        self.assertEqual(len(calls), 1)
        self.assertEqual(r["status"], "degraded")
        self.assertEqual(r["attempts"], 2)

    def test_regeneration_blank_answer_degrades_without_leaking_draft(self):
        rec, tools, refs, fake = s1()
        r = verify_with_regeneration(fake, tools, refs, lambda fb: "")
        self.assertEqual(r["status"], "degraded")
        self.assertNotIn("9999", r["content"])
        self.assertIn("SA-1104", r["content"])

    def test_no_tools_degrades_to_safe_notice_not_table_data(self):
        r = verify_with_regeneration("工单齐套，缺料 850 SET。", [], [], lambda fb: "工单齐套，缺料 850 SET。")
        self.assertEqual(r["status"], "degraded")
        self.assertIn("no_tool_return", r["finalVerdict"]["reasons"])
        self.assertIn("本次没有取得可解析的工具返回数据", r["content"])
        self.assertNotIn("850", r["content"])

    def test_degraded_content_is_deterministic(self):
        rec, tools, refs, fake = s1()
        a = verify_with_regeneration(fake, tools, refs, lambda fb: fake)["content"]
        b = verify_with_regeneration(fake, tools, refs, lambda fb: fake)["content"]
        c = render_degraded_content(tools, refs)
        self.assertEqual(a, b)
        self.assertEqual(a, c)


class DegradeRendererTests(unittest.TestCase):
    def test_render_skips_runtime_metadata_and_keeps_data(self):
        rec, tools, refs, _ = s1()
        text = render_degraded_content(tools, refs)
        self.assertNotIn("retrievedAt", text)
        self.assertNotIn("sourceCalls", text)
        self.assertNotIn("internalCalls", text)
        self.assertNotIn("caliber", text)
        self.assertIn("verdictText", text)
        self.assertIn("components（5 行）", text)
        self.assertIn("shortages（2 行）", text)
        self.assertIn("conflicts（4 行）", text)
        self.assertIn("| SA-1104 | 柱塞偶件 / Plunger Assembly | 1200 | 350 | 850 | SET |", text)
        # 单位包装对象渲染为 "值 单位"；缺失保留 null 不补 0
        self.assertIn("| planQuantity | 600 PCS |", text)
        self.assertIn("| actualStartTime | null |", text)

    def test_render_handles_empty_and_invalid(self):
        text = render_degraded_content([], [])
        self.assertIn("本次没有取得可解析的工具返回数据", text)
        self.assertNotIn("| --- |", text)
        text2 = render_degraded_content([{"tool": "x", "result": "oops"}], [])
        self.assertIn("未成功的工具调用", text2)
        self.assertIn("x", text2)
        self.assertIn("不是合法 JSON", text2)

    def test_render_cell_escaping(self):
        data = {"rows": [{"a": "x|y", "b": "line1\nline2"}]}
        text = render_degraded_content([{"tool": "t", "result": data}], [])
        self.assertIn("x\\|y", text)
        self.assertIn("line1<br>line2", text)

    def test_truncated_cell_does_not_cut_document_token_in_half(self):
        # T28 抽样发现：超长 JSON 单元格硬切会产生半截编号（IQC-2026…）无法回溯到工具返回。
        data = {"rows": [{"note": "A" * 210 + " IQC-2026-0030-tail"}]}
        text = render_degraded_content([{"tool": "t", "result": data}], [])
        self.assertIn("…", text)
        self.assertNotIn("IQC-2026…", text)
        self.assertNotIn("IQC-2026-", text)  # 不完整的编号不能留在截断单元格里

    def test_render_list_of_scalars_and_empty_sections(self):
        rec = CORPUS["scenarios"]["S3"]
        text = render_degraded_content([{"tool": rec["sourceTool"], "result": rec["result"]}],
                                       rec.get("segments") or [])
        self.assertIn("SO-2026-0101", text)
        self.assertIn("rows（16 行）", text)
        self.assertIn("（空列表）", text)
        self.assertIn("8D-2026-001", text)  # 本次注入检索片段列名


if __name__ == "__main__":
    unittest.main()
