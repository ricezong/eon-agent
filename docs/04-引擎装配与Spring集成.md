# 第 4 章 引擎装配与 Spring 集成

> 本章目标：解释「为什么启动类里几乎看不到引擎代码，AgentRuntime 却能被注入」——七个端口如何变成 Bean、宿主如何用自己的 `RuntimeConfig` 覆盖引擎缺省、可选扩展点按什么顺序参与每轮组装。
>
> 阅读建议：先看图 4-1 的左右关系，再对照 4.3 的表逐项找实现类；4.5 的「覆盖与冲突」是排障时最常用的一节。

## 4.1 问题背景：自动装配的黑盒感

第一次读 `EonApplication` 会困惑：这个类只有一行 `SpringApplication.run`，没有 `@Import`，没有 `new AgentRuntime`，为什么 `ChatService` 能直接注入 `AgentRuntime`？

答案在三处协作：

1. 依赖 jar 里有 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`，内容只有一行 `cn.kong.agent.engine.boot.EngineAutoConfiguration`；
2. `EngineAutoConfiguration` 用 `@ConditionalOnClass(AgentRuntime.class)` 判断内核在不在 classpath，然后用 `@Bean` 方法创建 `RuntimeConfig`、`AgentRuntime`、`SpringEventBridge`；
3. 七个必选端口作为 `agentRuntime(...)` 的方法参数，由 Spring 按类型注入。方法能执行，说明容器里已经有这些 Bean；缺一个，启动就失败。

这带来一个反直觉的结论：**引擎的「装配代码」不在本仓库，但装配的「物料」全在本仓库**。本章讲的就是这些物料。

## 4.2 设计决策与取舍：七个端口与一个组合根

![图 4-1：Spring 容器到 AgentRuntime 的装配](assets/04-assembly.svg)

图 4-1：左边是宿主提供的端口适配器，中间是自动装配，右边是只依赖接口的内核。

### 七个必选端口

| 端口 | 宿主实现 | 关键方法 | 说明 |
|---|---|---|---|
| `LlmPort` | `OpenAiLlmClient` | `chat` / `complete` | 流式对话与摘要补全 |
| `ToolRegistry` | `EngineBeans#toolRegistry` 产出的 `SimpleToolRegistry` | `descriptors` / `find` | 13 个宿主工具 |
| `TranscriptPort` | `JsonlTranscript` | `append` / `replay` / `size` | append-only 真相源 |
| `SnapshotPort` | `JsonSnapshotStore` | `save` / `load` | 会话累计量快照 |
| `ToolResultStorePort` | `ToolResultStore` | `spill` / `read` | 大工具结果落盘 |
| `InteractionChannel` | `AskChannel` | `ask` / `gate` / `deliverAnswer` | 提问与审批门禁 |
| `Workspace` | `PathWorkspace` | `resolve` / `resolveWritable` / `relativize` | 双根文件沙箱 |

前六个都是「一个类实现一个接口」，只有 `ToolRegistry` 特殊：它需要先构造 13 个工具实例，因此由 `EngineBeans#toolRegistry` 手工装配，而不是靠组件扫描。

`PathWorkspace` 还多了一个接口外的方法 `resolveIngest`：它只给宿主摄入用（写 `upload/`），刻意不暴露给引擎——agent 只能读用户上传区。

### 配置的两块拼图

`AgentRuntime` 需要 `RuntimeConfig`。这里有两个候选：

- 引擎的 `EngineAutoConfiguration#engineRuntimeConfig`：把 `agent.engine.*` 绑定值映射成 `RuntimeConfig`；
- 宿主的 `EngineBeans#runtimeConfig`：在上面的结果上再覆盖两个字段。

因为宿主的 `@Configuration` 先于自动装配处理，且引擎的 Bean 标了 `@ConditionalOnMissingBean`，最终生效的是宿主版本。覆盖的两项是：

```java
.autoApproveDestructive(false)                 // 破坏性工具必须审批
.maxBudgetTokens(properties.budget().maxTokens())  // eon.budget，默认 0 = 不限
```

其余字段从 `base` 逐项复制。逐项复制而不是「改一个字段」，是因为 `RuntimeConfig` 不可变；代价是引擎新增字段时，这里必须补一行——漏了就会静默回到默认值。这是第 16 章「升级引擎」检查清单里的一项。

### 事件桥

`EngineAutoConfiguration#engineSpringEventBridge` 创建 `SpringEventBridge` 并调用 `runtime.subscribe(bridge)`。桥的实现只有一行：

