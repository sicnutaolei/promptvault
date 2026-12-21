# PromptVault

自托管的 AI 绘画提示词库（单管理员）。首页以图片卡片网格展示全部公开提示词，支持搜索、标签筛选与一键复制；收藏夹仅用于后台内部整理。首页 Slogan 可在后台设置中修改。

技术栈：**Next.js 15 App Router + TypeScript + Tailwind CSS + better-sqlite3 + jose + sharp + zod**，无 ORM、无外部数据库、无对象存储。

## 快速开始

```bash
# 在项目目录（含 docker-compose.yml）执行
docker compose up -d --build

# 首次启动会初始化管理员；初始密码不写日志：
# 未设置 ADMIN_PASSWORD 时，密码写入 /data/.initial-admin-password（0600）
docker compose exec app cat /data/.initial-admin-password
```

打开 <http://localhost:3000>（局域网内用 `http://<宿主机IP>:3000`）。管理入口 `/admin`，首次用户名 `admin`，密码来自上面的文件；也可以在首次启动前通过环境变量 `ADMIN_PASSWORD`（至少 8 位）指定。

> 初始密码文件只保存到管理员修改密码为止（改密接口会自动删除它）；登录后请立刻到 **设置 → 修改密码** 改掉。日志里只会出现 `[INIT] Admin username: ...` 和密码文件路径，不会打印密码或会话密钥。

## 数据与持久化

| 内容 | 容器内路径 | 宿主机路径 |
| --- | --- | --- |
| SQLite 数据库 | `/data/app.db` | `./data/app.db` |
| 原图 | `/data/uploads/original/` | `./data/uploads/original/` |
| 缩略图 | `/data/uploads/thumb/` | `./data/uploads/thumb/` |
| Session 密钥 | `/data/.session-secret` | `./data/.session-secret` |
| 初始密码文件 | `/data/.initial-admin-password` | `./data/.initial-admin-password` |

`./data` 通过 compose 的 bind mount 持久化，`docker compose down` / 重启 / 重建镜像都不会丢数据。删除 `./data` 等于清空站点（下次启动会重新生成管理员密码）。

## 备份与恢复

### 自动备份（默认坚果云 WebDAV）

后台 **设置 → 自动备份** 里填写即可，不需要改 `docker-compose.yml`：

| 字段 | 默认 | 说明 |
| --- | --- | --- |
| WebDAV 地址 | `https://dav.jianguoyun.com/dav/` | 坚果云固定地址 |
| 账号 | — | 坚果云登录邮箱 |
| 应用密码 | — | 坚果云 **账户信息 → 安全选项 → 添加应用密码** 生成，不是登录密码 |
| 远程目录 | `promptvault` | 不存在会自动创建 |
| 保留份数 | 7 | 1–30，按文件名倒序保留最新的 N 份 |
| 每日时刻 / 时区 | 03:30 / `Asia/Shanghai` | 进程内调度器每 5 分钟检查一次 |

勾选「启用每日自动备份」后生效。建议顺序：**测试连接 → 立即备份 → 再启用**。

归档内容：

- `app.db`：用 `db.backup()` 生成的一致性快照（WAL 下安全，不会拿到半截事务）。
- `uploads/original/*.webp`、`uploads/thumb/*.webp`：全部图片。
- `manifest.json`：格式版本、时间、时区、记录数、图片数、`dbSha256`、字节数。
- 不含 `.session-secret`，也不含 `.backup-key`。

行为细节：

- 文件名 `promptvault-YYYYMMDD-HHMMSS.tar.gz`，时间按配置时区。
- 单份上限 300MB，超出直接失败并记错误，不做静默截断。
- 当天失败最多重试 3 次（每次间隔 ≥30 分钟），避免配置写错时反复打远程；状态、文件、体积、耗时、错误都显示在设置页。
- 同一时刻只允许一个备份任务，重复触发返回 409。
- 应用密码用 AES-256-GCM 加密后存进 `site_settings`，密钥单独放在 `DATA_DIR/.backup-key`（0600），不随备份上传。

恢复：

```bash
docker compose down
rm -rf data && mkdir -p data
tar xzf promptvault-20260101-120000.tar.gz -C data
rm -f data/manifest.json
docker compose up -d
```

恢复后 `.session-secret` 与 `.backup-key` 都是新的：需要重新登录，并重新填一次 WebDAV 应用密码（旧密文解不开）。

### 离线备份脚本（可选）

