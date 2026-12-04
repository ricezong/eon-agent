# 第 11 章 SSE 事件流：把运行过程实时送到浏览器

> 本章目标：讲清一条会话级 SSE 通道的完整链路——引擎与宿主事件如何汇流、如何编号缓冲、如何回放与降级、断连之后谁来决定中断。重点不是“怎么推帧”，而是“连接断了以后，客户端与服务端各自相信什么”。
>
> 阅读建议：图 11-1 建立“事件先入缓冲、SSE 只是订阅者”的位置感；11.3.3 与 11.3.4 对照源码看回放和发送泵；11.3.6 的前端水位逻辑是排障断线重连的关键。

## 11.1 问题背景：请求很快返回，过程要持续几十秒

`POST /api/v1/chat` 只做受理：`ChatController#chat` 校验请求后交给 `ChatService#chat`，真正的主循环在 `AgentRuntime#run` 里异步执行，接口立刻返回 202 与 `ChatAccepted`。但用户要看的不是“已受理”，而是接下来几十秒里发生的所有事：

- 模型逐字输出（`content_block_delta`）；
- 工具开始与结束（`tool_started` / `tool_finished`），包括被拒绝的调用；
- 需要人回答的问题（`question_asked`）与破坏性操作审批（`approval_requested`）；
- 待办变化（`todos_updated`）、上下文压缩（`context_compacted`）、最终终态（`run_finished`）。

如果只靠轮询会话详情，前端要么延迟高，要么请求量大；WebSocket 是双向的，而这里的数据流只有服务端到浏览器一个方向。SSE（Server-Sent Events）正好匹配：一条 HTTP 长连接、文本帧、浏览器原生支持 `id` 与 `Last-Event-ID` 语义，经过反向代理也比 WebSocket 更容易。

但“能推”只是起点。这个产品真正要解决的是三件事：

1. **鉴权**：事件里包含工具参数与文件路径，不能裸奔；连接必须带 Bearer token。
2. **可恢复**：刷新页面、切 Wi-Fi、服务端 60 分钟超时，都会断开；重连后不能只收到“从现在开始”的帧，否则 UI 会缺一块。
3. **不拖垮运行**：浏览器慢、网络卡、标签页睡着，都不能阻塞引擎线程；连接可以丢，run 必须继续。

图 11-1 是整条链路：事件源 → 格式化 → 会话通道 → 发送泵 → 浏览器。注意方向：引擎事件先进入通道缓冲，SSE 连接只是通道的一个订阅者。

![图 11-1：从运行事件到浏览器帧](assets/11-event-pipeline.svg)

## 11.2 设计决策与取舍

### 11.2.1 用 SSE，但客户端不用 EventSource

第一个决策是**协议用 SSE，客户端用 `fetch` 手工读流**。

服务端是 Spring MVC 的 `SseEmitter`，`SessionStreamController#events` 返回 `text/event-stream`；每一帧由 `SsePump#send` 写成标准的 `id`、`event`、`data` 三段。这样代理、浏览器调试工具、curl 都能直接看懂。

浏览器原生的 `EventSource` 有两个硬限制：不能设置 `Authorization` 头，也不能在重连时自定义 `Last-Event-ID`。Eon Agent 的身份是 Bearer token，所以前端 `frontend/src/api/sse.ts` 的 `connectSse` 用 `fetch` + `ReadableStream` 自己解析 SSE 帧：按空行切帧、提取 `id:` 与 `data:`、忽略 `:` 开头的心跳注释。代价是自动重连、心跳看门狗、退避都要自己写；好处是鉴权与水位完全可控。

取舍：SSE 只能服务端到客户端，审批与回答走普通 `POST`，两条通道各司其职；如果未来需要客户端持续上行（例如语音），SSE 就不够了。

### 11.2.2 每会话一个通道：先缓冲，后分发

第二个决策是**通道与连接解耦**。`SessionStreamRegistry` 用 `ConcurrentHashMap<String, SessionChannel>` 按 sessionId 保存通道；`onRuntimeEvent` 与 `onHostEvent` 收到 Spring 事件后，先 `EventFormatter#format`，再 `channel(sessionId).publish(wire)`。

