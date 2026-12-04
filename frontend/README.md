# Eon Agent 前端（frontend/）

Eon Agent 的内部前端模块：中性黑白灰风格的三栏检索助手界面。**纯前端**（Vue3 + Vite + TS + Pinia + 原生 CSS，无 UI 库），
通过同源 `/api` 调用 eon-agent 业务接口与 eon-scan 扫码接口。设计依据见 [`PLAN.md`](PLAN.md)。

- 技术栈：Vue 3.5、Vite 6、TypeScript 5.7、Pinia 2、vue-router 4、markdown-it 14。
- 视觉：中性黑白灰；明暗双主题（`html.dark` 切换，默认暗）。暗色近黑、亮色近白，面板为不透明中性实底；按钮常态为透明底细描边，hover 加中性浅底、加深描边并转为前景色；右栏文件／网页／环境图标与任务进度图标使用语义色，其余图标为中性灰阶；反色块仅用于文本选中、问答卡选中徽章与当前轮次刻度，文字与链接为中性灰阶。背景为纯色＋52px 中性网格；侧栏/顶栏/输入区/右栏/弹窗均为不透明实底，工具与思考行保持轻量文本行；全内联 SVG 图标，**不含表情符号**。
- 头部：左栏 logo 行 52px、主区顶栏 56px；顶栏为不透明实底＋细边框，仅开始对话后展示（首页/新会话隐藏）；顶栏菜单按钮仅左栏隐藏时显示（展开用），右栏开关常驻并带选中态。
- Logo：照搬 z-eon `LogoMark`（currentColor SVG）+ `public/favicon.svg` + 「Eon Wordmark」字体（`public/fonts/nunito-eon.woff2`）。
- 路由：`/` 首页、`/s/:id` 会话、`/admin` 运维后管；URL 与当前会话双向同步，刷新按 sessionId 恢复会话而非回首页。
- 布局：左栏（Logo 可点击返回首页/新建会话/会话列表/圆形 logo 头像+游客+主题切换）· 主区（聊天流 + 输入区）· 右栏（摘要/来源/产出）。左栏可隐藏（桌面折叠、移动抽屉）：宽屏默认展开，仅手动收起或窄屏自动隐藏，点击会话不收起（窄屏点击会话仅关抽屉）；展开时收起按钮位于左栏头部 logo 右侧，隐藏时首页在主区左上显示悬浮展开按钮、会话中经顶栏按钮展开；无设置入口。会话项运行中图标转 spinner、删除禁用；删除需确认、失败真实报错。右栏三块均无数据隐藏整块（全空留白）；摘要仅展示 recap 会话回顾，目标/待办由输入区任务胶囊承载，上下文移至圆环弹窗；来源按域名聚合折叠、可展开全部链接；产出支持 Markdown 渲染/HTML 沙箱预览与下载。
- 新会话右栏默认关闭；首页：logo + 「不止于检索」+ 副线「Eon Agent · 找资源、读资料、写报告」+ 会话/记忆真实计数 + 四能力卡（查资料/找资源/读文档/写报告，各带一句描述）；输入器占位「描述你要找的资源，或要调研的问题…」/「继续追问，或补充材料…」。
- 流式：每会话单 SSE 连接（新订阅替换旧订阅），fetch + ReadableStream 读取；增量按 `(turn, block_index)` 归约到内容块，工具调用在消息结束时按上游顺序出现并随即执行，完成后渲染结构化视图（检索命中/抓取列表），其中 web_search/web_fetch 结果并入右栏来源；run 结束以 transcript 对账重建，断流期间保留实时项。
- 附件：输入框内三层（暂存层默认隐藏/textarea/功能层）；附件按钮选入文件/图片只暂存不发送（chip/缩略图带删除×），paste 超 8000 字整段转文本 chip；发送时文字＋暂存附件捆绑 multipart 一次受理（允许纯附件）；发送后附件区（76px 缩略图＋232×48 定宽文件卡混排换行、底对齐）整体置于文本气泡上方，不露路径，点击经共享 FilePreview 预览（Markdown 渲染/HTML 沙箱/文本/图片/二进制下载）；刷新回放同路径不丢。
- 响应式：≥1280 三栏；900–1279 右栏抽屉；640–899 左栏亦抽屉；<640 单列 + 双抽屉。
- 弹窗（扫码/产出预览）尺寸流式自适应：`clamp()/vw/vh/dvh` 随视口宽高连续缩放（二维码 `clamp(150px, min(54vw,34vh), 210px)`），矮屏内部滚动不溢出。

## 目录结构

