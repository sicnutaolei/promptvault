# PromptVault 客户端 API 契约 v2.0（`/api/v1`）

> 适用版本：服务端 `main`（PromptVault Web）、Android 客户端 2.0.0（versionCode 5）。
> 基线契约见 [`../API设计.md`](../API设计.md)；本文只记录 v1 的**最终实现契约**与 v2.0 新增能力，实际行为以 `app/api/v1/**` 与 `tests/api.test.mjs` 为准。

## 1. 通用约定

| 项 | 规则 |
| --- | --- |
| 基础路径 | `/api/v1`，响应均为 JSON |
| 成功响应 | HTTP 2xx，`{ "ok": true, ... }` |
| 失败响应 | `{ "ok": false, "code": "...", "error": "中文提示" }`；校验类错误部分接口附带 `fields: { 字段: [消息...] }` |
| 字段命名 | 请求体与响应字段均为 camelCase（收藏夹创建/更新请求沿用 `is_public` 等既有字段名，见各接口） |
| 鉴权 | `Authorization: Bearer <token>`（原生端）或 httpOnly Cookie `session`（Web）；`getSession()` 同时接受两者 |
| 写请求来源校验 | 请求带 `Origin` 时必须与站点同源，否则 `403 FORBIDDEN`；原生客户端不发 `Origin`，不触发该检查 |
| 限流 | 登录失败按 IP 15 分钟 10 次，超限 `429 RATE_LIMITED` + `Retry-After`（秒） |
| CORS | 不配置 `Access-Control-Allow-Origin`；原生客户端不依赖 CORS，浏览器跨站调用被同源策略与 Origin 校验双重限制 |
| 缓存 | 写接口与需登录资源 `Cache-Control: no-store`；公开列表/详情允许短缓存（公开详情 `public, max-age=30`，meta `max-age=60`） |

### 错误码

| code | 典型 HTTP | 说明 |
| --- | --- | --- |
| `VALIDATION_ERROR` | 400 | 入参校验失败，`fields` 给出字段级错误（prompt 写入、收藏夹创建/更新、上传字段） |
| `UNAUTHORIZED` | 401 | 未登录、token 无效/过期、密码哈希指纹变化（改密后旧 token 失效） |
| `FORBIDDEN` | 403 | `Origin` 与站点不同源 |
| `NOT_FOUND` | 404 | 资源不存在；匿名访问私有提示词同样返回 404，不泄露存在性 |
| `CONFLICT` | 409 | 被引用的上传文件不允许删除 |
| `PAYLOAD_TOO_LARGE` | 413 | 上传文件超过 `UPLOAD_MAX_MB` 或像素超过 5000 万 |
| `RATE_LIMITED` | 429 | 登录失败次数过多，带 `Retry-After` 头 |
| `SERVER_ERROR` / 其他 | ≥500 | 服务端异常；客户端不因此清除登录态 |

客户端侧错误码（非服务端返回）：`CLEARTEXT_BLOCKED`（未授权 HTTP 在发请求前被本地策略拦截）、`INCOMPATIBLE`（`/api/v1/meta` 缺 `api.version` 或 404/405/非 JSON）、`BAD_RESPONSE`（响应不是合法 JSON 对象/缺必需字段）、`NETWORK` / `TIMEOUT` / `DNS_ERROR` / `CONNECT_FAILED` / `TLS_ERROR`、`BAD_URL`。

## 2. 能力协商：`GET /api/v1/meta`

无鉴权。客户端添加服务器、连接测试时只读取此接口，只接受能解析出 `api.version` 的站点。

```json
{
  "ok": true,
  "api": { "version": 1, "minClient": 1 },
  "site": { "name": "PromptVault", "url": "https://prompt.example.com" },
  "auth": { "modes": ["cookie", "bearer"], "tokenTtlSeconds": 604800 },
  "features": {
    "search": true, "fts": true, "tags": true, "upload": true, "admin": true,
    "backup": true, "collections": true, "sitemap": true,
    "promptPatch": true, "imagePaths": true, "v1Uploads": true, "v1Collections": true
  },
  "limits": { "pageSize": 24, "maxPageSize": 60, "uploadMaxMb": 10 },
  "generatedAt": "2026-01-01T00:00:00.000Z"
}
```

v2.0 新增能力位（只有值为 `true` 时客户端才展示对应入口）：