关键点是：`publish` 不关心有没有订阅者。没有浏览器连接时，帧照样编号、入 history；用户刷新回来，按 `Last-Event-ID` 从缓冲里补。这样引擎线程永远不会因为“前端没连”而阻塞，也不会因为“前端很慢”而等待。

通道是内存对象，保留策略是 `RETENTION = 2h`：`cleanup` 每分钟跑一次，移除 `lastActivityAt` 超过两小时的通道。`lastActivityAt` 只在 `publish` 时更新，所以“两小时没有新事件”就会过期，而不是“连接开了两小时”。

取舍：缓冲上限默认 2,000 帧（`eon.sse.replay_buffer_frames`），超出后旧帧被裁掉；进程重启缓冲全丢。真正的权威记录是 `transcript.jsonl` 与 `state.json`，SSE 缓冲只是“最近一段的快速回放”。这也意味着多节点部署时，事件不会跨节点广播——这是当前单机假设，后文会展开。

### 11.2.3 统一信封与截断：宁可降级，不可超帧

第三个决策是**所有事件共用一套信封，并且对超大内容做多层截断**。

信封由 `EventFormatter#wire` 生成，字段固定：

```json
{"v":1,"type":"content_block_delta","session_id":"...","turn":2,
 "timestamp":"2026-...","data":{"block_index":0,"kind":"text","delta":"..."}}
```

`type` 用 snake_case，`data` 是嵌套对象；`turn` 只在有轮次语义的帧里出现。前端因此可以用一个 `switch (env.type)` 消费全部事件，不需要为每个来源写适配。

截断分三层：

- 文本增量：单帧 `delta` 超过 16,000 字符截断，并带 `delta_truncated=true`；
- 工具输出：`tool_finished` 的 `content` 超过 8,000 字符截断，并带 `content_truncated=true`；
- 工具视图：`ToolViews` 已经把 JSON 压到 12,000 字符、20 条以内，避免卡片数据本身撑爆帧。

最后一层是通道兜底：`SessionChannel#publish` 序列化后如果 JSON 超过 `MAX_FRAME_CHARS = 64 * 1024`，不再尝试发送，而是替换成 `stream_reset`，reason 为 `frame_too_large`，并标记 `closeStream=true`。客户端收到后重建，而不是收到一个被截断的坏 JSON。

取舍：UI 上的工具输出可能不完整，完整内容仍在 transcript 与 `tool_result://` 里；但“截断并明确标记”比“整条连接因为一帧过大而静默失败”好得多。

### 11.2.4 单流约束：新连接替换旧连接

第四个决策是**同一会话同时只允许一个 SSE 订阅者**。`SessionChannel#subscribe` 发现 `streamOpen=true` 时，会先对现有订阅者调用 `close()`，再注册新的。

原因很现实：客户端断网时，服务端往往要等 TCP 超时或写失败才知道；如果重连请求先到，而旧连接还没被判定死亡，允许双流就会出现两个 pump 同时消费同一通道、前端收到重复帧。与其做复杂的去重，不如让新连接直接顶掉旧连接——旧 pump 的 `close()` 会 `unsubscribe`，通道恢复干净状态。

取舍：两个标签页同时打开同一会话会互相顶替；后连上的赢，先连上的会在下一次看门狗超时后重连，然后再把对方顶掉。产品上默认单标签页使用；如果要支持多端同看，需要把“单流”改成“多订阅者 + 每连接独立队列”。

### 11.2.5 回放：Last-Event-ID 加显式缺口

![图 11-2：Last-Event-ID 回放与缺口重置](assets/11-replay-gap.svg)

图 11-2：history 是内存环形窗口；能补则逐帧补，补不了就显式 `stream_reset(event_gap)` 并关流，绝不让前端以为状态连续。

第五个决策是**能补则补，补不了就显式重置**。

