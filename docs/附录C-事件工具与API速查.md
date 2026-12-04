# 附录 C 事件、工具与 API 速查

本附录把对外协议压缩成四张表：HTTP API、SSE 线协议与事件、工具清单、错误与状态码。字段名按 Jackson 的 `SNAKE_CASE` 输出；示例中的 `<token>`、`<session_id>`、`<call_id>` 都是占位符，不是真实值。

## C.1 HTTP API

除 `GET /api/v1/health` 外，所有接口都要求：

```http
Authorization: Bearer <token>
```

### C.1.1 对话与上传

| 方法 | 路径 | 请求要点 | 响应要点 | 说明 |
|---|---|---|---|---|
| `POST` | `/api/v1/uploads` | `multipart/form-data`：`file`（必填）、`session_id`（可选） | `200` `UploadRefDto`：`session_id`、`path`、`kind`、`media_type`、`size`、`name` | 不带 `session_id` 时以文件名建会话；`path` 是 `upload/...` 相对路径，发送时放回 `uploads` 数组 |
| `POST` | `/api/v1/chat` | JSON：`message`、`session_id`（可选，空则新建）、`uploads`（字符串数组，可空） | `202` `{session_id, stream_url, title}` | 文字与附件至少一项；纯附件必须有 `uploads` 且会话已存在；额度不足返回 402 |
| `GET` | `/api/v1/sessions/{id}/events` | Header `Last-Event-ID`（可选） | `text/event-stream` | 会话级 SSE，跨 run 持续开放；详见 C.2 |

### C.1.2 会话读取与控制

| 方法 | 路径 | 请求要点 | 响应要点 | 说明 |
|---|---|---|---|---|
| `GET` | `/api/v1/sessions` | `limit`（默认 20）、`cursor` | `{items[], next_cursor}`；项含 `session_id`、`title`、`created_at`、`last_active_at`、`message_count`、`running` | 按最近活跃倒序；`next_cursor=null` 表示没有更多 |
| `GET` | `/api/v1/sessions/{id}` | `before_seq`（可选）、`limit`（默认 100） | 详情：`session_id`、`title`、`running`、`context_usage`、`todos[]`、`messages[]`、`next_before_seq`、`recap` | 历史按 seq 尾页分页；`next_before_seq` 为更早一页上界，null 表示到最早 |
| `GET` | `/api/v1/sessions/{id}/context` | 无 | `usable_input`、`auto_compact_threshold`、`system_prompt_tokens`、`tool_schema_tokens`、`message_tokens`、`attachment_tokens`、`used_input_tokens`、`free_tokens` | 当前上下文账目 |
| `POST` | `/api/v1/sessions/{id}/compact` | 无 | `{compacted, usage}` | 仅空闲会话；运行中 409 `session_busy` |
| `DELETE` | `/api/v1/sessions/{id}` | 无 | `204` | 仅空闲会话；运行中 409 |
| `POST` | `/api/v1/sessions/{id}/interrupt` | 无 | `202` | 取消在途模型流与工具；无运行任务时 409 `no_active_turn` |
| `POST` | `/api/v1/sessions/{id}/steer` | JSON `{message}` | `202` `{accepted}` | 下一轮生效；无运行任务时 409 |
| `POST` | `/api/v1/sessions/{id}/answer` | JSON `{question_id, answers:[{ask_id, labels[], other?}]}` | `202` | 回答 `ask_question`；无待答问题 409 `no_pending_question` |
| `POST` | `/api/v1/sessions/{id}/approvals/{callId}` | JSON `{allowed}` | `202` | 裁决破坏性操作；无待审批 409 `no_pending_approval` |

### C.1.3 文件

| 方法 | 路径 | 请求要点 | 响应要点 | 说明 |
|---|---|---|---|---|
| `GET` | `/api/v1/sessions/{id}/files/list` | `path`（默认空，可带 `download/` 或 `upload/`） | `FileEntryDto[]`：`name`、`path`、`directory`、`size`、`last_modified`、`content_type` | 最多 1,000 条；目录大小为 0 |
| `GET` | `/api/v1/sessions/{id}/files/meta` | `path`（必填） | `path`、`size`、`last_modified`、`content_type` | 只读元信息 |
| `GET` | `/api/v1/sessions/{id}/files/content` | `path`（必填） | `{path, content, truncated, size}` | 文本预览上限 200KB；非文本拒绝 |
| `GET` | `/api/v1/sessions/{id}/files/raw` | `path`（必填） | 原始字节流 | `Content-Type` 按文件探测；HTML/SVG 额外加 CSP sandbox |

