# API 设计 · PromptVault

> 版本：v1（2026-12-10）；v2.0 扩展（2026-12-21，见 [`docs/API_CONTRACT_V2.md`](./docs/API_CONTRACT_V2.md)）
> 目的：把站内 Web 用接口与对外稳定契约分开，让未来的原生多端 App（iOS / Android / 桌面）只依赖 `/api/v1/*`，不必跟着页面重构。
> v2.0 新增的 `PATCH /api/v1/prompts/{id}`、`/api/v1/uploads`、`/api/v1/collections*`、图片 `filePath/thumbPath` 与 `meta.features` 新能力位以 `docs/API_CONTRACT_V2.md` 为准。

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
- 失败：站内 `{ "error": "中文提示" }`；v1 为 `{ "ok": false, "code": "ERROR_CODE", "error": "中文提示" }`；v1 写接口的校验失败额外带 `fields`（`zod.flatten().fieldErrors`）。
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

### 写接口通用规则

| 项 | 约定 |
| --- | --- |
| 鉴权 | 必须登录。Web 带 `session` Cookie，原生端带 `Authorization: Bearer <token>`，统一由 `getSession()` 识别；未登录 401 `UNAUTHORIZED` |
| 同源校验 | 请求带 `Origin` 时必须与 Host 同源，否则 403 `FORBIDDEN`；原生 HTTP 客户端不带 `Origin`，直接通过 |
| 请求体字段 | **snake_case，与 `lib/validators.ts` 的 zod schema、SQL 列名三者完全一致** |
| 响应字段 | camelCase，与 `GET /api/v1/prompts/{id}` 的 `prompt` 对象同构，客户端可直接覆盖本地状态 |
| 校验 | 先 `promptSchema.safeParse`，失败返回 400 `VALIDATION_ERROR` + `fields`；不向客户端暴露任何 SQL 错误 |
| 事务 | 主表、标签、图片、FTS 索引在同一 `db.transaction()` 内完成（`lib/mutations.ts`） |
| 缓存 | 写响应一律 `Cache-Control: no-store`；写成功后服务端主动 `invalidatePublicCache()` |

### POST /api/v1/prompts

`app/api/v1/prompts/route.ts` · 新建提示词 · 成功 201。

请求体（zod `promptSchema`）：

| 字段 | 类型 | 必填 | 约束 | 落库位置 |
| --- | --- | --- | --- | --- |
| `title` | string | 是 | trim 后 1–200 字 | `prompts.title` |
| `type` | `text2img` / `img2img` | 否 | 默认 `text2img` | `prompts.type` |
| `positive_prompt` | string | 是 | 1–20000 字，不做 trim | `prompts.positive_prompt` |
| `negative_prompt` | string \| null | 否 | ≤20000 | `prompts.negative_prompt` |
| `model` | string \| null | 否 | ≤200 | `prompts.model` |
| `sampler` | string \| null | 否 | ≤200 | `prompts.sampler` |
| `steps` | int \| null | 否 | 1–1000 | `prompts.steps` |
| `cfg_scale` | number \| null | 否 | 0–100 | `prompts.cfg_scale` |
| `seed` | string \| null | 否 | ≤100（SQL 里是 TEXT） | `prompts.seed` |
| `width` | int \| null | 否 | 1–20000 | `prompts.width` |
| `height` | int \| null | 否 | 1–20000 | `prompts.height` |
| `lora` | string \| null | 否 | ≤1000 | `prompts.lora` |
| `source_url` | string \| null | 否 | ≤1000 | `prompts.source_url` |
| `notes` | string \| null | 否 | ≤8000 | `prompts.notes` |
| `visibility` | `public` / `private` | 否 | 默认 `public` | `prompts.visibility` |
| `tags` | string[] | 否 | 每项 1–60 字，≤50 个 | `tags.name` + `prompt_tags` |
| `images` | object[] | 否 | ≤20 个，见下 | `prompt_images` |

`images[]` 每项：

| 字段 | 类型 | 必填 | 约束 |
| --- | --- | --- | --- |
| `role` | `example` / `reference` / `generated` | 是 | — |
| `filePath` | string | 是 | 必须匹配 `^(original\|thumb)/[A-Za-z0-9._-]+$` |
| `thumbPath` | string | 是 | 同上 |

