# API 能力矩阵 · PromptVault 基线（2026-12-21）

> 基线：`main@a6d9cf8`。已核查 `app/api/**`、`lib/{auth,http,validators,mutations,queries,media,v1-types,types}.ts` 实现，不按接口名推断。
> 约定：成功响应 `{ok:true,...}`；v1 失败 `{ok:false,code,error,fields?}`；v1 写接口字段为 snake_case；响应为 camelCase。

## 1. 现有 v1 接口

| 方法/路径 | 鉴权 | 请求 | 成功响应 | 主要错误 | 实现位置 | 备注 |
| --- | --- | --- | --- | --- | --- | --- |
| GET `/api/v1/meta` | 无 | — | `api{version,minClient}`、`site{name,url}`、`auth{modes,tokenTtlSeconds}`、`features{}`、`limits{pageSize,maxPageSize,uploadMaxMb}` | — | `app/api/v1/meta/route.ts` | `features.upload=true` 但当时 v1 无上传接口，能力位名不副实 |
| POST `/api/v1/auth/token` | 无（账号密码） | `{username,password,deviceName?}` | `{ok,token,token_type:"Bearer",expires_in,expires_at,user{id,username}}` | 400 VALIDATION_ERROR、401 UNAUTHORIZED、403 来源不合法、429 RATE_LIMITED + Retry-After | `app/api/v1/auth/token/route.ts` | JWT 7 天，含密码哈希指纹，改密后旧 token 失效；内存限流按 IP 15 分钟 10 次 |
| GET `/api/v1/prompts` | 无（只列公开） | `limit(1-60,默认24)`、`cursor`、`q`、`tag` | `{items:[{id,title,tags,thumbUrl,updatedAt}],nextCursor}` | 400 非法 cursor | `app/api/v1/prompts/route.ts` | 游标为 `updated_at|id` base64url；只返回 `status=published AND visibility=public` |
| GET `/api/v1/prompts/{id}` | 可选 Bearer/Cookie | — | `{prompt:{id,title,type,positivePrompt,negativePrompt,model,sampler,steps,cfgScale,seed,width,height,lora,sourceUrl,notes,visibility,tags,createdAt,updatedAt,images:[{id,role,url,thumbUrl,sortOrder}]}}` | 404 | `app/api/v1/prompts/[id]/route.ts` | 私有项匿名 404；**不返回 filePath/thumbPath** |
| GET `/api/v1/tags` | 无 | — | `{items:[{name,count}]}` | — | `app/api/v1/tags/route.ts` | 只统计公开提示词 |
| POST `/api/v1/prompts` | 必须登录 | snake_case `promptSchema`（`title`、`positive_prompt` 必填；含 `images[]`） | 201 `{prompt}` | 400 VALIDATION_ERROR + fields、401、403 | `app/api/v1/prompts/route.ts` | `images` 只做路径正则，不校验文件存在；事务写 prompt/tags/images/FTS |
| PUT `/api/v1/prompts/{id}` | 必须登录 | 同上，**全量语义** | `{prompt}` | 400/401/403/404 | `app/api/v1/prompts/[id]/route.ts` | 未给可选文本字段会写 NULL；`images` 省略保留现有，`[]` 清空；会删除不再引用的旧文件 |
| DELETE `/api/v1/prompts/{id}` | 必须登录 | — | `{deletedId}` | 401/403/404 | 同上 | DB 事务删记录后逐个删无引用文件，文件删除失败会留孤儿由维护接口清理 |

## 2. 收藏夹能力现状

| 能力 | Web 站内接口 | v1 是否可用 | 说明 |
| --- | --- | --- | --- |
| 列表 | `GET /api/admin/collections`（Cookie 或 Bearer 均可被 `getSession` 识别） | 否 | 返回全部收藏夹 + promptCount |
| 详情 + 关联 | `GET /api/admin/collections/{id}` | 否 | 返回 `{collection,promptIds}` |
| 创建 | `POST /api/admin/collections` | 否 | `collectionSchema` |
| 更新 | `PATCH /api/admin/collections/{id}` | 否 | 局部字段 |
| 删除 | `DELETE /api/admin/collections/{id}` | 否 | 只删收藏夹及关联，不删提示词；清理无引用封面 |
| 整体设置提示词 | `PUT /api/admin/collections/{id}/prompts` `{promptIds}` | 否 | 事务“先删后插” |
| 单个加入/移出 | 无 | 否 | 需客户端先读后整体 PUT，存在覆盖风险 |
| 排序 | `PUT /api/admin/collections/reorder` | 否 | 全量 ids |
| 封面 | 复用 `/api/admin/upload` 上传，字段 `cover_path/cover_thumb_path` | 否 | 站内上传接口 |

