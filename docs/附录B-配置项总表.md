# 附录 B 配置项总表

本表按 `application.yml` 与实际绑定类整理，覆盖 `agent.engine.*`（引擎契约）、`eon.*`（宿主业务）、`eon.token-quota.*`（额度账户）以及 `server`/`spring` 的运行参数。表中「本项目值」指仓库内 `src/main/resources/application.yml` 的显式值；「内核默认」指 `RuntimeConfig` 的缺省值，未显式设置时生效。配置文件里的 `${...}` 是环境变量占位符，冒号后为缺省值。

> 修改原则：引擎行为优先改 `agent.engine.*`，宿主行为改 `eon.*`；密钥只从环境变量注入，不写进 yml。配置在启动时绑定，修改后必须重启，没有热更新。

## B.1 引擎参数 `agent.engine.*`

### B.1.1 循环与工具调度 `loop`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.loop.max-turns` | `50` | `30` | 单次 run 的最大轮次；达到后以轮次上限收尾，防止无限循环 |
| `agent.engine.loop.tool-parallelism` | `4` | `4` | 普通工具池的并发度；写类工具按提交顺序串行，不受此值放大 |
| `agent.engine.loop.fast-tool-parallelism` | `8` | `8` | 只读/检索快池并发度；与普通池分开，避免慢写阻塞检索 |
| `agent.engine.loop.tool-timeout` | `30s` | `30s` | 池化工具的默认超时；工具可用 `timeout()` 覆盖，排队时间也计入预算 |
| `agent.engine.loop.repeated-tool-call-threshold` | `5` | `3` | 同一工具调用重复达到阈值后注入纠正提示，抑制死循环 |

### B.1.2 上下文预算 `budget`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.budget.max-context-tokens` | `400000` | `400000` | 上下文窗口上限；≤0 关闭压缩 |
| `agent.engine.budget.output-reserve-tokens` | `12000` | `16000` | 为模型输出预留的 token，不参与输入预算 |
| `agent.engine.budget.safety-ratio` | `0.05` | `0.05` | 按窗口比例预留的安全余量 |
| `agent.engine.budget.safety-fixed-tokens` | 未设置 | `13000` | 固定安全余量；与比例余量共同决定摘要阈值 |
| `agent.engine.budget.image-token-estimate` | 未设置 | `1000` | 单张图片的估算 token，用于本地估量 |
| `agent.engine.budget.content-ref-token-estimate` | 未设置 | `64` | 单个内容引用的估算 token |

### B.1.3 窗口保护 `window`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.window.tail-guard-blocks` | `12` | `12` | 尾部保护区块数；摘要不得覆盖当前轮次的调用链 |
| `agent.engine.window.thinking-replay-turns` | `2` | `2` | 回放时保留最近几轮思维链，更早的清除以节省窗口 |

### B.1.4 工具结果落盘 `spill`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.spill.spill-threshold-chars` | `64000` | `64000` | 工具结果超过该字符数时落盘，转录只留引用 |
| `agent.engine.spill.spill-keep-chars` | `8000` | `8000` | 落盘后仍在转录中保留的预览字符数 |

### B.1.5 压缩与摘要 `compaction`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.compaction.summarize-max-input-chars` | `200000` | `200000` | 单次摘要请求的输入上限，超出分段 |
| `agent.engine.compaction.summarize-max-output-chars` | `15000` | `15000` | 摘要输出上限；九段结构必须完整 |
| `agent.engine.compaction.compaction-max-failures` | `3` | `3` | 连续失败达到该值后熔断，之后每 3 次放行一次试探 |
| `agent.engine.compaction.min-prunable-threshold-tokens` | `8000` | `8000` | 可掩码工具结果的最小估算 token，太小的结果不值得掩码 |
| `agent.engine.compaction.micro-protection-threshold-tokens` | `40000` | `40000` | 开始做 MICRO 掩码的阈值；到摘要阈值之前只掩码 |
| `agent.engine.compaction.summarize-user-verbatim-chars` | 未设置 | `2000` | 摘要中用户原话的最大保留字符数 |

