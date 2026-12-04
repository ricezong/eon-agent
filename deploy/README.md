# Eon Agent 部署指南（Docker Compose）

Eon 是面向小团队的全网资源检索助手，本仓库提供后端 API；前端为独立模块（`frontend/`），镜像不含前端产物。
部署需要 eon-scan 扫码服务签发身份 token，后端验签后以 sub 作隔离键；本项目不提供账号、角色、团队空间或会话共享。

推荐用 Docker Compose 部署：单个 Spring Boot API 容器，直接发布 `8080`，数据放在命名卷里。

> 公网部署前必须阅读“用户标识接入”。后端验签 eon-scan 签发的身份 token，以验签后的 sub 作隔离键，
> 不信任客户端自报标识。

## 1. 架构

```text
客户端（curl / 自建前端 / 网关）
  │  HTTP（公网经可信网关终止 HTTPS）
  ▼
eon-agent 容器（Spring Boot :8080）
  │
  ▼
eon-agent_eon-data 卷
/app/home/workspace/sessions
/app/home/workspace/memories
```

- `eon-agent` 发布宿主机 `8080`；置于网关后时建议改绑 `127.0.0.1:8080`。
- 后端是单实例设计：SQLite、transcript、turn 缓存、SSE 通道都在本机，不能水平扩容。
- 不依赖外部 MySQL/Redis；备份和磁盘就是全部数据面。
- 不提供 CORS 配置：跨域客户端需经同源反向代理访问。

## 2. 文件说明

| 文件 | 作用 |
|---|---|
| `docker-compose.yml` | 单服务、命名卷、构建上下文 |
| `Dockerfile` | JRE 17 运行，内置 healthcheck |
| `eon-agent-1.0.0.jar` | 可执行 jar，由本机 `mvn package` 生成于 `target/`，部署前上传到本目录 |
| `.env.example` | Compose 环境变量模板，复制成 `.env` |

## 3. 前置条件

- Docker Engine 24+，Docker Compose v2。
- Linux 服务器建议至少 2 vCPU、2 GB 内存；镜像只运行 jar，不在服务器上编译，构建很快。
- 镜像直接复制 `deploy/` 下的 jar，不会自行构建；发布前请在本机跑 `mvn -B test` 与 `mvn -B package`，再把 jar 上传到本目录。
- 打包机需 JDK 17：两个引擎先各自 `mvn install`，再在仓库根执行 `mvn -B package`。
- 磁盘空间要覆盖 transcript、快照、工作区文件和备份；健康接口在可用空间低于 100 MB 时会降级。

## 4. 快速开始

```bash
# 本机：打包（引擎需已 mvn install）
mvn -B package
# 上传产物到服务器的 deploy/
scp target/eon-agent-1.0.0.jar <server>:<path>/eon-agent/deploy/

# 服务器：构建并启动
cd deploy
cp .env.example .env
chmod 600 .env

# 编辑 .env：填入模型、Tavily/百度搜索密钥
docker compose config
docker compose up -d --build

docker compose ps
curl http://127.0.0.1:8080/api/v1/health
```

API 基址为 `http://<服务器IP>:8080/api/v1`。受保护请求需带 `Authorization: Bearer <token>` 头，例如：

```bash
curl -H "Authorization: Bearer <token>" http://127.0.0.1:8080/api/v1/sessions
```

日志用 `docker compose logs -f --tail=200 eon-agent` 查看。

## 5. 公网生产：用户标识接入

用户标识只用于隔离不同用户的会话和数据，不是账号系统。身份 token 由独立服务 eon-scan
在用户扫码关注后签发；后端远程验签后取 `sub`（OpenID 的 HMAC 哈希）作隔离键，不信任客户端自报标识。

推荐链路：

```text
客户端 → 网关（HTTPS） → eon-agent（仅内网） → eon-scan /api/auth/identity/verify（验签）
```

要点：

- 前端先经 eon-scan 完成扫码解锁，`GET /api/auth/identity` 换取 token，之后每个受保护请求带
  `Authorization: Bearer <token>`；token 默认 12h，过期后凭 EON_SESSION cookie 重新换取。
