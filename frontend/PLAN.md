# Eon Agent 前端设计依据（frontend/）

本文档描述前端模块既定的布局、交互与视觉事实，作为实施与验收依据。模块概览、本地开发与部署见 [`README.md`](README.md)。

## 1. 定位 / 技术栈

- 位置：`eon-agent/frontend/` 内部模块，纯前端：Vue 3 + Vite + TypeScript + Pinia + vue-router + 原生 CSS 变量（无 UI 库）；正文 markdown-it 渲染（html:false）。
- 同源 `/api`：`/api/v1` → eon-agent；`/api/auth`、`/api/wechat` → eon-scan。dev 经 vite proxy，生产经 Caddy 同源反代（免 CORS）。
- 身份：Bearer v1 token（eon-scan 远程验签＋缓存）；`401 scan_required` 开扫码门禁；token 存 localStorage。
- 路由：`/` 首页、`/s/:id` 会话；URL 与当前会话双向同步，刷新按 sessionId 恢复。

## 2. API 与 SSE 映射

业务接口（均带 Bearer）：`POST /chat`（multipart：message/session_id/files，文字＋暂存附件一次受理，允许纯附件）；`GET /sessions` 游标分页（项含 running）；`GET /sessions/{id}` 详情＋transcript 尾页＋running＋context_usage＋todos＋recap（`limit`/`before_seq` 向上分页，`next_before_seq` 为更早一页上界，null 表示已到最早）；`GET /sessions/{id}/context`；`POST /sessions/{id}/compact`（空闲）；`DELETE /sessions/{id}`（运行中 409）；`POST /sessions/{id}/interrupt`、`/answer`、`/approvals/{callId}`；`GET /sessions/{id}/events` SSE；`GET /sessions/{id}/files/list|content|raw`；`GET /memories`。

SSE 用 fetch + ReadableStream 读取（EventSource 无法带 Authorization）；Last-Event-ID 重连，帧 id 水位去重。**每会话单流：新订阅替换旧订阅**。

| 事件 | UI |
|---|---|
| user_message | 用户气泡；images 渲染缩略图，[附件] 行渲染引用卡 |
| content_block_start(text/thinking) | 按 turn+block_index 建块 |
| content_block_delta(text/thinking) | 直接追加到对应块（无二次缓冲） |
| content_block_start(tool_use) | 消息结束时按上游 index 创建工具行 |
| content_block_delta(input_json_delta) | 参数随工具块一次性给出 |
| tool_started / tool_finished | running → 终态；渲染结构化视图（检索命中/抓取列表）；search/fetch 成功并入右栏来源 |
| todos_updated | 任务胶囊实时进度 |
| approval_requested / approval_resolved | 审批卡出现 / 消失；用户裁决本地即关卡片，事件到达时卡片仍在（超时/中断等外部裁决）推 warn 状态行 |
| question_asked / question_closed | 问答卡替换输入框 / 恢复；timeout/cancelled 推 warn 状态行 |
| context_compacted | 流内状态行（触发类别＋压缩前后 tokens）＋圆环与 recap 刷新 |
| run_started / run_finished | 发送↔停止、状态行、侧边栏 running spinner 同步；run 结束按 transcript 对账（保留更早页与状态行） |
| stream_reset | 按 transcript（含 tool_view）尾页重建；更早历史由向上分页加载 |

事件→渲染模型的唯一归约入口为 `stores/chatReducer.ts`；`stores/chat.ts` 只管连接、调度与刷新。

## 3. 三栏布局

```
┌────────────┬───────────────────────────────────────────┬─────────────┐
│ 左栏 276    │ 主区（弹性）                                │ 右栏 320     │
│ Logo(回首页)│ 顶栏：会话标题 ·············· [右栏开关]     │ 摘要(recap)  │
│ [+新建会话] │ 聊天流：用户右气泡 / Agent Markdown /        │ 来源         │
│ 会话列表    │   thinking 流式自动展开 / 工具行 / 状态行     │  域名聚合    │
│ (运行spinner│ 输入区（docked，见 §4）                      │ 产出         │
│  删除需确认)│                                           │  预览/下载   │
│ 游客 主题   │                                           │             │
└────────────┴───────────────────────────────────────────┴─────────────┘
```

