# Eon Agent

面向小团队（3–5 人）的全网资源检索助手：Java 17 + Spring Boot 3.5 后端提供 REST/SSE API，仓库内含内部前端模块 `frontend/`。
以检索为核心手段，帮用户定位各类资源（视频、音乐、小说、漫画、新闻等），并对热点事件做带来源的完整时间线调研。
引擎内核来自独立项目 `agent-engine`（坐标 `cn.kong.agent:agent-engine`），书源解析来自独立项目 `reader-engine`（坐标 `cn.kong:reader-engine`），均以普通 Maven 依赖从本地仓库解析，构建前需在各自工程 `mvn install`；
本仓库负责工具实现与接入层，`mvn package` 在 `target/` 生成可执行 jar，部署前需手动复制/上传到 `deploy/`。

服务端验签扫码身份 token（`Authorization: Bearer`），以验签后的 `sub` 隔离不同用户的会话、记忆与文件；
服务本身不提供注册/登录、用户资料、角色、团队空间或会话共享。

## 能力

- 全网检索：`web_search` 统一工具按 `source` 选源——`tavily`（通用/国际，LLM 原生清洗正文）与 `baidu`（中文娱乐/八卦/短剧）；`topic=news` 走新闻；`web_fetch` 以浏览器请求头抓取正文，解压 gzip/deflate、探测 charset、回放 Cookie，抽正文容器后转 markdown，挑战页与登录墙明确报错
- 资源定位：给资源名称/平台与可访问地址（需要时附简介/评分）；媒体不下载，文档/报告可下载留存
- 压缩包解压：`unzip_file` 支持 zip / tar / tar.gz / gz，解压到 `download/`；可先 `list_only` 看条目；逐条目校验路径、跳过符号链接、按条目数与字节限额中止，路径穿越与压缩炸弹均拒绝
- 音乐搜索：`music_search` 按歌名生成第三方音乐入口与各平台搜索页，均为可直接打开的地址
- 视频搜索：`video_search` 按片名 + 平台只给该平台的官方搜索页；用户通过提问粘贴详情页链接后，返回全部第三方解析地址
- 小说/漫画搜索：`novel_search` / `comic_search` 按书源顺序检索内置书源，按书名或作者返回书籍页面与来源
- 先确认后动工：找资源、调研、写报告等任务先用提问确认范围，再执行
- 时间线调研：多轮检索 + 交叉验证，按时间归并事件，落盘带来源的 Markdown 报告到 `download/reports/`
- 多步 Agent loop：流式文本/thinking、工具调用、轮次/预算/重复调用保护（引擎内核提供）
- 上下文预算：分类 usage、自动摘要阈值、MICRO 旧结果掩码（`read_file` 以「工具名 + 参数」占位符回收、不落盘）、reactive 压缩与熔断、空闲会话手动压缩；全量压缩成功即落盘快照
- 工具调度：READ/SEARCH 快池并行、写入慢池串行、结果按上下文余量动态阈值落盘（`read_file` 写时不落盘）、MICRO 对其余非只读工具旧结果补录落盘
- 破坏性操作审批：`write_file`/`download_file`/`unzip_file` 执行前出舱审批，经 API 允许/拒绝，拒绝结果回填模型
- 待办：引擎内置 `todo_write`，清单随快照 `state.json` 持久化；停止前若仍有未完成项，Stop 钩子注入提醒继续，连续 5 轮无变化时提示确认进展
- 附件与多模态：附件在输入框暂存（chip/缩略图），与文字同条消息手动发送；超阈粘贴客户端整段转文件 chip；`POST /uploads` multipart 上传返回引用，`POST /chat` JSON 携带 `uploads` 数组受理，落盘归一化＋引用卡（消息体小、可压缩），图片降采样后以 ImageRef 进模型多模态内容块；全文经 `read_file` 按需分页取回
- SSE 事件流：会话级通道，引擎事件 + 宿主事件汇流，`Last-Event-ID` 回放、断线重连、缺口降级
- 会话 transcript：JSONL 为事实源，可从 transcript 恢复
- 会话隔离：验签后的 `sub` 作为隔离键，隔离会话、记忆与文件
- 单实例部署：SQLite + 本地文件，Docker Compose 一键构建运行

## 使用示例