```bash
./scripts/backup.sh          # 生成 backup-YYYYmmdd-HHMMSS.tar.gz（包含数据库与图片）
```

脚本优先在容器内打包（`docker compose exec app tar`），因此不受宿主机上 `data/` 属主为 root 的影响；容器未运行时退回 `docker run` 只读挂载。与 WebDAV 自动备份互不影响。建议先停容器再打包，SQLite 的 WAL 才会完整落盘；本项目开启 WAL，热备可能丢失最后几条写入。

## 维护

后台 **设置 → 维护 → 清理孤儿图片**：扫描 `./data/uploads/original|thumb` 下 1 小时前上传、且没有任何提示词/收藏夹引用的 WebP 并删除，返回清理数量。正在编辑、尚未保存的上传不会被误删。

## SEO 与 PWA

- `/sitemap.xml` 运行时生成，只收录首页与公开提示词；`/robots.txt` 屏蔽 `/admin`、`/api`。
- `/manifest.webmanifest` 提供 PWA 清单：`id`、`standalone`、192/512 图标与主题色。
- `public/sw.js` 是 service worker，生产环境由 `components/PwaRegister.tsx` 自动注册，作用域 `/`；离线时导航回退到 `public/offline.html`。
- 手机 Chrome 安装条件：HTTPS（`localhost` / `127.0.0.1` 例外）、manifest、192/512 图标、带 `fetch` 处理器的 service worker。安装入口在 Chrome 菜单「安装应用 / 添加到主屏幕」，首次不弹提示时刷新一次或直接用菜单。
- 手机真机联调可先 `adb reverse tcp:3000 tcp:3000`，再用手机 Chrome 打开 `http://localhost:3000`；直接访问局域网 `http://192.168.x.x:3000` 不是安全上下文，不会出现安装入口。公网则用 HTTPS 域名或隧道。
- 开发模式不注册 service worker；验证安装请用 `npm run build && npm start` 或容器。
- 修改缓存策略后，提升 `public/sw.js` 顶部的 `VERSION`，旧缓存会在激活时清掉。
- 分享卡片、sitemap、robots 的绝对地址都取自 `SITE_URL`，公网部署时务必改成实际 HTTPS 域名。

## API

- **站内接口**（Web 用，Cookie 会话）：`/api/auth/*`、`/api/admin/*`、`/api/public/*`。
- **客户端接口**（v1，稳定契约）：`GET /api/v1/meta`、`POST /api/v1/auth/token`、`GET /api/v1/prompts`、`GET /api/v1/prompts/{id}`、`GET /api/v1/tags`，以及 v2.0 新增的 `POST /api/v1/prompts`、`PATCH`/`PUT /api/v1/prompts/{id}`、`DELETE /api/v1/prompts/{id}`、`POST`/`DELETE /api/v1/uploads`、`/api/v1/collections*`（列表/详情/创建/更新/删除/提示词关联）；用 `Authorization: Bearer <token>` 或 Cookie 鉴权。
- `getSession()` 同时认 Cookie 与 Bearer，因此 `/api/admin/*` 对原生端也可直接调用。
- 字段、错误码、游标分页与版本策略见 [`API设计.md`](./API设计.md)；v2.0 完整契约、能力位与客户端约定见 [`docs/API_CONTRACT_V2.md`](./docs/API_CONTRACT_V2.md)。
- 服务端集成测试：`npm run test:api`（临时 `DATA_DIR` 启动真实 `next start`，不触碰生产数据）。

## Android 客户端

`android/` 是 Android 16 原生客户端（**2.0.0**，versionCode 5），定位是**可切换服务器的壳子**：不内置服务器地址，添加任意实现了 `/api/v1` 的 PromptVault 站点即可使用，多台服务器可随时切换，登录状态、草稿与最近浏览各自独立。