每条帧在通道内有一个单调递增的 `event_id`，跨多次 run 连续。客户端重连时把最后看到的 id 放进 `Last-Event-ID` 头；`SessionChannel#subscribe` 计算：

- `from = lastEventIdSeen + 1`，回放 `history` 中 `eventId >= from` 的帧；
- 如果 `lastEventIdSeen > 0`、history 非空，且 `lastEventIdSeen < history.get(0).eventId() - 1`，判定缺口（gap）；
- gap 时 `SsePump#run` 不发回放帧，先发一帧 `stream_reset`，reason 为 `event_gap`，然后关流。

为什么阈值是 `first - 1` 而不是 `first`？因为 `Last-Event-ID=first-1` 表示“下一帧正好是 first”，是连续的；只有小于 `first-1` 才说明中间至少缺了一帧。

前端收到 `stream_reset` 后，把水位设为 `Number.MAX_SAFE_INTEGER`（只收实时），再调用 `recover()`：运行中保留实时项等结束对账，非运行态直接拉 transcript 重建。`chatReducer` 还有一层 `lastAppliedId` 去重，`frame.id <= lastAppliedId` 的帧直接丢弃。

取舍：gap 意味着一次全量重建，代价比“静默续传”高；但静默续传会让 `tool_started` 与 `tool_finished` 配不上、todo 版本错位，UI 进入一种“看起来连续、实际错误”的状态，更难排查。

### 11.2.6 断连宽限：60 秒后中断，可配置关闭

![图 11-3：断连宽限与关闭来源](assets/11-disconnect.svg)

图 11-3：断连不等于取消，60 秒宽限够一次刷新；宽限到期仍在跑才硬中断，且同一断连只中断一次。

第六个决策是**断连不立刻取消，宽限 60 秒；到期仍在跑才硬中断**。

`SessionChannel#unsubscribe` 记录 `disconnectedAt`；`SessionStreamRegistry#disconnectCheck` 每秒扫描一次：如果 `cancelOnDisconnect=true`、断连已超过 `disconnect_grace_seconds`、`RunState#isRunning` 仍为真，就 `markDisconnectInterrupt()` 保证只触发一次，然后 `engine.interrupt(sessionId)`。如果 60 秒内用户刷新回来，`subscribe` 会把 `disconnectedAt` 清空，run 继续。

取舍：默认中断是为了省钱——没人看的长任务不应该继续烧 token；60 秒足够一次刷新或切网。代价是“合上笔记本去开会”会把任务杀掉。如果产品希望后台跑完，把 `eon.sse.cancel_on_disconnect` 设为 `false`，但要有额度与监控兜底。

## 11.3 代码走读

### 11.3.1 建流：SessionStreamController#events

入口是 `GET /api/v1/sessions/{id}/events`，`produces=text/event-stream`。`SessionStreamController#events` 的顺序：

1. 从请求属性拿 `userId`，`SessionGuard#require` 校验会话存在且属于本人，否则 404 `session_not_found`；
2. `streams.find(id)` 找通道；没有就 `streams.register(id, userId)` 新建并绑定归属；
3. 创建 `SseEmitter(emitterTimeoutMillis)`，默认 60 分钟；
4. 创建 `SsePump(channel, emitter, heartbeatSeconds)`；
5. `streams.open(id, userId, parseLastEventId(header), pump)` 返回 `Replay`；返回 null（归属不匹配）则 404；
6. 注册 `onCompletion`、`onTimeout`、`onError` 都指向 `pump::close`；
7. `pump.start(replay)` 启动发送线程，返回 emitter。

`parseLastEventId` 对空值、非数字、负数都归一为 0；0 表示“从头回放”。注意：新建通道的 history 是空的，所以服务重启后即使客户端带着很大的 `Last-Event-ID`，服务端也只会进入 live-only，不会报错——真正的状态恢复靠 transcript。

### 11.3.2 格式化：EventFormatter

`EventFormatter#format(RuntimeEvent)` 把引擎事件映射成线协议。按族分类：