### C.1.4 记忆、额度、监控与运维

| 方法 | 路径 | 请求要点 | 响应要点 | 说明 |
|---|---|---|---|---|
| `GET` | `/api/v1/sessions/{id}/monitor` | 无 | `session_id`、`version`、`recap`、`environment`、`outputs[]`、`browsed_pages[]`、`sources[]` | 过程数据投影，可重建；`version` 用于前端刷新 |
| `GET` | `/api/v1/memories` | 无 | `[{id, content, updated_at}]` | 当前用户跨会话记忆 |
| `DELETE` | `/api/v1/memories/{id}` | 无 | `204` | 不存在返回 404 `memory_not_found` |
| `GET` | `/api/v1/token-quota` | 无 | `{total_quota_tokens, used_tokens, remaining_tokens, overdrawn_tokens, exhausted}` | 当前用户额度视图 |
| `GET` | `/api/v1/token-quota/ledger` | `cursor`、`limit`（默认 20） | `{items[], next_cursor}` | 消费流水，按 id 倒序；`next_cursor=null` 到最早 |
| `GET` | `/api/v1/admin/me` | 无 | `{sub}` | 非白名单 403 |
| `GET` | `/api/v1/admin/users` | `query`、`limit`（默认 100，上限 200） | `AdminUserDto[]` | 按最近活跃倒序，`query` 模糊匹配用户标识 |
| `GET` | `/api/v1/admin/quota/{userId}` | 无 | `QuotaDto` | 查看指定用户额度 |
| `POST` | `/api/v1/admin/quota/{userId}/reset` | JSON `{reason?}`（可空，截断 200 字符） | `QuotaDto` | 把已消耗归零并写审计 |
| `GET` | `/api/v1/health` | 无（公开） | `{status, service, time, db, disk}` | 永远 HTTP 200；`status` 为 `UP`/`DEGRADED`，`db`/`disk` 为 `UP`/`DOWN` |

## C.2 SSE 线协议

### C.2.1 帧格式

每个业务帧的 `data` 是 JSON 信封：

```json
{
  "v": 1,
  "type": "content_block_delta",
  "session_id": "<session_id>",
  "turn": 3,
  "timestamp": "2026-01-01T00:00:00Z",
  "data": {"block_index": 0, "kind": "text", "delta": "..."}
}
```

- `v`：协议版本，当前固定 `1`。
- `type`：事件名，也是 SSE 的 `event:` 字段。
- `session_id`：会话标识。
- `turn`：仅轮次相关事件带；`run_started`、`tool_*`、`run_finished` 等不带。
- `timestamp`：服务端生成时间，ISO-8601。
- `data`：事件负载，字段随类型变化。

SSE 的 `id:` 是十进制字符串，单调递增，供 `Last-Event-ID` 回放；心跳是注释 `: ping`，不占 id、不进 history。

### C.2.2 事件表