- 浏览与搜索：下拉刷新、关键词防抖搜索、标签筛选、游标分页、最近浏览；详情全屏看图、复制与分享。
- 创作与移动入口：登录后可新建/编辑/删除提示词（编辑走 `PATCH` 局部更新）；相册多选上传图片（压缩、进度、取消、重试、角色切换、移除补偿）；收藏夹管理；系统分享文本/图片快速创建；`/p/{id}` 深链同源跳转。
- 本地草稿与队列：编辑器草稿、待上传队列按「服务器 + 新建/提示词」自动保存，断网或退出后可恢复，保存/删除成功才清除。
- 安全：Bearer token 用 Android Keystore AES-256-GCM 加密存储并自动迁移旧明文；`http://` 服务器默认拒绝需显式确认，应用层阻断未授权明文请求；release 仅使用环境变量提供的正式签名（缺省输出未签名包，不回退 debug 签名），开启 R8。
- 技术栈：Kotlin 2.1 + Jetpack Compose + Material 3 + Navigation + DataStore + OkHttp + Coil（不引 Room/Retrofit）。
- 测试与发布：69 个 JVM 单测（JUnit + coroutines-test + MockWebServer）；GitHub Actions 自动跑单测、构建 Debug/Release 并校验签名，产物在 Actions 运行页的 Artifacts 里下载。

详见 [`android/README.md`](./android/README.md)、[`docs/TEST_REPORT_V2.md`](./docs/TEST_REPORT_V2.md)、[`docs/RELEASE_BUILD_V2.md`](./docs/RELEASE_BUILD_V2.md)、[`docs/SECURITY_CHECK_V2.md`](./docs/SECURITY_CHECK_V2.md)、[`docs/DATA_MIGRATION_V2.md`](./docs/DATA_MIGRATION_V2.md)；版本变化见 [`CHANGELOG.md`](./CHANGELOG.md)。

## 环境变量

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `DATA_DIR` | `/data` | 数据目录，容器内路径 |
| `SITE_NAME` | `PromptVault` | 站点名 |
| `SITE_URL` | `http://localhost:3000` | 对外地址；用于分享卡片、sitemap、robots 的绝对链接，公网部署时改成实际域名 |
| `PORT` | `3000` | 容器内监听端口 |
| `ADMIN_USERNAME` | `admin` | 首次初始化的管理员用户名 |
| `ADMIN_PASSWORD` | （空） | 首次初始化的管理员密码（至少 8 位）；留空则随机生成并写入 `.initial-admin-password`。仅在 `users` 表为空时生效 |
| `UPLOAD_MAX_MB` | `10` | 单张图片上限（MB） |
| `COOKIE_SECURE` | `false` | HTTPS 反代时设为 `true` |
| `APP_PORT` | `3000` | 宿主机映射端口（compose 用 `APP_PORT=3100` 可避免冲突） |

## HTTPS 反向代理

放在 Nginx / Caddy / Traefik 后面时：

1. 把 `COOKIE_SECURE` 设为 `true`，否则浏览器在 HTTPS 下不会回传 Cookie；
2. 反代需转发 `Host` 与 `X-Forwarded-Proto`，本项目的 Origin 同源校验依赖 `Host`；
3. 放宽请求体上限（≥ `UPLOAD_MAX_MB`），Nginx 默认 1 MB 会直接 413：

```nginx
server {
  listen 443 ssl;
  server_name prompt.example.com;
  client_max_body_size 12m;
  location / {
    proxy_pass http://127.0.0.1:3000;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Real-IP $remote_addr;
  }
}
```

## 本地开发

```bash
npm install
DATA_DIR=./data-dev npm run dev     # http://localhost:3000
npm run build                        # 生产构建（TypeScript 严格检查）
DATA_DIR=./data-dev npm start        # 本地跑生产版本
```

> `output: 'standalone'` 时 `next start` 只用于本地验证，容器里用 `node server.js`。

## 安全模型

- 全站只有一个管理员，无注册入口；所有写接口都校验 httpOnly JWT Cookie（`session`，7 天）或原生端 Bearer。JWT 带密码哈希指纹：修改密码后其他设备的旧会话立即失效，当前会话由改密接口重新签发。
- 写请求带 `Origin` 时必须同源，否则 403（基础 CSRF 防护）。
- 登录失败按 IP 限流：15 分钟窗口内 10 次失败后返回 429。
- `/media/*` 只允许 GET，路径解析后必须落在 `DATA_DIR/uploads` 内，否则 403/404；文件名是随机 UUID。
- 上传仅接受 jpg / png / webp（禁止 SVG），服务端用 sharp 实际解码并校验真实格式与像素上限（5000 万像素），重新编码后写入，原图与缩略图均为 WebP（400px 宽）。
- 已被提示词或收藏夹引用的图片不能通过 `DELETE /api/admin/upload` 直接删除（返回 409）；编辑表单里的删除会延迟到保存时由服务端统一清理，共享引用的文件不会被误删。
- 后台图片区域支持点击聚焦后 Ctrl+V 粘贴、拖拽和文件选择；文本输入框不拦截粘贴。
- 首页与公开接口只展示 `visibility = public` 的提示词；私有提示词仅登录后台可见，与收藏夹无关。