- 资源定位：「帮我找几首适合深夜写代码听的纯音乐」→ 检索后给出曲名、平台与可访问收听链接。
- 资源定位：「找一部最近热门的逆袭短剧」→ 用 `baidu` 源检索中文内容，给出剧名、平台与观看链接。
- 音乐搜索：「找一下《晴天》」→ 给出第三方音乐入口与各音乐平台搜索页地址。
- 视频搜索：「《庆余年》在哪能看」→ 确认平台后只给该平台官方搜索页，用户通过提问粘贴详情页链接后返回全部解析地址。
- 小说/漫画搜索：「找一下《斗破苍穹》的小说和漫画」→ 分别检索小说源与漫画源，给出书籍页面地址与来源。
- 时间线调研：「调研俄乌冲突的完整脉络」→ 多轮检索起因/关键节点/最新进展，交叉验证日期，落盘 `download/reports/俄乌冲突时间线.md`，返回结论摘要与报告路径。

## 工程结构

```text
agent-engine  引擎内核（本地仓库依赖 cn.kong.agent:agent-engine）：主循环、会话、上下文、待办、钩子、端口、事件
reader-engine 书源/漫画源引擎（本地仓库依赖 cn.kong:reader-engine）：内置书源与解析
src/          后端单模块（cn.kong.eon），按能力分包：
              能力：chat/{upload,dto}   session          sse       tool/{web,fs,media,agent}
                    search              reader           memory    quota/{admin}
                    file                monitor          identity  interaction
              基座：storage/{db,transcript,artifact}      web       config
                    runtime（引擎装配）  llm（模型客户端）
frontend/     内部前端模块（Vue3 + Vite，见 frontend/README.md）
deploy/       部署模板（Docker Compose、Dockerfile）；jar 从 target/ 手动上传到服务器的 deploy/
```

后端为单模块，依赖 `agent-engine` 与 `reader-engine`。业务能力按领域分包：`chat`（对话受理、附件上传、
steer）、`session`（会话生命周期与上下文压缩）、`tool`（纯 Java 工具实现，按能力分 `web`/`fs`/`media`/`agent`
子包）、`search`（检索提供方）、`reader`（阅读引擎编排）、`memory`、`quota`（额度核算，`admin` 为运维后管）、
`file`（工作区文件接口与类型口径）、`monitor`、`identity`、`interaction`、`sse`（事件流通道）。
基座包为 `storage`（`db` 数据库与会话索引、`transcript` 会话真相源与快照、`artifact` 工作区沙箱与工具结果工件）、
`web`（HTTP 横切：request_id、身份过滤、错误封装、健康检查）、`config`（参数绑定）、`runtime`（引擎装配与
提示词分节）、`llm`（模型客户端）。依赖方向自下而上：基座 → 能力 → 接入（`chat`/`sse`/`monitor`）。
引擎内核不依赖 Spring，通过 `EngineAutoConfiguration` 自动装配 `AgentRuntime`，端口适配器、
提示词分节、钩子以 Bean 注入。引擎行为参数前缀 `agent.engine.*`，应用参数前缀 `eon.*`。

## 快速开始

### 方式 A：Docker Compose（推荐部署）

需要 Docker Engine 24+ 和 Compose v2。镜像只负责运行：本机打包后把 `target/eon-agent-1.0.0.jar` 上传到服务器的 `deploy/` 目录，再构建镜像。

```bash
# 本机：打包（引擎需已 mvn install）
mvn -B package
# 把产物上传到服务器的 deploy/（scp/rsync 均可）
scp target/eon-agent-1.0.0.jar <server>:<path>/eon-agent/deploy/

# 服务器：构建并启动
cd deploy
cp .env.example .env
chmod 600 .env

# 编辑 .env：填入模型、Tavily/百度搜索密钥
docker compose up -d --build
docker compose ps
curl http://127.0.0.1:8080/api/v1/health
```

API 基址为 `http://<服务器IP>:8080/api/v1`，受保护请求需带 `Authorization: Bearer <token>` 头。
身份 token 由 eon-scan 扫码服务签发，完整接入见 [`deploy/README.md`](deploy/README.md)。

### 方式 B：本地开发

两个引擎以普通 Maven 依赖从本地仓库解析，首次构建前需在各自工程执行 `mvn install`。

本地密钥放在 `config/application-local.yml`（已 gitignore，不会提交），结构：

```yaml
eon:
  llm:
    api_key: "<key>"
  web_search:
    tavily:
      api_key: "<Tavily key>"
    baidu:
      api_key: "<百度千帆 AI Search key>"
```

后端（JDK 17 + Maven）：