图片文件必须先落到 `data/uploads/`（当前用 `POST /api/admin/upload`，v1 上传接口在规划中）；v1 写接口只引用既有文件，不接受裸二进制。

```bash
curl -X POST https://promptvault.example.com/api/v1/prompts \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer eyJhbGciOiJIUzI1NiIs...' \
  -d '{
    "title": "镭射玻璃质感海报",
    "type": "text2img",
    "positive_prompt": "flat vector poster, holographic glass, mint background",
    "negative_prompt": "blurry, text, watermark",
    "width": 1200,
    "height": 1600,
    "visibility": "public",
    "tags": ["海报", "镭射"]
  }'
```

Web 端调试可把 `Authorization` 换成 `-H 'Cookie: session=<jwt>'`。

成功 201：

```json
{
  "ok": true,
  "prompt": {
    "id": 42,
    "title": "镭射玻璃质感海报",
    "type": "text2img",
    "positivePrompt": "flat vector poster, holographic glass, mint background",
    "negativePrompt": "blurry, text, watermark",
    "model": null, "sampler": null, "steps": null, "cfgScale": null,
    "seed": null, "width": 1200, "height": 1600, "lora": null,
    "sourceUrl": null, "notes": null,
    "visibility": "public",
    "tags": ["海报", "镭射"],
    "createdAt": "2026-12-11T02:10:00.000Z",
    "updatedAt": "2026-12-11T02:10:00.000Z",
    "images": []
  }
}
```

错误 400（zod 校验失败）：

```json
{
  "ok": false,
  "code": "VALIDATION_ERROR",
  "error": "标题必填",
  "fields": { "title": ["标题必填"] }
}
```

错误 401（未登录，或 Bearer 过期）：

```json
{ "ok": false, "code": "UNAUTHORIZED", "error": "未登录或 token 已失效" }
```

### PUT /api/v1/prompts/{id}

`app/api/v1/prompts/[id]/route.ts` · 全量更新 · 成功 200。

请求体与 `POST` 完全同一套 `promptSchema`，成功响应与 `GET /api/v1/prompts/{id}` 同构。

全量语义（与 `PATCH` 的局部语义不同，客户端需先 GET 再合并）：

| 情况 | 行为 |
| --- | --- |
| 未给 `title` / `positive_prompt` | 400，这两项必填 |
| 未给其余可选字段 | 写成 `NULL`；`visibility` 未给则回到 `public` |
| 未给 `type` | 保留原值（SQL 列有 CHECK 约束，不允许空） |
| 未给 `images` | **保留现有图片**，避免误删文件 |
| 显式传 `images: []` | 清空图片，并按既有生命周期删除对应文件 |
| 未给 `tags` | 清空标签关联 |

```bash
curl -X PUT https://promptvault.example.com/api/v1/prompts/42 \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <token>' \
  -d '{ "title": "镭射玻璃质感海报 v2", "positive_prompt": "same prompt, higher contrast", "visibility": "private" }'
```

错误 404（id 非法或不存在）：

```json
{ "ok": false, "code": "NOT_FOUND", "error": "提示词不存在" }
```

### DELETE /api/v1/prompts/{id}

`app/api/v1/prompts/[id]/route.ts` · 删除 · 成功 200。

```bash
curl -X DELETE https://promptvault.example.com/api/v1/prompts/42 \
  -H 'Authorization: Bearer <token>'
```

```json
{ "ok": true, "deletedId": 42 }
```

图片清理沿用 `lib/mutations.deletePrompt()` 的既有生命周期，不在 API 层另写删除逻辑：

1. 事务内删除 `prompts` 行，`ON DELETE CASCADE` 连带清 `prompt_images`、`prompt_tags`、`collection_prompts`、FTS `prompt_search`；
2. 事务后逐个 `unlinkUpload(file_path)` / `unlinkUpload(thumb_path)`；
3. 最后 `invalidatePublicCache()`。

上传文件名是随机 UUID 且一条记录独占，所以这里不做跨记录引用计数；万一有残留，`POST /api/admin/maintenance/purge-uploads`（只删 1 小时前、无引用的 WebP）兜底。

错误 401 / 404 同上。

> 本节不含 `POST /api/v1/prompts/{id}/favorite`：库里没有用户级 favorite 表，「收藏夹」是管理员侧的分组（`collections` / `collection_prompts`），前台也没有展示收藏状态，因此不存在该写入能力，不补空接口。