- 后端验签结果按 token 有效期缓存，同一 token 后续请求免远程调用；验签失败或 eon-scan 不可达一律拒绝（fail-closed）。
- `eon-agent` 只绑定内网/本机：把 compose 的端口映射改为 `127.0.0.1:8080:8080`，
  公网只暴露网关的 443，由网关反代到 `127.0.0.1:8080`。
- `eon-agent` 需能访问 eon-scan（默认 `https://scan.kong.gz.cn`，经 `EON_SCAN_BASE_URL` 配置）。
- 给 `/api/v1/health` 留一条不经过认证的路径，否则健康检查会被拦截。
- TLS 终止放在网关；SSE 需关闭代理缓冲（`proxy_buffering off`），不要对 `text/event-stream` 开 gzip。

> 缺失、无效或过期 token 返回 `401 scan_required`，前端据此引导扫码。

## 6. 环境变量

`deploy/.env` 同时被 Compose 用作变量替换和 `eon-agent` 的 `env_file`。

| 变量 | 必填 | 说明 |
|---|---|---|
| `EON_LLM_BASE_URL` | 是 | OpenAI 兼容接口，通常以 `/v1` 结尾 |
| `EON_LLM_API_KEY` | 是 | 模型密钥 |
| `EON_LLM_MODEL` | 是 | 模型名 |
| `EON_TAVILY_API_KEY` | 是 | Tavily 检索密钥（主力通用/国际源） |
| `EON_QIANFAN_API_KEY` | 否 | 百度千帆 AI Search 密钥（中文补充源） |
| `EON_SCAN_BASE_URL` | 否 | eon-scan 验签服务基址，默认 `https://scan.kong.gz.cn` |
| `EON_ADMIN_SUBS` | 否 | 后管管理员 sub 白名单，逗号分隔；为空时 `/api/v1/admin/**` 一律 403 |
| `EON_PROXY_HOST` | 否 | 境外检索/抓取代理主机，空则直连 |
| `EON_PROXY_PORT` | 否 | 代理端口，与 `EON_PROXY_HOST` 配套 |
| `TZ` | 否 | 容器时区，默认 `Asia/Shanghai` |

可选数据路径（三个一起改；指向 `/app/home` 之外时，还需要增加 volume 挂载并保证容器用户可写）：

```dotenv
EON_STORAGE_BASE_DIR=/var/lib/eon-agent/sessions
EON_STORAGE_DB_PATH=/var/lib/eon-agent/sessions/eon.db
EON_STORAGE_MEMORY_DIR=/var/lib/eon-agent/memories
```

密钥只放在 `deploy/.env`，`chmod 600`，不要提交。Compose 文件里不写密钥。

## 7. 数据、备份与恢复

Compose 使用命名卷 `eon-agent_eon-data`，挂到容器的 `/app/home`。默认数据：

```text
/app/home/workspace/sessions/eon.db          SQLite 会话索引
/app/home/workspace/sessions/<id>/transcript.jsonl
/app/home/workspace/sessions/<id>/state.json
/app/home/workspace/sessions/<id>/download/
/app/home/workspace/sessions/<id>/upload/
/app/home/workspace/sessions/<id>/tool_results/
/app/home/workspace/memories/<sub>/
```

查看卷名：

```bash
docker volume ls | grep eon
```

### 备份（建议停后端保证一致）

```bash
cd deploy
docker compose stop eon-agent
mkdir -p backups
docker run --rm \
  -v eon-agent_eon-data:/data \
  -v "$PWD/backups:/backup" \
  alpine sh -c 'tar czf /backup/eon-data-$(date +%Y%m%d-%H%M%S).tgz -C /data .'
docker compose start eon-agent
```

同时把 `deploy/.env` 备份到安全位置（不要放进仓库）。

### 恢复（会覆盖现有数据）

```bash
cd deploy
docker compose down
docker run --rm \
  -v eon-agent_eon-data:/data \
  -v "$PWD/backups:/backup" \
  alpine sh -c 'rm -rf /data/* && tar xzf /backup/<备份文件>.tgz -C /data'
docker compose up -d
```