```powershell
$env:EON_LLM_BASE_URL = "https://<openai-compatible-endpoint>/v1"
$env:EON_LLM_MODEL = "<model>"
$env:SPRING_PROFILES_ACTIVE = "local"
# 可选：境外检索经代理转发
$env:EON_PROXY_HOST = "127.0.0.1"
$env:EON_PROXY_PORT = "7890"

mvn -B clean verify
java -jar target/eon-agent-1.0.0.jar
```

`config/application-local.yml` 只在本机存在；生产环境仍通过 `deploy/.env` 注入密钥。

健康检查：`GET http://localhost:8080/api/v1/health`。

## 用户标识与安全

本服务不提供注册/登录，也没有用户资料、角色、团队空间或会话共享。所有受保护请求通过
`Authorization: Bearer <token>` 传入身份 token，后端验签后以 `sub` 作为用户标识隔离会话与数据：

- token 由独立服务 eon-scan 在用户扫码关注后签发，`sub` 为 OpenID 的 HMAC 哈希（稳定、假名）；
- 后端远程调用 eon-scan `/api/auth/identity/verify` 验签，结果按 token 有效期缓存；
- 缺失、无效或过期 token 统一返回 `401 scan_required`，前端据此引导扫码；
- 验签失败或服务不可达一律拒绝（fail-closed）；`/api/v1/health` 是唯一的公开运维接口。

> 身份以验签后的 `sub` 为准，不信任客户端自报标识。部署前请阅读
> [`deploy/README.md`](deploy/README.md) 的“用户标识接入”。

## 主要接口

| 接口 | 说明 |
|---|---|
| `POST /api/v1/chat` | JSON（message/session_id/uploads）发起对话：文字＋已上传附件一次受理，202 返回 `session_id`、`stream_url`、`title`；允许纯附件无文字。附件先经 `POST /api/v1/uploads` multipart（file、可选 session_id）上传 |
| `GET /api/v1/sessions/{id}/events` | 会话级 SSE 事件流，跨 run 持续开放，带 `Last-Event-ID` 增量回放 |
| `GET /api/v1/sessions` | 会话列表，游标分页，项含 running 运行态 |
| `GET /api/v1/sessions/{id}` | 会话详情、transcript 消息、running 状态、上下文用量、待办清单；历史按 seq 尾页分页（`limit`、`before_seq`），`next_before_seq` 为更早一页上界，null 表示已到最早 |
| `GET /api/v1/sessions/{id}/context` | 当前上下文账目 ContextAccount |
| `POST /api/v1/sessions/{id}/compact` | 手动压缩上下文；仅空闲会话，运行中 409 |
| `DELETE /api/v1/sessions/{id}` | 删除会话；运行中返回 409 |
| `POST /api/v1/sessions/{id}/interrupt` | 中断当前运行 |
| `POST /api/v1/sessions/{id}/steer` | 插入一条引导消息（下一轮生效） |
| `POST /api/v1/sessions/{id}/answer` | 回答 `ask_question` |
| `POST /api/v1/sessions/{id}/approvals/{callId}` | 裁决破坏性操作审批，body `{allowed}` |
| `GET /api/v1/sessions/{id}/files/list` | 只读列出工作区目录 |
| `GET /api/v1/sessions/{id}/files/meta` | 文件元信息 |
| `GET /api/v1/sessions/{id}/files/content` | 文本预览（≤200KB） |
| `GET /api/v1/sessions/{id}/files/raw` | 原始下载 |
| `GET /api/v1/memories` | 当前用户标识下的跨会话记忆 |
| `DELETE /api/v1/memories/{id}` | 删除单条记忆 |
| `GET /api/v1/admin/me` | 后管身份校验；非白名单返回 403 |
| `GET /api/v1/admin/users` | 后管用户额度列表，`query` 模糊匹配用户标识 |
| `POST /api/v1/admin/quota/{userId}/reset` | 后管重置指定用户已消耗额度，写审计 |
| `GET /api/v1/health` | 公开健康检查：SQLite、磁盘状态 |

SSE 信封为 `{v, type, session_id, turn?, timestamp, data}`；事件含引擎运行/模型/工具/治理事件；`content_block_delta` 带 `turn`/`block_index`，前端按块归约
与宿主事件（`todos_updated`、`question_asked`、`question_closed`、`approval_requested`、
`approval_resolved`）。客户端必须用 `fetch` 读 SSE，因为浏览器原生 `EventSource` 不能设置
`Authorization` 头和手动 `Last-Event-ID`。

## 配置与数据