```java
public void onEvent(RuntimeEvent event) { publisher.publishEvent(event); }
```

它把内核事件转成 Spring 应用事件，宿主用 `@EventListener` 订阅。`SessionStreamRegistry#onRuntimeEvent` 与 `TaskMonitorRecorder` 都是这样接上的。

## 4.3 可选扩展点：不提供也能跑

七个端口之外，引擎还接受四类可选扩展（图 4-2）。它们都通过 `ObjectProvider` 注入，缺省为空。

![图 4-2：四类扩展点与顺序](assets/04-extension-points.svg)

图 4-2：分节按 order 升序；附件按 1000 分头部/尾部；钩子按阶段挂载。

### PromptSection：系统提示词的分节

| 实现 | label | order | 块类型 | 内容 |
|---|---|---|---|---|
| `SystemPromptSection` | `system` | 0 | `STABLE` | `prompts/system_prompt.md` 全文 |
| `EnvironmentSection` | `environment` | 10 | `DYNAMIC` | 当前时间、可写工作区路径 |
| `MemorySection` | `memories` | 20 | `DYNAMIC` | 当前用户的长期记忆 |

`STABLE` 与 `DYNAMIC` 的区分直接影响缓存：稳定块构成可复用的前缀，动态块每轮重渲染。把系统提示词放 `STABLE`、把时间和记忆放 `DYNAMIC`，是为了让模型服务端的 prompt cache 尽量命中。

`MemorySection#render` 有一个不显眼的设计：它先用 `sessionId` 查 `SessionRepository#findById` 拿到 `userId`，再读该用户的记忆文件。也就是说，分节渲染依赖会话归属，不能脱离会话单独调用。

### AttachmentProvider：运行时附件卡

`UploadsAttachmentProvider` 的 `order()` 返回 `1100`，按引擎约定大于等于 1000 的附件放在窗口历史之后（尾部）。它每轮扫描 `upload/` 目录，生成一张「本会话用户上传的材料」清单，只含路径、类型、大小，不含正文；正文由 `read_file` 按需读取。

为什么放尾部？因为附件卡是「当前事实」，不应该被历史消息挤到前面；同时它每轮重新水化，压缩后也不会丢。

### Hook：两个额度钩子

| 实现 | 阶段 | 作用 |
|---|---|---|
| `QuotaPreToolUseHook` | `PreToolUse` | 每次工具调用前把会话累计用量同步到用户账本；记账失败即停止 |
| `QuotaStopHook` | `Stop` | 运行结束前做最终扣减；额度耗尽则阻止继续 |

引擎自身还会追加 `TodoStopHook` 与 `TodoStallHook`，它们不由宿主注册。钩子按阶段串成链，任一钩子返回 `stop` 就会终止当前运行。

### PermissionPolicy：缺省即保守

宿主没有定义 `PermissionPolicy` Bean，所以引擎使用 `DefaultPermissionPolicy`：破坏性且未自动批准 → `ASK`，其余放行。配合 `autoApproveDestructive(false)`，`write_file`、`download_file`、`unzip_file` 都会阻塞等待用户裁决。

## 4.4 代码走读：启动时到底发生了什么

按时间顺序：

1. **`EonApplication#main`** 启动 Spring。
2. **配置绑定**：`@ConfigurationPropertiesScan` 找到 `EonProperties`、`TokenQuotaProperties`、`AdminProperties`；引擎的 `EngineProperties` 由 `@EnableConfigurationProperties` 绑定。
3. **组件扫描**：`@Component` 的端口适配器、分节、钩子、附件提供者进入容器。
4. **`EngineBeans`**：创建两个 HttpClient、抓取池、`ToolRegistry`、`RuntimeConfig`、系统提示词字符串。
5. **`EngineAutoConfiguration#agentRuntime`**：注入 `RuntimeConfig` 与七个端口，`ObjectProvider` 收集可选扩展，`AgentRuntime.builder()` 逐项设置后 `build()`。
6. **`EngineAutoConfiguration#engineSpringEventBridge`**：创建桥并订阅。
7. **`SessionStreamRegistry#start`**：`@PostConstruct` 启动清理与断连检查线程。

`EngineBeans#toolRegistry` 内部顺序也值得一读：

