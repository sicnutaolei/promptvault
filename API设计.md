# API 设计 · PromptVault

> 版本：v1（2026-12-10）
> 目的：把站内 Web 用接口与对外稳定契约分开，让未来的原生多端 App（iOS / Android / 桌面）只依赖 `/api/v1/*`，不必跟着页面重构。

## 1. 分层

| 层 | 前缀 | 使用者 | 鉴权 | 兼容承诺 |
| --- | --- | --- | --- | --- |
| 站内接口 | `/api/auth`、`/api/admin`、`/api/public` | 本站 Web | Cookie 会话 + 同源校验 | 无，随 Web 一起改 |
| 客户端接口 | `/api/v1` | 原生 App、脚本、第三方 | Bearer JWT（也接受 Cookie） | 有，见第 7 节 |
| 运维接口 | `/api/health` | 容器健康检查、监控 | 无 | 有 |

站内接口不做版本化，避免为兼容旧客户端束手束脚；v1 是唯一对外承诺面。新增能力先落站内，稳定后再抽 v1。

## 2. 通用约定

- 请求体：`application/json`；上传为 `multipart/form-data`。
- 成功：一律带 `"ok": true`；列表为 `{ ok, items, nextCursor }`，单条为 `{ ok, prompt }` 这类带命名空间的形态。
- 失败：站内 `{ "error": "中文提示" }`；v1 为 `{ "ok": false, "code": "ERROR_CODE", "error": "中文提示" }`。
- 时间统一 ISO 8601 UTC 字符串（`2026-12-10T02:58:38.030Z`），客户端自行转本地时区。
- v1 分页一律游标，游标是 base64url 不透明串，客户端不得解析或拼接。
- 写接口带同源校验：请求里**有** `Origin` 时必须与 Host 同源；原生 HTTP 客户端通常不带 `Origin`，因此直接通过。用 WebView 包壳且页面不同源时会被 403，需要走原生网络层而不是页面 fetch。

### 错误码

| HTTP | code | 含义 |
| --- | --- | --- |
| 400 | `VALIDATION_ERROR` | 参数缺失或格式不对（含非法游标） |
| 401 | `UNAUTHORIZED` | 未登录 / token 失效 / 账号密码错 |
| 403 | `FORBIDDEN` | 已登录但非管理员，或跨源写请求 |
| 404 | `NOT_FOUND` | 资源不存在；私有项对未授权者同样返回 404 |
| 405 | `METHOD_NOT_ALLOWED` | 方法不支持 |
| 409 | `CONFLICT` | 并发冲突（如备份正在运行） |
| 413 | `PAYLOAD_TOO_LARGE` | 超出上传或归档上限 |
| 429 | `RATE_LIMITED` | 触发限流（登录 15 分钟 10 次），带 `Retry-After` |
| 500 | `INTERNAL_ERROR` | 服务端异常 |
| 502 | `UPSTREAM_ERROR` | 外部依赖失败（WebDAV 等） |

## 3. 鉴权

**Cookie（Web）**：`POST /api/auth/login` 成功后下发 httpOnly、SameSite=Lax、7 天的 `session` JWT；`COOKIE_SECURE=true` 时加 Secure。

**Bearer（客户端）**：

```http
POST /api/v1/auth/token
Content-Type: application/json

{ "username": "admin", "password": "……" }
```

```json
{
  "ok": true,
  "token": "eyJhbGciOiJIUzI1NiIs...",
  "token_type": "Bearer",
  "expires_in": 604800,
  "expires_at": "2026-12-17T02:58:38.030Z",
  "user": { "id": 1, "username": "admin" }
}
```

之后所有请求带 `Authorization: Bearer <token>`。服务端 `getSession()` 同时接受 Cookie 与 Bearer，因此**全部 `/api/admin/*` 接口原生端可直接调用**，无需另写一套写接口。

已知边界：改密不吊销已签发 token（7 天内仍有效）；登录限流是单进程内存态，多副本不共享。

## 4. 站内接口

### 认证

| 方法与路径 | 作用 |
| --- | --- |
| `POST /api/auth/login` | 校验 bcrypt，下发 session Cookie；失败按 IP 限流 |
| `POST /api/auth/logout` | 清 Cookie |
| `GET /api/auth/me` | 当前用户，未登录 401 |
| `POST /api/auth/change-password` | 校验旧密码后更新 hash |

### 后台

| 方法与路径 | 作用 |
| --- | --- |
| `GET/POST /api/admin/prompts` | 分页列表（20/页）/ 新建 |
| `GET/PATCH/DELETE /api/admin/prompts/:id` | 详情 / 局部更新 / 删除并清图片 |
| `GET/POST /api/admin/collections` | 收藏夹列表（带条数）/ 新建 |
| `GET/PATCH/DELETE /api/admin/collections/:id` | 详情（含 promptIds）/ 更新 / 删除 |
| `PUT /api/admin/collections/:id/prompts` | 整体重设关联，事务内先删后插 |
| `PUT /api/admin/collections/reorder` | 一次性提交全部 id，事务重排 `sort_order` |
| `GET /api/admin/tags` | 全部标签及计数 |
| `GET/PATCH /api/admin/settings` | 首页 Slogan 读写 |
| `POST /api/admin/maintenance/purge-uploads` | 清理 1 小时前、无引用的 WebP |
| `POST /api/admin/upload` | multipart 上传，sharp 转 WebP + 400px 缩略图 |
| `DELETE /api/admin/upload` | 删指定图片文件（限 uploads 内） |
| `GET/PATCH /api/admin/backup` | 读备份设置与状态 / 保存设置（密码留空表示不改） |
| `POST /api/admin/backup/test` | 测试 WebDAV 连接，返回 root/dir/write 三项 |
| `POST /api/admin/backup/run` | 立即备份；并发返回 409，WebDAV 失败返回 502 |