结论：收藏夹并非“前台公开功能”，线上仅后台使用；`is_public` 字段保留于表但前台页面已移除。Android 必须沿用“登录管理员可见/可改”，不能自行把 `is_public` 解释为匿名可读。

## 3. 图片能力现状

| 能力 | 现状 | 问题 |
| --- | --- | --- |
| 上传 | `POST /api/admin/upload`（管理员 Cookie/Bearer 均可） multipart `file` + `role`，max 10MB，sharp 实际格式仅 jpeg/png/webp，5000 万像素上限，转原图 WebP q90 + 400px 缩略图 q80 | 管理员路由可按 Bearer 调，但错误格式是站内 `{error}`，不是 v1 结构；Android 不应直接依赖站内接口 |
| 删除 | `DELETE /api/admin/upload` `{filePath,thumbPath}`，被 prompt_images 或 collections 引用时 409 | 同上；删除两张文件非原子 |
| 角色 | `example/reference/generated`；卡片缩略图优先 example→generated→reference | v1 写接口支持角色；详情不返回路径导致无法安全重写 |
| 原图/缩略图 | 同一 UUID 分别存 `uploads/original`、`uploads/thumb` | 没有多尺寸/AVIF；OTP 清理只清无引用且 1 小时前的 `.webp` |
| 路径安全 | `resolveUploadPath` 限制在 uploads 内；`relPath` 正则 `^(original|thumb)/[A-Za-z0-9._-]+$` | 写接口不验证文件存在；未强制 filePath 在 original、thumbPath 在 thumb |

## 4. 鉴权、权限与跨域

- `getSession()` 先 Cookie `session`，否则 `Authorization: Bearer`；两者同一套 JWT 校验（密码指纹匹配）。
- `guardAdmin()` 只要求任意有效 session——系统只有一个管理员账户，无普通用户/角色表，因此“管理员”与“已登录”等价。
- 写接口（v1/admin）都调用 `isSameOrigin(req)`：**仅当存在 Origin 头时**校验 `new URL(origin).host === x-forwarded-host||host`；无 Origin 直接通过（原生客户端）。Cookie 跨站写若无 Origin（极老浏览器）会放行，现代浏览器会带 Origin；属于可接受但需记录的边界。
- 公开可读：`GET /api/v1/prompts`、`/prompts/{id}`（公开项）、`/tags`、`/meta`、`/api/health`、`/media/*`。**`/media/*` 无鉴权**——私有提示词若知道文件名可直接取图；图片名称是随机 UUID，仍属于 P2 信息暴露面（本次不改变媒体路径策略，避免破坏现有 Web）。
- CORS：未设置 `Access-Control-Allow-Origin`，默认同源；原生客户端不受 CORS 限制。
- 私有项对匿名返回 404，不泄露存在性；写接口对未登录返回 401。

## 5. 缺口与建议（v2.0 需新增/修正）

1. 新增 v1 上传：`POST /api/v1/uploads`、`DELETE /api/v1/uploads`，复用抽出的上传服务，统一 v1 错误码。
2. 新增 v1 收藏夹：`/api/v1/collections` 全套（全部要求登录），包括单项加入/移出，避免客户端读改写覆盖。
3. 新增 `PATCH /api/v1/prompts/{id}` 局部更新，旧 `PUT` 保留但标记为全量兼容；Android 改用 PATCH 防止覆盖其他端字段。
4. `GET /api/v1/prompts/{id}` 图片增加 `filePath/thumbPath`（只读相对路径，与已暴露的 `/media/` URL 信息等价），使能安全重写 images；同时服务端校验文件真实存在、原图/缩略图目录匹配。
5. meta 的 `features` 增加/修正上传与收藏夹能力标识，并保持旧字段兼容。
6. 补充 API 契约文档 `API_CONTRACT_V2.md` 与集成测试。