```text
frontend/
├─ package.json / vite.config.ts / tsconfig.json / index.html
├─ public/wechat-qr.jpg        # 公众号二维码（自托管素材）
├─ PLAN.md                     # 实施计划/设计依据
└─ src/
   ├─ main.ts / App.vue / router/
   ├─ styles/{tokens.css, base.css}   # 明暗令牌 + 基础样式
   ├─ icons/Icon.vue                  # SVG 图标集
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

## 本地开发

```bash
cd frontend
npm install
npm run dev        # http://localhost:5173
```

- dev 代理：`/api/v1`→`EON_AGENT_TARGET`（默认 `http://127.0.0.1:8080`）；`/api/auth`、`/api/wechat`、`/api/health`→`EON_SCAN_TARGET`（默认远程已部署 `https://scan.kong.gz.cn`）。
- 微信回调由远程 eon-scan 承接，本地无需运行 scan/微信回调；扫码门禁直接对接远程 scan。
- 远程 scan 的 `EON_SESSION` 为 `Domain=.kong.gz.cn`，localhost 开发经 `cookieDomainRewrite` 重写为 localhost 才能存下；生产前端在 `*.kong.gz.cn` 同父域无此问题。
- 流式对话需 eon-agent 运行且配置 LLM 密钥；或将 `EON_AGENT_TARGET` 指向已部署的 eon-agent。仅看界面/主题/响应式/扫码门禁可不启动本地后端。
- `npm run typecheck` 类型检查；`npm run build` 产出 `dist/`。

## 构建与部署

```bash
npm run build      # dist/
```

产物交独立 Caddy 静态托管（agent 站点），Caddy 同源反代：`/api/v1`→eon-agent:8080、`/api/auth`+`/api/wechat`→eon-scan:8088。
同源部署免 CORS；SSE 需 `proxy_buffering off`、不对 `text/event-stream` 开 gzip。

## 功能与后端映射

- 门禁：加载校验 token；无/过期→模态二维码（`useUnlock`：request→poll status→`GET /identity`→存 token）；任何 `401 scan_required` 重开门禁。
- 扫码模态与 `useUnlock` 照搬 z-eon（焦点陷阱/Escape/过渡/轮询状态机），文案：扫码或搜索「Eon元」→ 发送口令 → 即可体验全部功能；二维码自托管 `public/wechat-qr.jpg`。
- 对话：`POST /chat` → SSE（fetch + ReadableStream，带 Authorization + Last-Event-ID 重连）；`content_block_delta` 带 `turn`/`block_index`，按块归约文本/thinking 增量、工具折叠块、状态行。正文里按提示词契约独占段落/列表项的单链接（`[名称](地址)`）渲染为链接卡片（标题 + 域名 + 站点 favicon，favicon 加载失败回退首字），流式期间即成卡（不带 favicon，终态补齐）；句子内联链接与非契约写法保持超链接；报告预览不启用卡片。thinking 流式期间自动展开、结束自动收起；运行结束后最后一条 Agent 正文显示复制入口（复制本轮完整正文）、代码块 hover 复制按钮；压缩（自动/手动/微压缩/溢出重试）与审批/提问超时均推流内状态行。
- 对话导航：主区右侧按用户消息生成刻度目录，hover 显示该轮用户输入，点击定位；覆盖已加载轮次，向上翻加载更早历史后补齐。离开底部时底部中央显示圆形回底按钮；≤900px 隐藏目录、保留回底按钮。
- 工具参数生成：后端 `tool_preparing` 只更新等待提示，不提前创建工具块；工具参数仍在模型流结束后按完整内容发出。
- 输入区：任务胶囊（hover 即显待办列表、点击兜底触屏；显隐由后端待办状态驱动：全部完成即清空隐藏，新写入重新出现）与审批卡 docked 在输入框上方；问答卡待答时替换输入框（一次一题、单选自动前进下一题、多选与自由文本手动前进；底部显式「提交答案」按钮，全答才提交、缺答跳回该题；支持上一题回退、无偏好和终止任务），标题与选项按内容换行完整显示，超长时卡片内部滚动；刷新页面后按会话详情的 `pending_question` / `pending_approval` 恢复待答与待审卡片。输入框内三层：暂存层（默认隐藏；运行中/压缩中允许暂存、发送阻断）/textarea（3 行起、自动增高≤8 行；paste 超 8000 字整段转 chip）/功能层（附件、上下文圆环、停止/发送），②③ 间单条虚线。上下文圆环仅在有占用数据时展示，鼠标移入即显或点击弹出「上下文窗口」popover（移入弹窗保持、离开关闭）：百分比、进度条、分项占用（系统提示词/系统工具/消息/附件/其他，>0 才显示）、「压缩上下文」按钮（运行中/submitting/压缩中禁用；空闲调 `POST /compact`，压缩期间推「正在压缩上下文…」状态行并禁点，完成后同步详情刷新右栏 recap）。footer 为「内容由 AI 生成，请仔细甄别」。
- 运行控制：发送/中断（`interrupt`）；审批（`approvals/{callId}`）；问答（`answer`）。
- 错误提示：统一顶部 toast 弹窗（自动 4s 消失、可手动关闭），不在底部内联；发送失败保留草稿；5xx 显示友好文案「服务内部错误，请稍后重试」。
- 右栏：摘要（recap 会话回顾）、来源（仅聚合 web_search/web_fetch 的 URL 域名，音乐/视频入口链接不进来源）、产出（`files/list`+`content` 预览+`raw` 下载，Bearer blob 下载）；三块无数据隐藏整块，全空留白；预览浮层 Esc 关闭，下载失败错误 toast。
- 会话：列表游标分页（项含 running，运行中 spinner＋禁删）、切换（transcript 回放 + live-only SSE）、删除（确认对话框 Esc 可关；失败按后端消息 toast）。