| 族 | 事件名 | data 要点 |
| --- | --- | --- |
| 运行骨架 | `run_started` / `turn_started` / `turn_finished` / `run_finished` | 轮次；终态含 reason、message、usage、permission_denials |
| 模型流 | `message_start` / `content_block_start` / `content_block_delta` / `content_block_stop` / `message_delta` / `message_stop` | block 索引与类型、delta、stop_reason、单条消息 usage |
| 工具 | `tool_preparing` / `tool_started` / `tool_finished` | 工具名与 call id；结束帧含 status、content、tool_view |
| 上下文 | `context_compacted` / `todos_updated` / `hook_decision` | 压缩前后 token、todo 列表、hook 决策 |
| 人工交互 | `question_asked` / `question_closed` / `approval_requested` / `approval_resolved` | 问题与选项、关闭原因、审批参数与结果 |
| 监控 | `monitor_updated` | 只带 version 与变化分类，前端再拉投影 |

`HostEvent` 是宿主的 sealed interface，只有五种：`QuestionAsked`、`QuestionClosed`、`ApprovalRequested`、`ApprovalResolved`、`MonitorUpdated`。它们走 `SessionStreamRegistry#onHostEvent`，与引擎事件汇入同一条通道。

几个容易忽略的细节：

- `user_message` 的 `content` 是 `ContentRef` 列表，路径经过 `workspace.relativize` 变成 `download/...` 或 `upload/...` 的相对路径，前端再拼 raw URL；没有附件时该字段为 null，不会出现在帧里。
- `tool_finished` 的 `status` 由 `EventFormatter#toolStatus` 计算：`denied=true` → `denied`，否则 `success`/`failed`；`tool_view` 是解析后的 JSON 对象，不是字符串。
- `approval_requested` 的 `arguments` 会 `parseJson`；参数不是合法 JSON 时退化为文本节点，不会让整帧失败。
- `EventFormatter#streamReset` 生成的帧 `closeStream=true`，既用于 `frame_too_large`，也用于 gap 场景。

`run_finished` 的 `closeStream` 是 **false**：会话级 SSE 跨多次 run 持续开放，一次 run 结束不关流，前端可以接着看下一次任务。

### 11.3.3 缓冲与订阅：SessionChannel

`SessionChannel#publish` 是整个链路唯一写 history 的地方，方法用 `synchronized` 串行化：

1. `mapper.writeValueAsString(wire.body())`；序列化失败只告警并丢弃该帧，不占用 id；
2. 长度超过 64KB，替换为 `stream_reset(frame_too_large)` 并重新序列化；
3. `id = ++lastEventId`，构造 `Frame(id, name, json, closeStream)`；
4. `history.add`，`while (history.size() > replayLimit) history.remove(0)`；
5. 更新 `lastActivityAt`；
6. 遍历 `subscribers` 调 `onFrame`；某个订阅者抛异常就把它从列表移除并告警。

`SessionChannel#subscribe` 的顺序值得逐行看：

1. 若 `streamOpen`，对所有现有订阅者调 `close()`；
2. `streamOpen = true`，`disconnectedAt = null`，`disconnectInterruptIssued = false`；
3. 加入新订阅者；
4. `from = lastEventIdSeen + 1`，过滤 history；
5. 计算 gap 并返回 `Replay(frames, gap)`。

注意第 1 步的 `close()` 会回调 `pump.close()`，后者再调 `unsubscribe`；因为都是同一线程、同一把锁，重入后 `streamOpen` 又被设为 false，但第 2 步马上恢复 true，不会留下脏状态。

`SessionChannel#unsubscribe` 移除订阅者、置 `streamOpen=false`，并只在 `disconnectedAt` 为空时记录时间；`expired(Duration)` 只看 `lastActivityAt`。

### 11.3.4 发送泵：SsePump

每个连接一个 `SsePump`，内部是容量 512 的 `LinkedBlockingQueue` 加一个守护线程：