- 顶栏仅开始对话后展示，带细底边框；菜单按钮仅左栏隐藏时显示。左栏宽屏默认展开，仅手动收起或窄屏自动隐藏；点击会话不收起左栏（窄屏仅关抽屉）。会话项运行中图标转 spinner（列表 DTO running＋当前会话 SSE 同步＋无连接会话低频校正），运行中删除禁用；删除需确认，失败按后端消息 toast、不误报成功。
- 左栏底部：圆形 logo 头像＋游客＋日/月主题切换（无设置入口）。
- 右栏：摘要仅 recap 会话回顾、来源按域名聚合（折叠 8 域、展开回完整 URL 列表）、产出列 download/（含 download/reports/），三块均无数据隐藏整块，全空时右栏留白；产出 Markdown 渲染预览、HTML/SVG 走 sandbox iframe、raw 下载。新会话右栏默认关闭。
- 首页：logo＋「不止于检索」＋副线「Eon Agent · 找资源、读资料、写报告」＋会话/记忆真实计数＋四张中性能力卡（查资料/找资源/读文档/写报告）。

## 4. 输入区（docked，不随聊天流滚动）

上层卡片与输入框之间以留白分隔。上层自上而下：
1. 任务胶囊「步骤 x/y」：默认收起，hover 即显完整待办列表（移入卡片保持、离开 200ms 宽限关闭；点击兜底触屏）；显隐由后端待办状态驱动（全部完成即清空隐藏，新写入重新出现）；运行中图标旋转，todos_updated 实时刷新。
2. 审批卡（approval_requested 时）：工具名人性化＋目标路径＋参数预览＋[拒绝][允许]。
3. 问答待答时：问答卡整体替换输入框容器；footer 展示免责。

输入框内三层：① 暂存层（默认隐藏，有暂存附件才渲染）：图片缩略图/文件卡/文本卡，各带删除×，多项换行；与 textarea 间无分隔线仅间距。② textarea（3 行起、自动增高≤8 行；占位「描述你要找的资源，或要调研的问题…」/「继续追问，或补充材料…」）；paste 超 8000 字整段转文本 chip 不插入输入框；键入超阈显示提示、发送时整段转 chip。③ 功能层：附件按钮（多选文件/图片，运行中/压缩中允许暂存、发送阻断）、上下文圆环（无数据隐藏；hover 即显分类账目弹窗＋压缩按钮，运行中/submitting/压缩中禁用，压缩期间显示进行中状态行；压缩后同步详情刷新右栏 recap）、停止（圆形）/发送（描边圆键，hover 加中性浅底、加深描边并转为前景色；文字或暂存附件非空且非运行/非压缩中可用，允许纯附件发送）。②③ 间以留白分隔。发送＝文字＋暂存附件捆绑 multipart 一次受理，成功后清空草稿与暂存。footer 居中「内容由 AI 生成，请仔细甄别」。

聊天流呈现：thinking 块流式期间自动展开、结束自动收起（可手动切换）；运行结束后最后一条 Agent 正文显示复制入口（复制本轮完整正文），代码块 hover 右上角复制按钮（渲染链注入、事件委托）；压缩/审批超时/提问超时均推流内状态行；预览浮层与删除会话对话框支持 Esc 关闭；产出/预览下载失败统一错误 toast。

用户消息渲染态：附件区整体在文本气泡上方——76px 图片缩略图＋232×48 定宽文件卡（图标/文件名省略号/大小）混排换行、底对齐、右对齐限宽 76%；不露路径 prose；点击经共享 FilePreview 预览（Markdown 渲染、HTML/SVG 沙箱 iframe、文本、图片直读、二进制仅下载）；产出面板复用同一预览组件；回放同路径。

## 5. 视觉规范

- 双主题 `html.dark`，默认暗；左下按钮切换，localStorage 持久化。
- 主题令牌（中性黑白灰；亮色为同一语言的日光版）：

| 令牌 | 暗 | 明 |
|---|---|---|
| bg | #0a0a0a | #f5f5f5 |
| bg-sidebar | #101010 | #ececec |
| panel | #161616 | #ffffff |
| panel-2 | #1f1f1f | #efefef |
| surface-solid | #141414 | #ffffff |
| border | rgba(255,255,255,.12) | rgba(17,17,17,.12) |
| fg | #f2f2f2 | #111111 |
| muted | #9a9a9a | #666666 |
| accent | #f2f2f2 | #111111 |
| accent-soft | var(--hover) | var(--hover) |
| danger | #fb7185 | #dc2626 |
| danger-btn | #b91c1c | #b91c1c |
| success | #34d399 | #059669 |
| warning | #fbbf24 | #b45309 |