### 公开

| 方法与路径 | 作用 |
| --- | --- |
| `GET /api/public/search` | 公开分页搜索（轻量 tile 字段） |
| `GET /api/public/prompts/:id` | 公开项，或已登录时可见的私有项 |
| `GET /api/health` | `SELECT 1` |

## 5. v1 接口

### GET /api/v1/meta

能力发现入口，客户端启动时先调它，决定 UI 分支。`Cache-Control: public, max-age=60`。

```json
{
  "ok": true,
  "api": { "version": 1, "minClient": 1 },
  "site": { "name": "PromptVault", "url": "https://promptvault.495217.xyz" },
  "auth": { "modes": ["cookie", "bearer"], "tokenTtlSeconds": 604800 },
  "features": {
    "search": true, "fts": true, "tags": true,
    "upload": true, "admin": true, "backup": true,
    "collections": true, "sitemap": true
  },
  "limits": { "pageSize": 24, "maxPageSize": 60, "uploadMaxMb": 10 },
  "generatedAt": "2026-12-10T03:00:00.000Z"
}
```

`features` 是布尔能力位：客户端只看这里决定显示哪些入口，不要靠版本号猜。

### GET /api/v1/prompts

查询参数：

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `limit` | 24 | 1–60，超出自动夹紧 |
| `cursor` | — | 上一页返回的 `nextCursor` |
| `q` | — | 关键词，复用同一套 FTS5 / LIKE 回退 |
| `tag` | — | 标签精确匹配 |

```json
{
  "ok": true,
  "items": [
    { "id": 12, "title": "镭射玻璃质感海报", "tags": ["海报", "镭射"], "thumbUrl": "https://…/media/thumb/xx.webp", "updatedAt": "2026-12-09T13:20:11.000Z" }
  ],
  "nextCursor": "MjAyNi0xMi0wOVQxMzoyMDoxMS4wMDBafDEy"
}
```

游标基于 `updated_at DESC, id DESC`。**语义提示**：翻页期间若有条目被编辑，它会前移到第一页，后续页可能重复出现同一条，客户端按 `id` 去重即可（比 OFFSET 漂移更可控）。`nextCursor` 为 `null` 表示到底；非法游标返回 `VALIDATION_ERROR`，客户端应清空本地游标重新拉取。

### GET /api/v1/prompts/{id}

```json
{
  "ok": true,
  "prompt": {
    "id": 12,
    "title": "镭射玻璃质感海报",
    "type": "text2img",
    "positivePrompt": "flat vector poster, holographic …",
    "negativePrompt": "blurry, text",
    "model": null, "sampler": null, "steps": null, "cfgScale": null,
    "seed": null, "width": null, "height": null, "lora": null,
    "sourceUrl": "https://…",
    "notes": null,
    "visibility": "public",
    "tags": ["海报", "镭射"],
    "createdAt": "2026-12-01T02:00:00.000Z",
    "updatedAt": "2026-12-09T13:20:11.000Z",
    "images": [
      { "id": 30, "role": "example", "url": "https://…/media/original/xx.webp", "thumbUrl": "https://…/media/thumb/xx.webp", "sortOrder": 0 }
    ]
  }
}
```

私有项对未授权请求返回 404（不暴露存在性）；公开项 `Cache-Control: public, max-age=30`，私有项 `no-store`。

### GET /api/v1/tags

```json
{ "ok": true, "items": [ { "name": "海报", "count": 6 }, { "name": "镭射", "count": 3 } ] }
```

只统计公开提示词；计数为 0 的标签不返回。`Cache-Control: public, max-age=60`。

## 6. 给原生端的接入建议

1. 启动 → `GET /api/v1/meta` 取站点名、能力位、分页与上传上限。
2. 未登录 → 登录页 → `POST /api/v1/auth/token` → token 存 Keychain / Keystore，记录 `expires_at`。
3. 列表 → `GET /api/v1/prompts?limit=24`；下拉刷新清空游标，上拉用 `nextCursor`。
4. 详情 → `GET /api/v1/prompts/{id}`，图片直接用返回的绝对 URL（已按 `SITE_URL` 拼好）。
5. 401 → 清 token 回登录页；429 → 展示「稍后再试」，不要自动重试轰炸。
6. 写操作（v1 尚未开放）可临时调 `/api/admin/*`，请求头带 Bearer 即可。

## 7. 版本与兼容策略

- 只增不改：新增字段、新增可选参数、新增端点都在 v1 内完成，客户端忽略未知字段。
- 破坏性变更（改字段含义、删字段、改鉴权方式）升 v2，v1 至少保留一个大版本周期。
- 能力用 `meta.features` 表达，而不是靠版本号猜。
- 站内接口不受此约束。

## 8. 待补（下一版规划）

| 端点 | 说明 |
| --- | --- |
| `POST/PATCH/DELETE /api/v1/prompts` | 原生端增删改，复用 `lib/mutations.ts` |
| `POST /api/v1/uploads` | 直接上传（multipart），返回 `filePath/thumbPath` |
| `POST /api/v1/auth/refresh` | 短期 access + 长期 refresh，替代 7 天单 token |
| `GET /api/v1/collections` | 收藏夹分组，原生端做「文件夹」视图 |
| `ETag` / `If-None-Match` | 列表与详情条件请求，降低流量 |

## 9. 变更记录

- 2026-12-10：初版。新增 `/api/v1/meta`、`/auth/token`、`/prompts`、`/prompts/{id}`、`/tags`；`getSession()` 支持 Bearer；新增备份管理三接口；统一 `apiError(code, message, status)`。