## 与后端的边界

- 前端不持有任何密钥；身份 token 由 eon-scan 签发，eon-agent 远程验签。
- 历史消息来自 transcript（`GET /sessions/{id}`，按 seq 尾部取页，默认 100 条），实时增量来自 SSE。打开/刷新/切换会话强制贴底看最新消息，滚动到顶部自动加载更早一页并回补滚动位置（无手动按钮）；运行中不加载历史，避免打断实时流。每会话独立 SSE 连接并复用（上限 3，超出关最旧；删除会话关其连接），发送前确保该会话连接已建立；`run_finished` 以 transcript 对账重建（覆盖本轮完整历史，保留已加载更早页与终态状态行）；后端单流约束为新订阅替换旧订阅，404 停止重连。多标签同会话会互踢（单流），属已知边界。
- SSE 恢复三层：45s 静默看门狗（3×心跳）主动 abort 重连（代理吞 RST 时兜底）；重连对账（本地 running 而服务端已结束→清水位重建解锁）；帧 id 回退检测（服务重启计数归零→清水位按 transcript 恢复）。stream_reset 同走清水位恢复。
- SSE 终态：404 丢弃该会话连接且不重连；401 丢弃连接并清 token，重新获取身份（cookie 换 token 或扫码）后 `identity.ready` 由 false→true，按当前 URL 重开会话并重建连接；传输层不自行重连。
- 单实例后端；前端不做水平扩容假设。

## 测试

- 后端单元/集成：仓库根 `mvn -B test`（含提示词契约、SSE 替换语义契约）。
- 全功能 E2E（脚本置临时实测目录、不入仓库；直连后端构造合法 token）：覆盖健康/门禁 401、chat 202、SSE 单流替换与旧流关闭、text_delta 增量、run_finished、重连从 0 回放、事件 id 单调、会话列表/详情/上下文、跨用户隔离、自然语言触发 ask_question + 作答续跑、write_file 审批 + 允许 + tool_finished、files list/content/raw + 越界 404、interrupt=aborted、记忆写入/删除、空闲压缩、删除会话 404。
- 浏览器实测：流式增量逐字增长（页内 50ms 采样）、圆环弹窗、logo 回首页、/s/:id 刷新恢复、明暗主题、响应式抽屉；运行中 spinner 与禁删、运行中暂存、hover 胶囊、thinking 自动展开、结束对账后消息/代码块复制、压缩状态行与 recap 同步、右栏空块留白、Esc、下载失败 toast、审批/提问超时状态行。

## 已知限制

- 扫码门禁对接远程已部署 eon-scan（微信回调在其上），本地无需 scan；但流式/审批/问答 E2E 需 eon-agent 运行且配 LLM 密钥（或 `EON_AGENT_TARGET` 指部署环境），建议部署环境补测断线重连与刷新恢复。
- 历史分页不设 DOM 条数上限：长会话向上翻页按需累积，极端条数下渲染开销随已加载量增长，后续如需可加窗口化。
- 刷新页面时待答的审批/问答由会话详情恢复；若刷新发生在卡片出舱前（详情返回后卡才到达），仍以随后的 SSE 帧为准。
- 右栏来源仅展示域名（未用 tool_view 的标题/日期）；产出未展示大小。
- 部分图标按钮触摸目标 <40px；token 存 localStorage 为既定取舍（XSS 可窃 12h token）。