- 背景层：`body` 纯色底，`body::after` 为 52px 中性网格径向遮罩；只作空间参考，不承载信息。
- 表面与描边：侧栏、顶栏、输入区、右栏、弹窗均为不透明实底；边框统一用 `--border` / `--border-strong`；抽屉与预览、删除确认、任务/上下文弹层用 `--surface-solid` 保证可读性。
- 按钮常态为透明底＋`--border` 细描边＋`--muted` 图标，hover 用 `--hover` 浅底、`--border-strong` 描边与 `--fg` 图标；禁用态降透明度且不响应 hover；反色块仅用于文本选中、问答卡选中徽章与当前轮次刻度。右栏文件／网页／环境图标与任务进度图标为语义色例外：文档蓝、图片紫、网页青、环境按模型蓝／工作区琥珀／运行态绿分配，进行中琥珀、完成绿，色值用 `color-mix` 混 `--fg` 随主题翻转；运行中任务胶囊为青紫渐变边框＋发光。品牌字标、首页标题与 Markdown h2 为纯色文字；用户消息为中性实底气泡；工具/思考行保持无卡片文本行，展开为左线缩进与参数块。
- 表格外包滚动容器：桌面圆角描边，窄屏横向滑动并显示「左右滑动查看完整表格」提示；等宽字体用于代码/参数/胶囊/品牌眉标。
- **禁止表情符号**：全部图标为内联 SVG 组件集。
- 失败提示顶部 toast（自动消失＋可关闭），不内联；删除会话先确认。

## 6. 响应式

| 断点 | 布局 |
|---|---|
| ≥1280 | 三栏全显 左276/主弹性/右320 |
| 900–1279 | 右栏抽屉（顶栏开关）；左栏展开 |
| 640–899 | 左/右皆抽屉；主区全宽 |
| <640 | 单列＋双抽屉；输入区全宽 |

抽屉 transform 过渡＋纯色遮罩，抽屉底板不透明；rem+clamp 自适应；弹窗尺寸流式（clamp/vw/vh/dvh）。

## 7. 目录与状态

```
frontend/
├─ package.json / vite.config.ts / tsconfig.json / index.html
├─ public/（favicon.svg / 二维码 / 字体）
└─ src/
   ├─ main.ts / App.vue / router/
   ├─ styles/{tokens.css, base.css}
   ├─ icons/Icon.vue
   ├─ api/{http,scan,agent,sse,types}.ts
   ├─ stores/{identity,sessions,chat,chatReducer,ui}.ts
   ├─ composables/{useUnlock,useAutoScroll,useStreamingMarkdown}.ts
   ├─ utils/{markdown,toolPresentation,attachmentPresentation,copy}.ts
   └─ components/
      ├─ layout/{AppShell,LeftSidebar,TopBar,RightPanel}.vue
      ├─ chat/{ChatStream,TurnRail,UserMessage,ImageThumb,FilePreview,AgentMessage,ThinkingBlock,ToolBlock,StatusLine,HomeHero,WaitingIndicator}.vue
      ├─ composer/{Composer,TaskCard,ApprovalCard,QuestionCard,ContextMeter}.vue
      ├─ panel/{SummaryPanel,SourcesPanel,OutputsPanel}.vue
      └─ {LogoMark,UnlockModal,Toast}.vue
```

- chatReducer：history/live 两层；实时层按 (turn, block_index) 归约，历史层由 transcript 纯构建；工具索引持有响应式代理。
- toolPresentation：tool_view 归一（SSE 对象 / transcript JSON 字符串两形态）、来源去重聚合、工具主行「动作＋对象」呈现模型。
- chat：每会话连接 Map（上限 3）、run 结束 transcript 对账、stream_reset 恢复、上下文/产出刷新。

## 8. 验收

- 后端 `mvn test` 70 绿；引擎 257 绿；前端 `npm run typecheck` / `npm run build` 通过。
- 浏览器实测（Playwright msedge 截图留证）：流式增量、工具调用流末成块、任务胶囊联动、来源/产出联动、刷新回放不丢来源、附件上传缩略图/引用卡与回放、明暗主题、响应式、删除确认、扫码门禁；运行中侧边栏 spinner 与禁删、运行中暂存附件、hover 胶囊即显、thinking 流式自动展开、结束对账后消息/代码块复制、压缩流内状态行与 recap 同步、右栏空块留白、Esc 关预览/删除对话框、下载失败 toast、审批/提问超时状态行。