1. `onFrame` 只做 `queue.offer`；队列满就置 `closed=true` 并中断 worker，绝不阻塞 `publish`；
2. `run` 先处理 gap：直接发 `stream_reset(event_gap)`，关流返回；
3. 否则先逐帧发送 replay；replay 中出现 `closeStream=true` 的帧，发完就关；
4. 然后循环 `queue.poll(heartbeatSeconds)`；超时发 SSE 注释 `: ping`，有帧就 `send`；
5. `send` 用 `SseEmitter.event().id(...).name(...).data(json)`，id 是十进制字符串；
6. `close` 幂等地置 `closed`、中断 worker、`channel.unsubscribe(this)`、`emitter.complete()`。

心跳是注释而不是业务帧，所以不会占用 `event_id`，也不会进 history。前端把注释当作活性信号，但不触发业务处理。

### 11.3.5 网关：SessionStreamRegistry

`SessionStreamRegistry` 是 Spring 组件，两个 `@EventListener`：

- `onRuntimeEvent`：格式化并发布；如果事件是 `RunFinished`，顺手 `permits.release(sessionId)`。这一步与有没有 SSE 订阅者无关，所以并发许可不会因为“没人看”而泄漏。
- `onHostEvent`：格式化并发布提问、审批、监控事件。

它同时负责生命周期：`start` 里每分钟 `cleanup`、每秒 `disconnectCheck`；`open` 校验通道归属；`register` 在受理时绑定用户。`RunState` 只维护一个运行中的 sessionId 集合，由 `RunStarted`/`RunFinished` 驱动，供断连判断使用。

### 11.3.6 前端：fetch 读流、水位与看门狗

`frontend/src/api/sse.ts` 的 `connectSse` 有四个关键设计：

1. **首连锚定**：打开历史会话时用 `LIVE_ONLY = Number.MAX_SAFE_INTEGER` 作为初始水位，第一次收到真实帧才把水位锚到该 id，避免把 2,000 帧历史全部重放一遍；新建会话则从 0 开始，拿全量回放。
2. **帧去重**：`frontend/src/stores/chatReducer.ts` 的 `applyFrame` 丢弃 `id <= lastAppliedId` 的帧，防止重连回放产生重复消息。
3. **id 回退检测**：服务重启后 `event_id` 从 1 重新计数，`frontend/src/stores/chat.ts` 发现 `frame.id < 上次看到的 id` 就清空 `lastAppliedId` 并 `recover()`；这与服务端的 gap 是两条独立的兜底。
4. **看门狗**：每 5 秒检查一次，超过 45 秒没有任何帧（含心跳注释）就 `abort()` 当前请求并重连；退避从 1 秒涨到最多 5 秒。401 清 token 并回登录，404 直接丢弃连接不再重连。

`recover()` 的策略是“运行中先不动”：如果 `running=true`，保留实时层等 `run_finished` 再对账；只有非运行态才立即按 transcript 重建。这样避免在流式输出中途把正在显示的内容清掉。

## 11.4 边界与失败路径

| 场景 | 实际行为 | 调用方看到 |
| --- | --- | --- |
| 未带 `Last-Event-ID` | 解析为 0，从头回放当前缓冲 | 可能收到历史帧 |
| `Last-Event-ID` 非法或负数 | 归一为 0 | 同上 |
| 水位在缓冲窗口内 | 从 `id+1` 增量回放，无 gap | 连续帧 |
| 水位正好是 `first-1` | 视为连续，从 first 回放 | 连续帧 |
| 水位早于 `first-1` | gap=true，发 `stream_reset(event_gap)` 并关流 | 前端重建 |
| 水位大于当前最大 id | 回放为空，进入 live-only | 只收新帧 |
| 服务重启后重连 | 新通道 history 为空，回放为空 | live-only，前端靠 transcript |
| 帧序列化失败 | 告警并丢弃该帧，不占 id | 少一帧，流继续 |
| 单帧 JSON 超过 64KB | 替换为 `stream_reset(frame_too_large)`，带 id 且关流 | 前端重建 |
| 发送队列满 512 帧 | pump 置 closed 并中断 worker | 客户端 45s 后重连 |
| emitter 60 分钟超时 | `onTimeout` → `pump.close` | 前端视为断线重连 |
| 客户端断网 | 容器触发 `onError`/`onCompletion` → `close` | 服务端记录断连时间 |
| 60 秒内重连 | `subscribe` 清空 `disconnectedAt` 并按水位回放 | run 继续 |
| 60 秒后仍在运行 | `markDisconnectInterrupt` 一次，`engine.interrupt` | `run_finished` reason=aborted |
| 60 秒后运行已结束 | `RunState#isRunning=false`，不中断 | 无影响 |
| `cancel_on_disconnect=false` | `disconnectCheck` 直接返回 | run 后台跑完 |
| 2 小时无事件 | cleaner 移除通道；下次连接新建空通道 | 回放为空 |
| 非本人会话 | `SessionGuard#require` 404 | `session_not_found` |
| 通道归属不匹配 | `open` 返回 null | 404 `session_not_found` |
| 两个标签页 | 新订阅关闭旧订阅 | 旧页稍后重连再顶替 |
| 多节点部署 | 事件只在产生它的节点，内存通道不跨节点 | 可能完全收不到 |