- 引擎行为参数：`application.yml` 的 `agent.engine.*`（loop/budget/window/spill/compaction/session）。
- 应用参数：`eon.*`（identity/llm/web_search/agent/context.system_prompt_path/budget/pool/interaction/sse/storage/limits/tools/attachments）；密钥只从环境变量读取。
- 附件摄入：`eon.attachments`（image_max_mb 5 / file_max_mb 50 / downsample_max_px 2048 / request_image_max_mb 20）。附件拍平落 `upload/`（用户输入区，agent 只读），字节真相源在工作区文件；超阈粘贴转换在前端（8000 字）。
- 身份验签：`eon.identity`（`base_url` 默认 `https://scan.kong.gz.cn`、验签超时与缓存上限）；远程验签，无需密钥。
- 交互等待：`eon.interaction.timeout_seconds` 默认 600 秒（提问与审批）。
- 阅读引擎：`eon.reader.timeout_seconds` 默认 10 秒（按书源顺序搜索的总体截止时间）、`max_results` 默认 20（去重后的返回条数）；书源内置在 `reader-engine` jar。
- 检索源：`eon.web_search`（`default_source`、`tavily.api_key/base_url`、`baidu.api_key/base_url/search_source`）；`eon.tools.proxy` 配置境外检索/抓取代理。
- 运维后管：`eon.admin.subs`（或环境变量 `EON_ADMIN_SUBS`，逗号分隔）配置管理员 `sub` 白名单，为空时 `/api/v1/admin/**` 一律 403；页面 `/admin` 列表展示全部用户、支持搜索与「重置已消耗」，操作写入审计。
- 抓取参数：`eon.tools.web_fetch`（`max_content_length`、`max_urls`、`per_url_timeout_seconds`、`total_timeout_seconds`、`user_agent` 留空用内置 Chrome UA、`max_redirects`、`retries`）。
- 数据默认在 `./home/workspace`：SQLite、`{session}/transcript.jsonl`、`{session}/state.json`、工作区、记忆。
- 工作区双根：`{session}/download/` 产出区（agent 读写，报告放 `download/reports/`）、`{session}/upload/` 用户输入区（agent 只读，宿主摄入写入）；工具与文件接口路径带显式根前缀；`tool_results/` 由系统引用读取。
- 引擎快照 `state.json` 保存用量、压缩状态、轮次与待办清单。
- SQLite 缺表即建，不做 schema 版本管理（不含 users 表，`user_id` 即验签 `sub` 隔离键）。
- 单实例：会话缓存、SSE 通道、SQLite 和本地文件都不跨实例。
- `message_count` 按 chat 请求累加，不是 transcript 消息条数。

## 测试

```bash
# 后端（引擎依赖来自本地仓库，需先 mvn install）
mvn -B test
```

引擎源码仓库的测试可在对应目录自行执行，不是本仓库构建的前置条件。

## 文档

- 部署指南（Docker Compose）：[`deploy/README.md`](deploy/README.md)
- 前端模块：[`frontend/README.md`](frontend/README.md)

## 当前边界

- 后端仅提供 API，前端为内部模块 `frontend/`；支持文字＋文件/图片附件，附件暂存后与文字同条消息手动发送。
- 没有会话重命名接口。
- 引擎升级：在引擎工程 `mvn install` 后调整 `agent-engine.version` / `reader-engine.version`，重新 `mvn package`。
- 中断由运行域取消广播即时生效：关闭在途模型流、取消在途工具，已生成内容保留并以 `aborted` 收尾。
- `read_file` 只读文本文件（后缀白名单，无后缀按文本尝试），图片与压缩包直接拒绝并提示替代做法；非 UTF-8 文本明确报错，不做转码。
- 压缩包只支持 zip / tar / tar.gz / gz，7z 与 rar 明确报不支持；单次解压限额 2000 条目、单文件 100 MB、总量 500 MB、压缩比 1000:1，超限即中止并清理本次新建目录。
- 媒体资源只给可访问地址，不下载音频/视频；第三方入口与解析地址的可用性、内容合规由对应站点决定。
- 小说/漫画结果来自 `reader-engine` 内置第三方书源，源失效或限流时会出现部分源缺失；只给书籍页面地址，不下载正文。阅读引擎的全局缓存非线程安全，搜索按书源串行执行，并发搜索会排队；自带 HTTP 客户端不走 `eon.tools.proxy`。
- 不提供 CORS 配置；跨域客户端需经同源反向代理。
- 单实例部署，不支持水平扩容。
- 没有账号体系、用户资料、角色、团队协作或会话共享。
- 身份依赖 eon-scan 扫码服务验签；该服务不可达时受保护请求一律拒绝。