## 6. 给原生端的接入建议

1. 启动 → `GET /api/v1/meta` 取站点名、能力位、分页与上传上限。
2. 未登录 → 登录页 → `POST /api/v1/auth/token` → token 存 Keychain / Keystore，记录 `expires_at`。
3. 列表 → `GET /api/v1/prompts?limit=24`；下拉刷新清空游标，上拉用 `nextCursor`。
4. 详情 → `GET /api/v1/prompts/{id}`，图片直接用返回的绝对 URL（已按 `SITE_URL` 拼好）。
5. 401 → 清 token 回登录页；429 → 展示「稍后再试」，不要自动重试轰炸。
6. 写操作走 v1：编辑优先 `PATCH /api/v1/prompts/{id}`（只提交出现的字段，避免覆盖未编辑参数）；新建用 `POST /api/v1/prompts`，删除用 `DELETE /api/v1/prompts/{id}`；图片先 `POST /api/v1/uploads` 再在 `images[]` 引用，移除未保存的上传用 `DELETE /api/v1/uploads`。`/api/admin/*` 仍可用，但那是站内接口，不承诺兼容。v2.0 细节见 `docs/API_CONTRACT_V2.md`。

## 7. 版本与兼容策略

- 只增不改：新增字段、新增可选参数、新增端点都在 v1 内完成，客户端忽略未知字段。
- 破坏性变更（改字段含义、删字段、改鉴权方式）升 v2，v1 至少保留一个大版本周期。
- 能力用 `meta.features` 表达，而不是靠版本号猜。
- 站内接口不受此约束。

## 8. 待补（下一版规划）

| 端点 | 说明 |
| --- | --- |
| `POST /api/v1/auth/refresh` | 短期 access + 长期 refresh，替代 7 天单 token |
| `ETag` / `If-None-Match` | 列表与详情条件请求，降低流量 |

已补（2026-12-21，v2.0）：`POST /api/v1/uploads`、`DELETE /api/v1/uploads`、`PATCH /api/v1/prompts/{id}`、收藏夹全套 `/api/v1/collections*`（列表/详情/创建/更新/删除/提示词关联）；详见 `docs/API_CONTRACT_V2.md`。
已补（更早）：`POST /api/v1/prompts`、`PUT/DELETE /api/v1/prompts/{id}`（见第 5 节）。

不补：`POST /api/v1/prompts/{id}/favorite`。库里没有用户级 favorite 表，前台也不展示收藏状态；「收藏夹」是管理员侧分组，等 2.x 若引入点赞/收藏再开。

## 9. 变更记录

- 2026-12-10：初版。新增 `/api/v1/meta`、`/auth/token`、`/prompts`、`/prompts/{id}`、`/tags`；`getSession()` 支持 Bearer；新增备份管理三接口；统一 `apiError(code, message, status)`。
- 2026-12-11：补 v1 写接口。新增 `POST /api/v1/prompts`、`PUT /api/v1/prompts/{id}`、`DELETE /api/v1/prompts/{id}`，复用 `promptSchema` 与 `lib/mutations.ts`（事务 + 参数化 SQL + `invalidatePublicCache`），鉴权沿用 `getSession()`（Cookie / Bearer 二选一）+ `isSameOrigin()`，400 增加 `fields` 字段级错误。新增 `app/api/v1/_lib/v1.ts` 统一资源映射与错误响应；`GET /api/v1/prompts/{id}` 改用同一映射，避免写读两侧字段漂移。图片清理仍由 `deletePrompt` 负责，未在 API 层重复实现。
- 2026-12-21：v2.0 跨端扩展。新增 `PATCH /api/v1/prompts/{id}`（局部更新，`images` 省略保留/`[]` 清空/列表替换）；新增 `POST/DELETE /api/v1/uploads`（共享 `lib/uploads.ts`，真实格式与 5000 万像素校验、被引用 409）；新增 `/api/v1/collections*` 7 个路由（全部需登录，封面成对校验）；详情图片增加 `filePath/thumbPath`；`meta.features` 增加 `promptPatch/imagePaths/v1Uploads/v1Collections` 与真实 `uploadMaxMb`。完整契约见 `docs/API_CONTRACT_V2.md`，集成测试 `tests/api.test.mjs` 8/8 通过。