### B.1.6 渐进披露 `disclosure`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.disclosure.skill-listing-budget-ratio` | 未设置 | `0.05` | 技能清单占上下文预算的比例上限 |
| `agent.engine.disclosure.attachment-max-chars` | 未设置 | `2000` | 单个附件卡在上下文中展示的最大字符数 |

### B.1.7 会话缓存 `session`

| 配置键 | 本项目值 | 内核默认 | 作用与边界 |
|---|---|---|---|
| `agent.engine.session.session-idle-ttl` | `30m` | `120m` | 空闲会话的缓存 TTL；读不续期，run 起止时 retime，RUNNING 不过期 |
| `agent.engine.session.session-cache-max-size` | `100` | `0`（不限） | 缓存最大会话数；超出按 Caffeine 策略淘汰 |

### B.1.8 不由 `agent.engine.*` 绑定的运行参数

`RuntimeConfig` 还有两个字段由宿主直接设置，`EngineProperties` 不提供对应键：

| 字段 | 本项目取值 | 作用 |
|---|---|---|
| `autoApproveDestructive` | `false` | 破坏性操作必须经审批，不允许自动放行 |
| `maxBudgetTokens` | 取 `eon.budget.max_tokens`（默认 `0`） | 单会话累计 token 预算；0 表示不限，总量控制交给额度账户 |

## B.2 宿主参数 `eon.*`