| 族 | 事件 | `data` 要点 | 备注 |
|---|---|---|---|
| 运行骨架 | `run_started` | 空对象 | 一次 run 开始 |
| 运行骨架 | `user_message` | `text`、`content[]`（`kind`、`path`、`media_type`、`size`、`name`） | 附件路径已转成 `download/`/`upload/` 相对路径 |
| 运行骨架 | `turn_started` | `turn` | 轮次开始 |
| 运行骨架 | `turn_finished` | `turn` | 轮次结束 |
| 运行骨架 | `run_finished` | `reason`、`message`、`usage`、`permission_denials` | `closeStream=false`，会话流继续开放 |
| 模型流 | `message_start` | 空对象 | 一条 assistant 消息开始 |
| 模型流 | `content_block_start` | `block_index`、`block_type`、`tool_call_id?`、`name?` | 块类型含 text/thinking/tool_call |
| 模型流 | `content_block_delta` | `block_index`、`kind`、`tool_call_id?`、`delta`、`delta_truncated?` | 文本/思考增量；工具参数增量也会出现 |
| 模型流 | `content_block_stop` | `block_index` | 块结束 |
| 模型流 | `message_delta` | `stop_reason`、`usage` | 单条消息的结束原因与用量 |
| 模型流 | `message_stop` | 空对象 | 一条 assistant 消息结束 |
| 工具 | `tool_preparing` | `tool_call_id`、`name` | 模型开始生成调用，参数未完整 |
| 工具 | `tool_started` | `tool_call_id`、`name` | 工具开始执行 |
| 工具 | `tool_finished` | `tool_call_id`、`name`、`status`、`content`、`tool_view`、`content_truncated?` | `status` 为 `success`/`failed`/`denied` |
| 上下文 | `context_compacted` | `trigger`、`before_tokens`、`after_tokens` | 压缩完成 |
| 上下文 | `todos_updated` | `todos[]`（`id`、`content`、`status`） | 待办清单 |
| 上下文 | `hook_decision` | `hook`、`message`、`stopped` | 停止钩子决策 |
| 人工交互 | `question_asked` | `question_id`、`title`、`questions[]`（`id`、`text`、`options[]`、`multiple`） | 等待 `POST /answer` |
| 人工交互 | `question_closed` | `question_id`、`reason` | 回答、超时或取消 |
| 人工交互 | `approval_requested` | `call_id`、`name`、`arguments`（JSON 对象或文本） | 等待 `POST /approvals/{callId}` |
| 人工交互 | `approval_resolved` | `call_id`、`allowed` | 用户裁决结果 |
| 监控 | `monitor_updated` | `version`、`sections` | 前端据此刷新监控投影 |
| 控制 | `stream_reset` | `reason` | `event_gap` 或 `frame_too_large`；`closeStream=true` |

### C.2.3 回放、缺口与连接生命周期

| 场景 | 服务端行为 | 客户端应对 |
|---|---|---|
| 首连不带 `Last-Event-ID` | 从 `id=1` 回放 history，再转实时 | 新建会话可全量回放；打开历史会话建议用哨兵水位只收实时 |
| 带 `Last-Event-ID=seen` | 回放 `id >= seen+1` 的帧 | 用 `lastAppliedId` 去重 |
| `seen > 0` 且 `seen < first-1` | 判定 gap，发 `stream_reset(event_gap)` 并关流 | 水位设为 `Number.MAX_SAFE_INTEGER`，从 transcript 重建 |
| 单帧序列化后 >64KB | 替换为 `stream_reset(frame_too_large)` 并关流 | 同上，重建后继续 |
| 同一会话已有订阅者 | 新订阅替换旧订阅，旧连接被关闭 | 多标签同会话会互踢，属已知边界 |
| 最后订阅者断开 | 记录 `disconnectedAt`；宽限 60 秒后若仍在运行且 `cancel_on_disconnect=true`，触发中断 | 前端 45 秒无帧（含心跳）即重连 |
| 2 小时无事件 | cleaner 移除通道；下次连接新建空 history | 回放为空，靠 transcript 恢复 |

## C.3 工具清单

宿主注册 13 个工具，引擎内置 `todo_write`，模型共可见 14 个。`种类` 是 `ToolKind`；`破坏性` 为 true 的工具默认走审批；`调度` 指宿主工具的池化方式。

| 工具 | 种类 | 破坏性 | 调度 | 关键参数 | 边界与说明 |
|---|---|---|---|---|---|
| `web_search` | SEARCH | 否 | 快池 | `query`（必填）、`source`（tavily/baidu）、`max_results`（1–20）、`site_filter`、`recency_filter`、`topic`（general/news） | 返回标题、URL、摘要；结果包 `<untrusted>` |
| `web_fetch` | SEARCH | 否 | 快池 | `urls`（必填，最多 5） | 抓正文转 markdown；5MB 上限、50,000 字符截断；重定向最多 5 次 |
| `music_search` | SEARCH | 否 | 快池 | `query`（必填） | 只给第三方入口与平台搜索页，不下载音频 |
| `video_search` | SEARCH | 否 | 快池 | `query`+`platform`，或 `page_url` | 片名模式只给官方搜索页；详情页模式给第三方解析地址 |
| `novel_search` | SEARCH | 否 | 快池 | `keyword`（必填） | reader-engine 内置书源，按书名/作者返回书籍页 |
| `comic_search` | SEARCH | 否 | 快池 | `keyword`（必填） | 同上，漫画源 |
| `read_file` | READ | 否 | 快池 | `path`（必填）、`offset`、`limit`（最多 500） | 文本后缀白名单；支持 `tool_result://` 引用；不读图片/压缩包 |
| `list_dir` | READ | 否 | 快池 | `path`（默认 `download`）、`depth`（1–3，默认 3） | 目录在前；符号链接不跟随 |
| `write_file` | WRITE | 是 | 内联 | `path`（仅 `download/`）、`content` | 临时文件 + 原子移动；内容上限 1,000,000 字符 |
| `download_file` | WRITE | 是 | 慢池 | `url`、`path`（仅 `download/`） | 私网/回环/非标准端口拒绝；重定向最多 3 次；上限 100MB |
| `unzip_file` | WRITE | 是 | 慢池 | `path`、`to`（仅 `download/`）、`list_only` | zip/tar/tar.gz/gz；2,000 条目、单文件 100MB、总量 500MB、压缩比 1000:1 |
| `update_memory` | OTHER | 否 | 慢池 | `content`（必填） | 只追加一条记忆；单条 4,000 字符；不记录任务过程 |
| `ask_question` | OTHER | 否 | 内联 | `title`、`questions[]`（最多 4 个，含 `id`、`text`、`multiple`、`options[]`） | 阻塞等待回答，受 `eon.interaction.timeout_seconds` 限制 |
| `todo_write` | OTHER | 否 | 引擎内置 | `todos[]`（`content`、`status`：pending/in_progress/completed） | 按内容合并保留 id；清单随快照持久化 |