三条实现注记：

1. **`run_finished` 不关流。** 会话级连接跨 run 存在；如果前端在 `run_finished` 后主动关流，下一次任务又要重新建连、重新锚定水位。真正的关闭来自 emitter 超时、断连、队列满或 reset 帧。
2. **队列满路径的 `close()` 不会真正释放。** `SsePump#onFrame` 在队列满时先置 `closed=true` 再中断 worker；worker 的 `finally` 调 `close()` 时看到 `closed` 已为真，直接返回，不会执行 `unsubscribe` 与 `emitter.complete()`。emitter 60 分钟超时的 `onTimeout` 回调同样会因 `closed=true` 直接返回；订阅记录实际要等通道 2 小时清理才移除。客户端 45 秒看门狗会先重连，新订阅成为唯一活跃订阅者，旧 pump 留在列表里但不再发送。影响有界，但属于实现瑕疵。
3. **多实例部署需要粘性路由或共享总线。** `channels` 是进程内 Map：`POST /chat` 落在节点 A，SSE 落在节点 B，B 的通道永远收不到 A 的事件。当前默认单机部署；如果要横向扩展，最少要按 sessionId 做粘性路由，彻底方案是把 `publish` 接到 Redis/NATS 之类的共享总线，并让回放缓冲也共享。

## 11.5 本章小结

- SSE 是单向事件流：服务端 `SseEmitter` 写标准帧，前端用 `fetch` 读流，因为 `EventSource` 不能带 `Authorization` 头。
- 每会话一个 `SessionChannel`，事件先编号入 history 再分发给订阅者；没有连接时 run 照常推进，连接只是消费者。
- 信封固定为 `v/type/session_id/turn/timestamp/data`；delta 截 16,000、tool content 截 8,000，单帧超过 64KB 降级为 `stream_reset(frame_too_large)`。
- 回放按 `Last-Event-ID+1`；水位早于 `first-1` 判 gap，发 `stream_reset(event_gap)` 并关流；前端清空水位后按 transcript 重建。
- 单流约束：新订阅替换旧订阅；断连 60 秒宽限，到期仍在跑则 `engine.interrupt` 一次；可用 `cancel_on_disconnect=false` 关闭。
- 队列 512、emitter 60 分钟、通道保留 2 小时、心跳 15 秒，这几个数字共同决定“慢客户端”和“长时间空闲”的行为边界。

## 11.6 面试题

### Q1：为什么选 SSE 而不是 WebSocket？又为什么不用浏览器原生 EventSource？

**要点答案**：数据流只有服务端到浏览器一个方向，SSE 用一条普通 HTTP 长连接就能表达，代理友好、调试简单；WebSocket 的双向能力在这里用不上，还要处理握手、心跳、重连和代理兼容。原生 `EventSource` 不能设置 `Authorization` 头，而 Eon Agent 用 Bearer token 鉴权；也不能在重连时控制 `Last-Event-ID`（浏览器只按自己的规则重发）。所以前端用 `fetch` + `ReadableStream` 自己解析 SSE 帧，代价是手写重连、看门狗与水位管理，好处是鉴权和回放完全可控。