- 先建 `EonToolSet`，再按依赖构造 `TavilySearchProvider`、`BaiduSearchProvider`，放进 `Map`；
- 逐个 `register` 13 个工具；
- `set.validate(maxTools, maxToolSchemaChars)` 校验数量与 schema 总长；
- `set.build()` 返回 `SimpleToolRegistry`。

任何一步抛异常，应用都起不来。这是有意的：**工具装配错误属于部署错误，不应该拖到第一次对话**。

## 4.5 覆盖与冲突：三个容易踩的坑

### 坑一：两个 `RuntimeConfig` Bean

如果宿主再定义一个 `RuntimeConfig`（比如测试里想改超时），容器里就会出现两个同类型 Bean，`agentRuntime(...)` 的按类型注入会失败。正确做法是只保留一个，或在测试里用 `@Primary` 明确指定。

### 坑二：`@ConditionalOnMissingBean` 的判断时机

它判断的是「当前已注册的 Bean」，而用户配置先于自动装配解析。所以在 `EngineBeans` 里定义 `runtimeConfig` 能稳定覆盖引擎版本；反过来，如果在自动装配之后才注册，就不一定生效。

### 坑三：`maxBudgetTokens` 被宿主接管

`eon.budget.max_tokens` 默认是 `0`（不限），它会覆盖 `agent.engine.budget.*` 里任何预算配置。想用引擎预算，必须显式设置 `eon.budget.max_tokens`，否则会以为配置没生效。

## 4.6 边界与失败路径

| 现象 | 原因 | 处理 |
|---|---|---|
| 启动报 `AgentException` 列出多个端口 | 端口 Bean 缺失 | 检查实现类是否在扫描路径、是否实现正确接口 |
| 启动报工具重名 | 两个 `Tool` 的 `name()` 相同 | `EonToolSet#register` 拒绝重复，改名字 |
| 启动报 schema 超限 | 工具描述太长 | 精简 description 或调大 `eon.tools.max_tool_schema_chars` |
| 破坏性工具不审批 | 自定义了 `PermissionPolicy` 或打开了自动批准 | 检查策略 Bean 与 `autoApproveDestructive` |
| 记忆不注入 | `MemorySection` 查不到 userId | 确认会话存在且属于当前用户 |
| 附件卡不出现 | `upload/` 为空或 `render` 返回 null | 检查上传是否落盘到正确会话 |

还有一条不明显的边界：**`Workspace` 的路径解析失败会抛 `IllegalArgumentException`，不是返回 null**。工具层必须捕获并转成失败结果，否则会让整个 run 以异常结束。

## 4.7 本章小结

- `AgentRuntime` 由 `EngineAutoConfiguration` 自动创建，宿主只需提供七个端口 Bean。
- `ToolRegistry` 是唯一需要手工组装的端口，因为它要构造 13 个工具并校验 schema。
- 宿主的 `RuntimeConfig` 通过 `@ConditionalOnMissingBean` 覆盖引擎版本，额外收紧审批与预算。
- 可选扩展点包括三个分节、一个附件卡、两个额度钩子；缺省权限策略即保守策略。
- 装配错误在启动期暴露，不会拖到运行期。

## 4.8 面试题

**Q1：`EngineAutoConfiguration` 为什么给每个 Bean 都加 `@ConditionalOnMissingBean`？**

要点：让引入方可以无条件覆盖任意组件（配置、运行时、事件桥），而不需要排除自动装配；代价是覆盖关系隐式，排查时要看 Bean 定义顺序。宿主正是靠它替换了 `RuntimeConfig`。

**Q2：`ToolRegistry` 为什么不让每个工具自己注册，而是集中在一个 `@Bean` 里？**

要点：工具之间有共享依赖（HttpClient、搜索提供方、书库、记忆），集中构造能复用连接池与配置，并在启动时一次性校验数量与 schema；代价是新增工具必须改 `EngineBeans`，属于有意的「显式装配」。

**Q3：`SystemPromptSection` 为什么标 `STABLE`，而 `EnvironmentSection` 标 `DYNAMIC`？**

要点：稳定块可以作为 prompt cache 的前缀，减少重复计费；时间每轮都变，放稳定块会让缓存永远失效。记忆也动态，因为用户可能随时更新。

**Q4：如果引擎升级后新增了一个 `RuntimeConfig` 字段，宿主需要做什么？**

要点：`EngineBeans#runtimeConfig` 是逐字段重建，新字段不会被自动带过去，必须补一行；否则会静默使用默认值。升级检查清单应包含「对比 `RuntimeConfig` 字段与 `EngineBeans` 的复制列表」。