### C.3.1 工具结果与视图

- `ToolResult.output`：给模型的纯文本；失败时是「执行失败: …」。
- `ToolResult.toolView`：给前端的 JSON 字符串，长度上限 12,000 字符、条目最多 20、URL 上限 6,400 且不截断。
- `ToolResult.denied`：权限拒绝的结构性标记，计入 `permission_denials`；与执行失败不同。
- 大结果超过 `agent.engine.spill.spill-threshold-chars` 时落盘到 `tool_results/`，转录只留 `tool_result://` 引用。

## C.4 错误与状态码

统一错误体：

```json
{"code": "session_busy", "message": "会话正在运行中", "request_id": "<request_id>"}
```

| HTTP | 典型 `code` | 触发场景 | 客户端建议 |
|---|---|---|---|
| `400` | `bad_request` | 消息为空、引用不是 `upload/`、参数校验失败 | 修正请求；不要重试 |
| `400` | `invalid_user_id` | 后管路径里的用户标识格式不符 | 检查 `[A-Za-z0-9_-]{1,64}` |
| `401` | `scan_required` | 缺 token、token 无效/过期、验签服务失败 | 引导重新扫码；不要循环重试 |
| `402` | `token_quota_exceeded` | 用户额度耗尽 | 提示联系管理员；不要重试 |
| `404` | `session_not_found` | 会话不存在或不属于当前用户 | 回列表；不要枚举 |
| `404` | `file_not_found` | 文件不在双根下或已删除 | 重新列目录 |
| `404` | `memory_not_found` | 记忆 id 不存在 | 刷新列表 |
| `409` | `session_busy` | 会话正在运行，不能压缩/删除/重复受理 | 等当前 run 结束 |
| `409` | `no_active_turn` | 没有运行中的任务却要中断/steer | 刷新会话状态 |
| `409` | `no_pending_question` | 没有待回答问题 | 刷新详情 |
| `409` | `no_pending_approval` | 没有待审批操作 | 刷新详情 |
| `413` | `payload_too_large` | multipart 超过 50MB/52MB，或消息超长 | 压缩附件或拆分消息 |
| `429` | `too_many_requests` | 全局并发许可耗尽 | 退避重试；这是预期限流 |
| `503` | `quota_unavailable` | 额度账本不可用 | 稍后重试并告警 |
| `500` | `internal_error` | 未预期异常 | 带 `request_id` 报障 |

### C.4.1 状态码与 SSE 的配合

- `POST /chat` 返回 202 只表示「已受理」，不代表成功；最终结果看 `run_finished.reason`。
- `run_finished.reason` 常见值：`end_turn`（正常完成）、`max_turns`、`max_output_tokens`、`aborted`、`error`；预算耗尽与上下文超限都归 `error`，由 `message` 区分具体成因。
- 额度不足、会话忙、参数错误都在受理阶段以 HTTP 错误返回，不会进入 SSE。
- SSE 断流时先看 `stream_reset.reason`：`event_gap` 是回放缺口，`frame_too_large` 是单帧超限；两者都要求客户端从 transcript 重建。
