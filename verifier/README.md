# starPivot Verifier

starPivot 的确定性输出校验器：对模型回答中的数值、单据号、日期、编码与来源字段做离线/在线校验，并支持冲突、缺失、推断值与降级输出。

- 纯 Python 标准库实现，不调用模型、不写业务数据；
- 输出判定结果、引用列表、失败明细与回灌反馈；
- 校验失败时最多重生成一次，仍失败则使用工具返回渲染为 Markdown 结构化表格；
- 被 Java 侧 `AiVerifierService` 通过子进程调用（`python -X utf8 -m verifier ...`）。

## 目录

```text
verifier/
├── verifier/
│   ├── extractor.py      # 从答案抽取数值、单号、日期、编码等 mention
│   ├── source_index.py   # 工具返回摊平与来源检索索引
│   ├── candidates.py     # 为 claim 匹配来源字段候选
│   ├── judge.py          # 逐条判定、生成引用与失败反馈
│   ├── degrade.py        # 工具返回 → Markdown 降级表格
│   ├── dataset.py        # 已校验数据集契约与指纹
│   ├── guard.py          # 通过 / 重生成一次 / 降级流程
│   ├── semantics.py      # 冲突、缺失、推断等语义检查
│   └── pipeline.py / __main__.py # CLI 入口
└── tests/                # unittest 单测与回归用例
```

## 本地测试

```bash
cd verifier
python -m unittest discover -s tests -v
```

## CLI

```bash
# 判定：stdin 传入 JSON，stdout 输出 verdict JSON
python -X utf8 -m verifier judge < payload.json

# 降级：stdin 传入 JSON，stdout 输出 {"format":"markdown","content":"..."}
python -X utf8 -m verifier degrade < payload.json

# 抽取
python -X utf8 -m verifier extract --corpus input.json --out output.json
```

主要 Python API：

```python
from verifier.judge import judge_answer
from verifier.guard import verify_with_regeneration
from verifier.degrade import render_degraded_content
```

Java 基座的 `application-local.yaml` 默认启用 Verifier，并通过 `STARPIVOT_VERIFIER_HOME` 查找本目录（默认 `../verifier`，相对于后端启动目录）。`dev` profile 如需启用，请在配置中设置 `starpivot.verifier.enable: true`；不使用该能力时可设为 `false`。