| 能力位 | 含义 | Android 2.0 用法 |
| --- | --- | --- |
| `promptPatch` | 支持 `PATCH /api/v1/prompts/{id}` 局部更新 | 编辑保存走 PATCH；为 false 时不展示编辑入口 |
| `imagePaths` | 详情/写响应中图片带 `filePath`/`thumbPath` | 编辑已有图片引用、上传后回传引用 |
| `v1Uploads` | `POST/DELETE /api/v1/uploads` 可用 | 编辑器图片上传/删除补偿 |
| `v1Collections` | `/api/v1/collections*` 可用 | 收藏夹页面、详情加入收藏夹 |

`limits.uploadMaxMb` 随 `UPLOAD_MAX_MB` 环境变量变化，默认 10；Android 上传前据此限制原图大小并在连接测试中展示。

## 3. 认证：`POST /api/v1/auth/token`

无鉴权（校验用户名密码）。请求 `{ "username", "password", "deviceName?" }`，成功：

```json
{
  "ok": true, "token": "<JWT>", "token_type": "Bearer",
  "expires_in": 604800, "expires_at": "2026-01-08T00:00:00.000Z",
  "user": { "id": 1, "username": "admin" }
}
```

- JWT HS256，有效期 7 天，载荷含管理员密码哈希指纹：改密后其他设备旧 token 立即失效。
- 失败：`400 VALIDATION_ERROR`、`401 UNAUTHORIZED`、`403 FORBIDDEN`（Origin）、`429 RATE_LIMITED`。
- 客户端约定：**只要本地存有 token 就在请求里发送**，不按本地时钟提前降级为匿名；以服务端 401 为准。收到 401 时仅当"本次请求用的 token 仍等于当前保存的 token"才原子清空该服务器的登录态（并发 401 只生效一次），并提示重新登录；网络错误/5xx 不清登录态。

## 4. 提示词

### 4.1 `GET /api/v1/prompts`（公开列表）

查询参数：`limit`（1–60，默认 24）、`cursor`、`q`、`tag`。只返回公开且已发布的提示词，游标分页（不透明字符串）。

```json
{ "ok": true, "items": [ { "id": 1, "title": "…", "tags": ["猫"], "thumbUrl": "/media/thumb/xxx.webp", "updatedAt": "…" } ], "nextCursor": "…" }
```

### 4.2 `GET /api/v1/prompts/{id}`（详情）

匿名仅可读公开项；私有项需登录，否则 404。v2.0 起 `images[]` 增加 `filePath`、`thumbPath`（相对上传目录路径，如 `original/<uuid>.webp`、`thumb/<uuid>.webp`），与已公开的 `/media/` URL 等价，不含宿主机绝对路径。

```json
{
  "ok": true,
  "prompt": {
    "id": 5, "title": "…", "type": "text2img",
    "positivePrompt": "…", "negativePrompt": "…",
    "model": "sd-xl", "sampler": "euler", "steps": 28, "cfgScale": 7.5, "seed": "42",
    "width": 1024, "height": 1024, "lora": null, "sourceUrl": null, "notes": null,
    "visibility": "public", "tags": ["猫"], "createdAt": "…", "updatedAt": "…",
    "images": [
      { "id": 1, "role": "example", "url": "/media/original/a.webp", "thumbUrl": "/media/thumb/a.webp",
        "filePath": "original/a.webp", "thumbPath": "thumb/a.webp", "sortOrder": 0 }
    ]
  }
}
```

### 4.3 `GET /api/v1/tags`（公开）

`{ "ok": true, "items": [ { "name": "猫", "count": 3 } ] }`，只统计公开提示词。

### 4.4 写接口通用规则

- 必须登录（Bearer 或 Cookie），否则 `401`；带 `Origin` 时须同源否则 `403`。
- 请求体 JSON；非 JSON 返回 `400 VALIDATION_ERROR`。
- 图片角色 `role` 仅允许 `example`（示例图）/ `reference`（参考图）/ `generated`（生成结果）。
- `images[]` 元素为 `{ role, filePath, thumbPath }`；`filePath` 必须以 `original/` 开头、`thumbPath` 必须以 `thumb/` 开头，且两个文件都必须真实存在，否则 `400 VALIDATION_ERROR`。
- 提示词写入成功响应均为 `{ "ok": true, "prompt": { …同详情… } }`。

### 4.5 `POST /api/v1/prompts`（新建）

请求体（snake_case）字段：`title`（必填）、`positive_prompt`（必填）、`type?`、`negative_prompt?`、`model?`、`sampler?`、`steps?`、`cfg_scale?`、`seed?`、`width?`、`height?`、`lora?`、`source_url?`、`notes?`、`visibility?`（`public` / `private`）、`tags?`（字符串数组）、`images?`。成功 `201 { ok:true, prompt }`。校验失败 `400 VALIDATION_ERROR` + `fields`。