恢复前先另做一份当前备份；确认卷名与 `docker volume ls` 一致。

### 数据边界

- 单实例；不要让两个 `eon-agent` 同时挂同一个数据目录。
- SQLite 缺表即建，不做 schema 版本管理；旧数据目录结构不兼容时请更换 `eon.storage.db_path` 或清空后再启动。
- 工作区双根：`download/` 产出区（agent 读写）、`upload/` 用户输入区（agent 只读，宿主摄入写入）；路径带显式根前缀；`tool_results/` 由系统引用读取。
- 备份应覆盖 `home` 整个目录，而不是只备份 `eon.db`。

## 8. 日常运维

```bash
cd deploy

docker compose ps
docker compose logs -f --tail=200 eon-agent
docker compose exec eon-agent ls /app/home/workspace/sessions

curl http://127.0.0.1:8080/api/v1/health
```

- 健康接口公开，返回 `UP` / `DEGRADED`、DB 与磁盘状态。
- 默认并发限制：全局 8 个 turn；超限返回 429，属于预期行为。
- Docker 日志已限制为单文件 20 MB、保留 5 个，避免长期增长。

## 9. 更新与回滚

```bash
cd deploy

# 建议先备份数据
docker compose build --pull
docker compose up -d
docker compose ps
curl http://127.0.0.1:8080/api/v1/health
```

- 后端重建会有短暂不可用；当前是单实例设计，不做零停机滚动。
- 升级前先打镜像标签，失败时可回退：

```bash
docker tag eon-agent:1.0.0 eon-agent:previous
```

回滚时把 Compose 的 `image` 指回 `:previous`（或重新检出上一个提交构建），并确认数据格式兼容。
涉及 schema 变更时，必须先备份并阅读变更说明。

## 10. 故障排查

| 现象 | 排查 |
|---|---|
| `401 scan_required` | 请求未带 Bearer token，或 token 无效/过期；检查前端是否完成扫码并携带 token，以及 eon-scan 是否可达 |
| SSE 没有逐字输出，结束后一次性出现 | 检查反向代理 `proxy_buffering off`、是否经过会缓冲的 CDN/网关、是否对 `text/event-stream` 开了 gzip |
| 另一标签页打开同会话后本页停更 | 单流约束：新订阅替换旧订阅；多标签同会话会互踢，属已知边界 |
| `429 too_many_requests` / `session_busy` | 并发限制或同一会话已有 turn；等当前 turn 结束 |
| 文件 404 | 路径未带 `download/`/`upload/` 前缀、不在当前会话双根下，或文件已被删除；跨用户访问统一 404 |
| 容器写入失败 | 命名卷权限异常；检查 `docker compose exec eon-agent id` 和 `/app/home` 属主 |
| 构建报 `COPY ... no such file` | `deploy/` 下没有 jar；本机 `mvn -B package` 后上传到该目录 |
| 启动报类缺失或版本不符 | jar 与 `Dockerfile` 的 `JAR_FILE` 不一致；确认文件名或传 `--build-arg` |
| 启动或查询报缺表/缺列 | 数据目录来自旧结构；备份后清空或更换 `eon.storage.db_path` |

## 11. 生产检查清单

- [ ] `deploy/.env` 权限 600，密钥未被提交，`.env` 已单独备份。
- [ ] 公网只暴露网关/443，`eon-agent` 绑定 `127.0.0.1:8080`，不直接公网可达。
- [ ] 前端经 eon-scan 扫码换取 token 并携带 Bearer 头；`eon-agent` 可达验签服务；`/api/v1/health` 免认证。
- [ ] `docker compose config` 通过；`curl` 健康接口为 `UP`。
- [ ] 经网关实测 SSE（逐字输出、心跳、断线重连）。
- [ ] 数据卷备份/恢复演练过；确认卷名和备份路径。
- [ ] 单实例约束已确认，没有多个 API 同时挂载同一个数据目录。
- [ ] 磁盘空间、日志轮转、时区/NTP 已检查。

## 相关文档

- [项目 README](../README.md)