## 常见问题

**端口 3000 被占用？** 先查 `ss -lntp | grep :3000`（或 Windows `netstat -ano | findstr :3000`）。在项目目录建一个 `.env` 写 `APP_PORT=3100` 再 `docker compose up -d` 即可，容器内仍是 3000，不用改代码。

**找不到初始密码？** 只有 `users` 表为空时才会初始化。未设置 `ADMIN_PASSWORD` 时密码在容器的 `/data/.initial-admin-password`（宿主 `./data/.initial-admin-password`，权限 0600），用 `docker compose exec app cat /data/.initial-admin-password` 读取；改密后该文件会被删除，不会再次生成。可以用 `docker compose down && rm -rf data && docker compose up -d` 重置（会清空全部内容）。

**上传 413？** 反代或网关的请求体限制；改 `client_max_body_size`，同时确认 `UPLOAD_MAX_MB`。

**图片 404？** 确认 `./data/uploads/original`、`./data/uploads/thumb` 存在且容器可写（compose 以 root 运行，一般无需额外处理）。

**公开提示词没有出现在首页？** 检查提示词的「可见性」是否为公开；私有提示词只在登录后台后可见。

**构建时 better-sqlite3 报错？** Dockerfile 已安装 `python3 make g++`；若改过 `package.json` 记得同步刷新 `package-lock.json`（`npm install`）。

**构建慢 / apt 超时？** Dockerfile 默认把 Debian 源换成 `mirrors.aliyun.com`。在海外或想换源时用 `docker compose build --build-arg APT_MIRROR=deb.debian.org`（也可换成任意 Debian 镜像域名）。

**Windows + WSL2 下局域网访问不了？** 容器确实监听在 `0.0.0.0:3000`，但 WSL2 的 NAT 只把端口映射到 Windows 的 `127.0.0.1`。两种解法：在 `.wslconfig` 里开启 `networkingMode=mirrored`，或用**管理员** PowerShell 加一条转发：

```powershell
netsh interface portproxy add v4tov4 listenaddress=0.0.0.0 listenport=3000 connectaddress=(wsl hostname -I).Trim() connectport=3000
netsh interface portproxy show v4tov4
```

注意 WSL 的 IP 每次重启会变，需要重新执行；生产环境直接部署在 Linux 主机（如 Debian NAS）上就没有这个问题。另外 WSL 空闲时可能自动关机，`dockerd` 随之退出，容器会在下次访问时被重新拉起，数据不会丢。

## 目录结构

```
app/                 # 页面与 Route Handlers
  api/v1/            # 客户端接口（meta / auth/token / prompts（含 PATCH）/ uploads / collections / tags）
  api/admin|public|auth|health
  admin/(panel)/     # 登录保护的后台页面
  p/[id], media/[...path]
  not-found.tsx        # 自定义 404
  sitemap.ts           # 站点地图（只列公开）
  robots.ts            # 爬虫规则
  manifest.ts          # PWA 清单
components/          # 展示组件与后台 Client Components
lib/
  db.ts              # 建表、管理员初始化、session secret
  auth.ts            # JWT、Cookie、Bearer、Origin、限流
  queries.ts         # 读查询（首页/详情/统计/游标流）
  mutations.ts       # 写操作（收藏夹/提示词/标签/清理）
  settings.ts        # 首页 Slogan 读写
  site.ts            # 站点名与对外 URL（运行时读 SITE_URL）
  media.ts, urls.ts  # 路径安全、媒体 URL
  validators.ts      # zod 入参校验
  uploads.ts         # 共享图片上传校验/落盘服务（后台与 v1 共用）
  backup/            # tar 打包、WebDAV、配置加密、调度
tests/               # 服务端 API 集成测试（npm run test:api）
docs/                # v2.0 契约/迁移/测试/安全/发布文档与基线审计
scripts/backup.sh
android/             # Android 原生客户端（Compose + DataStore + OkHttp + Coil），由 GitHub Actions 测试与构建
.github/workflows/   # android.yml：单测 + Debug/Release 构建 + 可选正式签名校验
Dockerfile / docker-compose.yml / next.config.ts
```

## 不在范围内

不做注册 / 多用户、在线生成、模型 API、审核、评论、点赞、对象存储、CDN、Elasticsearch；不把图片存进数据库。