### 4.6 `PATCH /api/v1/prompts/{id}`（v2.0 新增，推荐的局部更新）

- 只覆盖请求体中**出现**的字段，未出现字段保持当前值（包括 `model/sampler/steps/cfg_scale/seed/width/height/lora` 等客户端不编辑的参数）。
- `images` 省略 = 保留现有图片；`images: []` = 清空；`images: [...]` = 按提交列表整体替换（并沿用既有文件生命周期清理不再引用的旧文件）。
- 成功 `200 { ok:true, prompt }`；`400 VALIDATION_ERROR`（含 `fields`）、`401`、`403`、`404`。
- 响应带 `Cache-Control: no-store`。

### 4.7 `PUT /api/v1/prompts/{id}`（全量更新，兼容旧客户端）

保留。未提供的可选字段会被写成 `NULL` / 默认值（`visibility` 默认 `public`，`tags` 默认 `[]`）；`images` 省略仍保留现有图片。新客户端应使用 PATCH。

### 4.8 `DELETE /api/v1/prompts/{id}`

成功 `200 { "ok": true, "deletedId": 5 }`；`401/403/404`。图片清理沿用既有生命周期：仅删除不再被任何提示词/收藏夹引用的文件。

## 5. 图片上传（v2.0 新增）

### 5.1 `POST /api/v1/uploads`

- 必须登录；`Content-Type: multipart/form-data`。
- 字段：`file`（必填，仅 jpg / png / webp，禁止 SVG，大小 ≤ `uploadMaxMb` MB，像素 ≤ 5000 万）、`role`（可选，默认 `example`，取值同上）。
- 服务端用 sharp 校验真实格式并重新编码：原图 `original/<uuid>.webp`（q90）、缩略图 `thumb/<uuid>.webp`（宽 400、q80）；任一步失败自动清理本次已写文件。
- 成功 `201`：

```json
{
  "ok": true,
  "upload": { "role": "reference", "filePath": "original/u.webp", "thumbPath": "thumb/u.webp",
              "url": "/media/original/u.webp", "thumbUrl": "/media/thumb/u.webp" },
  "limits": { "uploadMaxMb": 10 }
}
```

- 失败：`400 VALIDATION_ERROR`（缺 `file`、类型不符、解析失败、非法 role）、`401`、`403`、`413 PAYLOAD_TOO_LARGE`（超大小或像素上限）。

### 5.2 `DELETE /api/v1/uploads`

- 必须登录；JSON 请求体 `{ "filePath": "original/u.webp", "thumbPath": "thumb/u.webp" }`。
- 路径目录不合规 → `400`；任一文件仍被提示词或收藏夹（含封面）引用 → `409 CONFLICT`，说明"图片正在被使用"。
- 成功 `200 { "ok": true, "deleted": true }`；文件已不存在时幂等成功（客户端在删除补偿时把 `404 NOT_FOUND` 也视为已删除）。
- 本接口既用于"移除刚上传但未保存的图片"的补偿，也用于替换/移除收藏夹封面后清理旧封面。

## 6. 收藏夹（v2.0 新增）

**权限以服务端为准**：收藏夹接口全部要求登录（单管理员站点）；`is_public` 只是收藏夹自身属性，不会让匿名客户端可读。未登录访问任一收藏夹接口返回 `401 UNAUTHORIZED`。

响应中的收藏夹对象：

```json
{
  "id": 1, "name": "猫图", "slug": "cats", "description": "…", "isPublic": true,
  "coverPath": "original/c.webp", "coverThumbPath": "thumb/c.webp",
  "coverUrl": "/media/original/c.webp", "coverThumbUrl": "/media/thumb/c.webp",
  "promptCount": 2, "sortOrder": 0, "createdAt": "…", "updatedAt": "…"
}
```

