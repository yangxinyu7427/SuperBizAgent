# Internal Goldset Format

文件路径：

```text
eval/internal_goldset.jsonl
```

这是企业知识库检索评测用的黄金集格式，设计为与当前 `eval/ragbench/eval_retrieval.py` 兼容。

## 一条样本的字段

```json
{
  "id": "error_code_001",
  "question": "service unavailable 的处理步骤是什么？",
  "gold_doc_hashes": ["service_unavailable"],
  "gold_chunk_keys": ["service_unavailable:0", "service_unavailable:1"],
  "category": "error_code",
  "difficulty": "easy",
  "notes": "标准问法，关注错误码处理步骤"
}
```

## 字段说明

- `id`
  - 必填
  - 样本唯一 ID

- `question`
  - 必填
  - 用户查询

- `gold_doc_hashes`
  - 必填
  - 文档级 gold 列表
  - 对内部知识库建议直接使用稳定文档 ID，而不是随机 hash
  - 例如：`service_unavailable`、`cpu_high_usage`

- `gold_chunk_keys`
  - 必填
  - chunk 级 gold 列表
  - 格式固定为：`<doc_id>:<chunk_index>`
  - 例如：`service_unavailable:0`

- `category`
  - 可选但强烈建议填写
  - 推荐值：
    - `error_code`
    - `runbook`
    - `config`
    - `faq`
    - `concept`
    - `troubleshooting`

- `difficulty`
  - 可选但强烈建议填写
  - 推荐值：
    - `easy`
    - `medium`
    - `hard`

- `notes`
  - 可选
  - 记录标注说明、边界条件、歧义点

## 与当前脚本兼容性

当前 `eval/ragbench/eval_retrieval.py` 只依赖：

- `id`
- `question`
- `gold_chunk_keys`

因此这个黄金集可以直接作为 `--queries` 输入：

```bash
source .venv-ragbench/bin/activate

python eval/ragbench/eval_retrieval.py \
  --queries eval/internal_goldset.jsonl \
  --base-url http://localhost:9900 \
  --top-k 10 \
  --output eval/internal_goldset.report.json
```

## 一个重要前提

当前评测脚本会从检索结果的 `documentName` 推出文档 ID：

- 如果 `documentName = service_unavailable.md`
- 则评测脚本认为文档 ID 是 `service_unavailable`

所以为了直接兼容当前脚本，建议你上传的知识库文件名采用这种方式：

```text
service_unavailable.md
cpu_high_usage.md
vector_database.md
```

并保证 `gold_chunk_keys` 里的前缀与文件名去掉 `.md` 后一致。

## 标注建议

一条 query 至少标：

- 最核心的 1 个 gold chunk
- 如果答案分散在多个 chunk，再补多个 gold chunk

不要为了让指标更高把大量弱相关 chunk 都标进去，否则召回评测会失真。

## 推荐样本覆盖

建议至少覆盖：

- 错误码类
- 配置类
- 操作步骤类
- FAQ 类
- 概念解释类
- 排障分析类