### B.2.1 身份与后管

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.identity.base_url` | `${EON_SCAN_BASE_URL:https://scan.kong.gz.cn}` | 默认扫码服务地址 | 远程验签 endpoint 的前缀 |
| `eon.identity.timeout_seconds` | `5` | 正数，默认 `5` | 单次验签的读超时 |
| `eon.identity.connect_timeout_seconds` | `2` | 正数，默认 `2` | 验签连接超时 |
| `eon.identity.cache_max_size` | `10000` | 正数，默认 `10000` | 验签结果缓存条目上限；TTL 由 token 的 `exp` 决定 |
| `eon.admin.subs` | `${EON_ADMIN_SUBS:}`（空） | 空列表 | 管理员 `sub` 白名单，逗号分隔；为空时 `/api/v1/admin/**` 一律 403 |

### B.2.2 模型 `llm`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.llm.base_url` | `${EON_LLM_BASE_URL:https://token-plan-cn.xiaomimimo.com/v1}` | 必填端点 | OpenAI 兼容端点，客户端会归一化 `/v1` 与尾部斜杠 |
| `eon.llm.api_key` | `${EON_LLM_API_KEY:}` | 空 | 只从环境变量注入；为空时模型调用失败 |
| `eon.llm.model` | `${EON_LLM_MODEL:mimo-v2.6-flash}` | 必填模型名 | 请求体 `model` 字段 |
| `eon.llm.temperature` | `0.7` | ≤0 回退 `0.7` | 采样温度 |
| `eon.llm.timeout_seconds` | `300` | 正数，默认 `300` | 请求级超时；流式 body 另受 120 秒空闲看门狗保护 |
| `eon.llm.connect_timeout_seconds` | `10` | 正数，默认 `10` | 建连超时 |
| `eon.llm.max_output_tokens` | `12000` | 正数，默认 `12000` | 请求体输出上限，与引擎的 `output-reserve` 相互独立 |

### B.2.3 检索与阅读 `web_search` / `reader`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.web_search.default_source` | `tavily` | 空回退 `tavily` | `web_search` 未显式传 `source` 时的默认源 |
| `eon.web_search.top_k` | `10` | 正数，默认 `10` | 默认返回条数 |
| `eon.web_search.recency_filter` | 未设置 | `null` | 默认时效过滤；不设表示不限时效，利于完整时间线 |
| `eon.web_search.timeout_seconds` | `20` | 正数，默认 `20` | 单次搜索超时 |
| `eon.web_search.tavily.api_key` | `${EON_TAVILY_API_KEY:}` | 空 | Tavily 密钥，只从环境变量注入 |
| `eon.web_search.tavily.base_url` | `${EON_TAVILY_BASE_URL:https://api.tavily.com}` | 默认官方地址 | 可改为代理地址 |
| `eon.web_search.baidu.api_key` | `${EON_QIANFAN_API_KEY:}` | 空 | 百度千帆密钥，只从环境变量注入 |
| `eon.web_search.baidu.base_url` | `${EON_BAIDU_BASE_URL:https://qianfan.baidubce.com}` | 默认官方地址 | 千帆端点 |
| `eon.web_search.baidu.search_source` | `baidu_search_v2` | 空回退 `baidu_search_v2` | 千帆检索接口版本 |
| `eon.reader.timeout_seconds` | `10` | 正数，默认 `10` | 小说/漫画按书源顺序搜索的总体截止时间 |
| `eon.reader.max_results` | `20` | 正数，默认 `20` | 排序去重后的返回条数上限 |

### B.2.4 运行时与交互 `agent` / `context` / `budget` / `pool` / `interaction`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.agent.timezone` | `Asia/Shanghai` | 空回退 `Asia/Shanghai` | 注入系统提示词的时区 |
| `eon.context.system_prompt_path` | `prompts/system_prompt.md` | 空回退该路径 | 系统提示词资源路径，classpath 读取 |
| `eon.budget.max_tokens` | `0` | `null` 视作 `0` | 单会话累计 token 预算；0 表示不限 |
| `eon.pool.max_concurrent_turns` | `8` | 正数，默认 `8` | 全局并发 turn 许可；超限返回 429 |
| `eon.interaction.timeout_seconds` | `600` | 正数，默认 `600` | 提问与审批的等待上限；超时按拒绝/关闭处理 |

### B.2.5 SSE `sse`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.sse.heartbeat_seconds` | `15` | 正数，默认 `15` | 心跳注释间隔；不占 event id |
| `eon.sse.replay_buffer_frames` | `2000` | 正数，默认 `2000` | 每会话回放缓冲帧数，超出丢弃最旧帧 |
| `eon.sse.emitter_timeout_minutes` | `60` | 正数，默认 `60` | `SseEmitter` 超时；连接最长保持时间 |
| `eon.sse.disconnect_grace_seconds` | `60` | 正数，默认 `60` | 最后订阅者断开后，等待多久才中断运行 |
| `eon.sse.cancel_on_disconnect` | `true` | 空视为 `true` | 断连宽限到期后是否取消运行 |

### B.2.6 存储与限额 `storage` / `limits`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.storage.base_dir` | `./home/workspace/sessions` | 空回退该值 | 会话目录根；相对路径按进程工作目录解析 |
| `eon.storage.db_path` | `./home/workspace/sessions/eon.db` | 空回退该值 | SQLite 文件；缺表即建，无版本机制 |
| `eon.storage.memory_dir` | `./home/workspace/memories` | 空回退该值 | 跨会话记忆目录 |
| `eon.storage.transcript_fsync` | `true` | 空视为 `true` | transcript 追加是否 `fsync`；关闭可提速但崩溃可能丢尾部 |
| `eon.limits.max_message_chars` | `8000` | 正数，默认 `8000` | 单条用户消息字符上限 |
| `eon.limits.max_steer_chars` | `8000` | 正数，默认 `8000` | steer 消息字符上限 |
| `eon.limits.max_memory_items` | `200` | 正数，默认 `200` | 每用户记忆条数上限 |
| `eon.limits.max_memory_chars` | `4000` | 正数，默认 `4000` | 单条记忆字符上限 |

### B.2.7 附件 `attachments`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.attachments.image_max_mb` | `5` | 正数，默认 `5` | 单张图片上传上限 |
| `eon.attachments.file_max_mb` | `50` | 正数，默认 `50` | 单个普通文件上传上限；与 `spring.servlet.multipart.max-file-size` 对齐 |
| `eon.attachments.downsample_max_px` | `2048` | 正数，默认 `2048` | 图片长边降采样上限；原始字节仍保留在 `upload/` |
| `eon.attachments.request_image_max_mb` | `20` | 正数，默认 `20` | 单次请求图片总量上限 |

### B.2.8 工具 `tools`

| 配置键 | 本项目值 | 缺省/说明 | 作用与边界 |
|---|---|---|---|
| `eon.tools.max_tools` | `50` | 正数，默认 `50` | 工具数量上限；启动期 `EonToolSet#validate` 校验 |
| `eon.tools.max_tool_schema_chars` | `204800` | 正数，默认 `204800` | 所有工具 schema 总字符上限 |
| `eon.tools.proxy.host` | `${EON_PROXY_HOST:}` | 空 | 境外检索/抓取代理主机；空或端口≤0 表示直连 |
| `eon.tools.proxy.port` | `${EON_PROXY_PORT:0}` | `0` | 代理端口；只有 host 非空且 port>0 才启用 |
| `eon.tools.web_fetch.max_content_length` | `50000` | 正数，默认 `50000` | 单页正文截断字符数 |
| `eon.tools.web_fetch.max_urls` | `5` | 正数，默认 `5` | 单次抓取 URL 数上限 |
| `eon.tools.web_fetch.per_url_timeout_seconds` | `10` | 正数，默认 `10` | 单 URL 超时 |
| `eon.tools.web_fetch.total_timeout_seconds` | `20` | 正数，默认 `20` | 整批抓取超时，也是工具超时 |
| `eon.tools.web_fetch.user_agent` | `""` | 空使用内置 Chrome UA | 自定义 UA；站点策略变化时可覆盖 |
| `eon.tools.web_fetch.max_redirects` | `5` | 正数，默认 `5` | 重定向次数上限，逐跳重新校验 URL |
| `eon.tools.web_fetch.retries` | `1` | 0–3，默认 `0`（此处显式 1） | 403/429/503 的重试次数，429 优先按 Retry-After 等待（最多 3 秒） |
| `eon.tools.download.max_file_size_mb` | `100` | 正数，默认 `100` | 单文件下载上限 |
| `eon.tools.download.timeout_seconds` | `900` | 正数，类内回退 `600` | 下载工具超时；大文件慢盘可调大 |
| `eon.tools.read_file.max_file_size_mb` | `20` | 正数，默认 `20` | `read_file` 可读文件上限 |
| `eon.tools.write_file.max_content_chars` | `1000000` | 正数，默认 `1000000` | `write_file` 单次写入字符上限 |
| `eon.tools.list_dir.max_entries` | `1000` | 正数，默认 `1000` | `list_dir` 最多列出的条目数 |

### B.2.9 额度账户 `token-quota`

以下配置不在 `application.yml` 中，由 `TokenQuotaProperties` 绑定，未设置时使用缺省值：

| 配置键 | 缺省值 | 作用与边界 |
|---|---|---|
| `eon.token-quota.enabled` | `true` | 是否启用用户额度账户；关闭后不检查余额 |
| `eon.token-quota.default-tokens` | `2000000` | 新用户初始额度；≤0 回退该值 |
| `eon.token-quota.exhausted-status` | `402` | 额度不足时的 HTTP 状态码；≤0 回退 402 |

## B.3 运行容器参数 `server` / `spring` / `logging`

| 配置键 | 本项目值 | 作用与边界 |
|---|---|---|
| `server.port` | `8080` | HTTP 端口；Compose 只绑定 `127.0.0.1:8080` |
| `server.shutdown` | `graceful` | 优雅停机；`stop_grace_period` 45 秒覆盖收尾 |
| `server.error.include-message` | `never` | 错误响应不暴露异常消息 |
| `server.error.include-stacktrace` | `never` | 不返回堆栈 |
| `spring.lifecycle.timeout-per-shutdown-phase` | `30s` | 优雅停机等待上限 |
| `spring.jackson.property-naming-strategy` | `SNAKE_CASE` | JSON 字段统一 snake_case |
| `spring.jackson.default-property-inclusion` | `non_null` | 空字段不输出，减小 SSE 帧 |
| `spring.servlet.multipart.max-file-size` | `50MB` | 单文件上传上限，与 `eon.attachments.file_max_mb` 对齐 |
| `spring.servlet.multipart.max-request-size` | `52MB` | 单次 multipart 请求上限，留 2MB 表单余量 |
| `logging.level.cn.kong.eon` | `INFO` | 业务日志级别 |
| `logging.level.org.springframework` | `WARN` | 框架日志降噪 |

## B.4 环境变量

| 环境变量 | 对应配置 | 是否敏感 | 说明 |
|---|---|---|---|
| `EON_ADMIN_SUBS` | `eon.admin.subs` | 是（身份标识） | 管理员 `sub` 白名单，逗号分隔；为空关闭后管 |
| `EON_SCAN_BASE_URL` | `eon.identity.base_url` | 否 | 验签服务地址 |
| `EON_LLM_BASE_URL` | `eon.llm.base_url` | 否 | 模型端点 |
| `EON_LLM_API_KEY` | `eon.llm.api_key` | 是 | 模型密钥，禁止写入仓库或日志 |
| `EON_LLM_MODEL` | `eon.llm.model` | 否 | 模型名 |
| `EON_TAVILY_API_KEY` | `eon.web_search.tavily.api_key` | 是 | Tavily 密钥 |
| `EON_TAVILY_BASE_URL` | `eon.web_search.tavily.base_url` | 否 | Tavily 端点 |
| `EON_QIANFAN_API_KEY` | `eon.web_search.baidu.api_key` | 是 | 千帆密钥 |
| `EON_BAIDU_BASE_URL` | `eon.web_search.baidu.base_url` | 否 | 千帆端点 |
| `EON_PROXY_HOST` | `eon.tools.proxy.host` | 否 | 代理主机 |
| `EON_PROXY_PORT` | `eon.tools.proxy.port` | 否 | 代理端口 |

## B.5 配置校验与常见误区

1. **正数回退**：大多数 `int` 配置用「>0 才生效，否则回退默认值」的规则；想把超时设为 0 表示不限是无效的，0 会被替换成默认值。
2. **配置文件不热更新**：所有 `@ConfigurationProperties` 在启动时绑定；改完 yml 或环境变量必须重启进程，SSE 连接会断开并由前端重连。
3. **两套预算不要混淆**：`agent.engine.budget.max-context-tokens` 是「一次请求的上下文窗口」，`eon.budget.max_tokens` 是「单会话累计花费」，`eon.token-quota.default-tokens` 是「账户总额度」。三者独立，任何一处调小都可能先触发不同的拒绝路径。
4. **`eon.tools.proxy` 只影响宿主工具**：`web_search`/`web_fetch`/`download_file` 走宿主 HttpClient；reader-engine 自带客户端不走该代理。
5. **`spring.servlet.multipart.max-file-size` 与 `eon.attachments.file_max_mb` 要同时满足**：前者是容器层限制，后者是业务校验；只改一处会出现「容器先拒绝」或「业务先拒绝」的不一致。
6. **`application-local.yml` 不进仓库**：本地密钥放这里或用环境变量；该文件仍可能被打包进镜像，交付前检查构建上下文与 `.dockerignore`。
7. **没有 schema 版本配置**：`eon.storage.db_path` 指向的数据目录没有版本号可调；结构不兼容时只能备份后清空或换路径，不存在「升到 v3」的开关。