| 方法与路径 | 请求 | 成功响应 | 说明 |
| --- | --- | --- | --- |
| `GET /api/v1/collections` | — | `200 { ok:true, items:[收藏夹对象...] }` | 全部收藏夹（含私有） |
| `POST /api/v1/collections` | `{ name, slug?, description?, is_public?, sort_order?, cover_path?, cover_thumb_path? }` | `201 { ok:true, collection }` | `name` 必填；封面字段若出现必须成对且文件存在 |
| `GET /api/v1/collections/{id}` | — | `200 { ok:true, collection, promptIds:[10,11] }` | `promptIds` 按收藏夹内顺序；不存在 `404` |
| `PATCH /api/v1/collections/{id}` | 上述字段的任意子集 | `200 { ok:true, collection }` | 只更新出现的字段；**只要出现 `cover_path` 或 `cover_thumb_path` 任一键，必须同时给出两个键**；两者同为 `null`/空串表示移除封面，只给一个或一空一非空 → `400` |
| `DELETE /api/v1/collections/{id}` | — | `200 { ok:true, deletedId }` | 只删收藏夹及关联关系，**不删除其中的提示词**；封面文件按无引用规则清理 |
| `PUT /api/v1/collections/{id}/prompts` | `{ promptIds: number[] }` | `200 { ok:true, promptIds }` | 整体重设并排序；含不存在 id → `400` |
| `POST /api/v1/collections/{id}/prompts` | `{ promptId }` | `200 { ok:true, promptIds }` | 加入末尾；已存在时幂等；提示词不存在 → `400` |
| `DELETE /api/v1/collections/{id}/prompts/{promptId}` | — | `200 { ok:true, promptIds }` | 移出单个提示词；不存在也幂等；只解除关联不删提示词 |

校验错误响应：`{ ok:false, code:"VALIDATION_ERROR", error, fields? }`；不存在的收藏夹 `404 { ok:false, code:"NOT_FOUND", error }`。

## 7. 兼容性与客户端行为约定

1. **向后兼容**：v2.0 仅新增路由、可选字段与能力位；旧客户端忽略未知字段/能力位即可继续工作。`GET /api/v1/meta` 的 `api.version` 仍为 `1`。
2. **能力降级**：Android 仅在 `features.promptPatch/imagePaths/v1Uploads/v1Collections` 为 `true` 时展示对应入口；详情缺 `filePath` 的旧图片在编辑器里只读展示角色/保留，不做删除补偿。
3. **PATCH 优先**：Android 编辑保存一律 `PATCH`；请求体由仓库层按完整编辑草稿构造（可编辑字段 + 需要时 `images`），不会提交 `model/sampler/steps/cfg_scale/seed/width/height/lora` 等未展示字段。
4. **401 单服务器失效**：所有接口的 401 共享同一处理——按 token 精确比对该服务器后清空登录态并广播"登录已失效"，不影响其他服务器的登录。
5. **上传两阶段**：先 `POST /uploads` 得到 `filePath/thumbPath`，保存提示词时在 `POST/PATCH prompts` 的 `images[]` 中引用；未保存前移除已上传图片调用 `DELETE /uploads` 补偿（404 视为成功，失败保留图片并提示）。
6. **明文策略**：新添加 `http://` 服务器默认拒绝，需用户勾选风险确认后保存 `allowInsecureHttp=true`；`RemoteApi` 在发请求前阻断未授权的明文 HTTP（`CLEARTEXT_BLOCKED`），不绕过 TLS 校验。
7. **不自动添加服务器**：深链 `scheme://host[:port]/p/{id}` 的 origin 只与已保存服务器同源匹配（scheme/host/port 精确比较），未匹配时提示而不会自动添加或请求。

## 8. 客户端接口矩阵（v1）

| 接口 | 未登录 | 已登录 | Android 2.0 使用位置 |
| --- | --- | --- | --- |
| `GET /meta` | ✓ | ✓ | 添加/测试连接、启动同步能力 |
| `POST /auth/token` | ✓ | ✓ | 登录 |
| `GET /prompts`、`GET /prompts/{id}`（公开）、`GET /tags` | ✓ | ✓ | 首页、详情、最近浏览 |
| `GET /prompts/{id}`（私有）、`POST/PATCH/PUT/DELETE /prompts*` | 401/404 | ✓ | 编辑、删除 |
| `POST/DELETE /uploads` | 401 | ✓ | 编辑器上传、移除补偿、封面清理 |
| `/collections*` 全部 | 401 | ✓ | 收藏夹列表/详情/编辑/加入移出 |

## 9. 变更记录

| 日期 | 版本 | 内容 |
| --- | --- | --- |
| 2026-12-21 | v1 基线 | 审计 `main@a6d9cf8` 的 8 个 v1 接口并形成能力矩阵（`docs/audit/API_CAPABILITY_MATRIX.md`） |
| 2026-12-21 | v2.0 | 新增 `PATCH /api/v1/prompts/{id}`、`POST/DELETE /api/v1/uploads`、`/api/v1/collections*` 7 个路由；详情 `images` 增 `filePath/thumbPath`；meta 增 4 个能力位与真实 `limits.uploadMaxMb`；补齐 8 个服务端集成测试 |
