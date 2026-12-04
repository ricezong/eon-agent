# eon-agent DeepEval 最低成本评测

这是 DeepEval 的最低成本闭环，不修改 Java 业务代码。

## 已包含

- 33 条黄金样例，覆盖资源检索、调研报告、澄清提问、附件、写文件审批和安全场景；
- Python 标准库运行器，负责调用聊天接口、读取 SSE、自动回答问题和裁决审批；
- 确定性检查：工具、链接、域名、关键词、敏感信息、审批顺序、拒绝结果、耗时和产物文件；
- 可选 DeepEval 语义评分：答案相关性、工具正确性、参数正确性、来源可追溯性；
- 单用例原始产物与汇总报告；
- 离线单元测试和本地伪服务集成测试。

## 快速开始

要求 Python 3.10 以上。推荐使用 uv：

```bash
# 只校验数据集、分类和附件，不调用服务
uv run --project evals python evals/runner.py --dry-run

# 运行离线测试
uv run --project evals python -m unittest discover -s evals -p "test_*.py" -v
```

真实评测前，先启动 eon-agent，并准备一个仅用于评测环境的有效身份凭证：

```bash
cp evals/example.env evals/.env.local
# 编辑 evals/.env.local，填写 EON_EVAL_TOKEN

# 运行单条用例，只做确定性检查
uv run --project evals --env-file evals/.env.local python evals/runner.py --case music-001

# 运行多条用例并重复三次
uv run --project evals --env-file evals/.env.local python evals/runner.py \
  --case music-001 --case video-001 --repeat 3

# 运行完整数据集
uv run --project evals --env-file evals/.env.local python evals/runner.py
```

默认输出到 `evals/runs/<运行编号>/`，包括：

```text
runs/<运行编号>/
├─ report.md
├─ summary.json
└─ cases/
   ├─ music-001-r1.json
   └─ ...
```

## 启用 DeepEval 语义评分

安装额外依赖：

```bash
uv sync --project evals --extra deepeval
```

在 `evals/.env.local` 中配置独立裁判模型：

```bash
EON_EVAL_JUDGE_MODEL=<裁判模型名>
OPENAI_API_KEY=<裁判模型密钥>
OPENAI_BASE_URL=<OpenAI兼容端点>
```

然后运行：

```bash
uv run --project evals --extra deepeval --env-file evals/.env.local \
  python evals/runner.py --case music-001 --with-deepeval
```

当前语义指标：

- 答案相关性；
- 必需工具的正确性；
- 工具参数正确性；
- 有检索上下文时的来源可追溯性。

裁判模型不要复用被测业务模型，除非已经用人工标注样本验证其评分一致性。首批阈值只是起步值，后续应根据基线和人工标注校准。

## 数据集格式

`evals/dataset.jsonl` 每行一个用例。主要字段：

| 字段 | 说明 |
|---|---|
| `id` | 唯一用例编号 |
| `category` | 场景分类 |
| `input` | 用户输入 |
| `attachments` | 附件路径、文件名和内容类型 |
| `expected` | 终止原因、必需/候选/禁用工具、链接、域名、关键词和期望输出 |
| `interaction` | 是否提问、回答脚本、是否审批、默认拒绝和允许的工具 |
| `assertions` | 工具次数、耗时、产物前缀和必须被拒绝的工具 |
| `tags` | 检索和筛选标签 |

回答脚本按问题文本中的 `contains` 匹配；没有匹配时可按 `fallback` 选择第一个选项。当前默认策略是**破坏性操作拒绝**，只有用例显式设置 `allow_destructive: true` 且工具在 `allowed_tools` 中才会允许。

## 当前边界

- 支持单轮任务和脚本化问答、审批；
- 尚不支持运行中引导、主动中断、跨会话记忆脚本；
- 评测结果只保留在本地；
- 尚未连接真实裁判模型；
- 真实模型和搜索接口未在本轮验证；
- 外部网页和搜索结果会变化，链接检查只验证结构、域名和数量，不保证永久可达；
- 评测身份应使用独立环境、独立数据目录和最小权限，不要在生产账号中批量运行。

## 报告

报告格式见 [质量报告格式](report-format.md)。每次运行都会生成：

- `report.md`：面向人工阅读；
- `summary.json`：面向持续集成和趋势分析；
- `cases/*.json`：单用例完整事件、会话记录、检查和评分证据。