### Q2：`Last-Event-ID` 的回放逻辑是什么？gap 的判定为什么是 `first-1`？

**要点答案**：通道给每帧分配单调递增 id，history 保留最近 2,000 帧。重连时 `from = seen+1`，回放 `id >= from` 的帧；若 `seen > 0`、history 非空且 `seen < first-1`，说明客户端要的下一帧早于缓冲起点，中间已经缺帧，返回 gap。阈值是 `first-1` 而不是 `first`：`seen=first-1` 时下一帧正好是 first，仍然连续；只有 `seen<first-1` 才真的缺口。gap 时发送 `stream_reset(event_gap)` 并关流，前端把水位设成哨兵、只收实时，再从 transcript 重建——宁可重建，也不静默续传一个错位状态。

### Q3：一帧太大时为什么整条流重置，而不是截断 JSON 继续发？

**要点答案**：截断 JSON 会破坏语法，前端解析失败；截断 `data` 里的某个字段又可能改变语义（例如工具结果少了一半却仍被当作完整结果）。所以做两层处理：字段级先截断（delta 16,000、tool content 8,000，并带 `*_truncated` 标记），让绝大多数帧根本到不了上限；如果序列化后仍超过 64KB，说明这个帧的结构本身异常，`SessionChannel#publish` 直接替换成 `stream_reset(frame_too_large)` 并关流，让前端走重建路径。完整内容仍在 transcript 与 `tool_result://` 里，不依赖 SSE 帧传递。

### Q4：发送队列满了会怎样？为什么 `publish` 不阻塞等网络？

**要点答案**：`SsePump` 的队列容量 512，`onFrame` 只做 `offer`；队列满说明客户端长时间读不动，继续阻塞会把引擎线程拖死。此时 pump 置 `closed` 并中断 worker，客户端 45 秒看门狗发现无帧后重连，服务端按水位回放。`publish` 不阻塞是硬原则：run 的推进不能依赖任何浏览器。实现上有一个瑕疵：队列满时 `closed=true` 先于 worker 的 `finally`，导致 `close()` 提前返回，`unsubscribe` 与 `emitter.complete()` 不会执行，订阅关系要等超时/清理才释放；影响有界，但说明“关闭路径要保证只置一次标志、释放动作不被幂等判断吞掉”。

### Q5：断连后为什么等 60 秒才中断？`cancel_on_disconnect` 应该怎么选？

**要点答案**：客户端断网时服务端无法区分“刷新一下”与“人走了”；立即中断会让一次刷新杀掉正在跑的任务，完全不中断又会让无人观看的任务持续烧 token。60 秒宽限覆盖一次刷新/切网，到期后 `disconnectCheck` 只在 `RunState#isRunning` 仍为真时调 `engine.interrupt`，并用 `markDisconnectInterrupt` 保证同一断连只中断一次；重连会清空计时。`cancel_on_disconnect=false` 适合“提交后关页面，稍后回来看结果”的产品；代价是必须靠额度与监控兜底，否则后台任务会无限跑。

### Q6：如果要把这套 SSE 扩展到多节点，需要改什么？

**要点答案**：当前 `channels` 是进程内 Map，事件只在产生它的节点；多节点下 `POST /chat` 与 `GET /events` 可能落在不同节点，SSE 收不到任何帧。最小改动是按 sessionId 做粘性路由，保证同一会话的受理与事件流落在同一节点；彻底方案是把 `SessionStreamRegistry#onRuntimeEvent` 的发布段接到共享总线（Redis Pub/Sub、NATS 等），每个节点只负责本节点连接的 fan-out，同时把 history 缓冲放到共享存储以支持跨节点回放。还要处理：`event_id` 的全局单调（或每节点前缀）、断连检查的分布式协调、以及节点重启后 `Last-Event-ID` 大于新通道 id 的兼容。无论哪种方案，transcript 始终是最终权威，SSE 只是加速层。
