# 版本记录（Changelog）

## v2.0.0 · Android 2.0.0（versionCode 5）· 2026-12-21

跨端协同升级：Android 从「浏览/搜索/复制/基础编辑」升级为移动工作入口，服务端 v1 契约同步扩展。

### 新增（服务端 `/api/v1`）

- `PATCH /api/v1/prompts/{id}` 局部更新：只覆盖出现的字段；`images` 省略保留、`[]` 清空、列表替换；客户端不再提交模型/采样器/步数等未编辑参数。
- `POST /api/v1/uploads`、`DELETE /api/v1/uploads`：管理员图片上传（sharp 真实格式/5000 万像素校验、重编码 WebP + 400px 缩略图、失败清理）；被提示词/收藏夹引用时删除返回 409。
- 收藏夹全套接口：`GET/POST /api/v1/collections`、`GET/PATCH/DELETE /api/v1/collections/{id}`、`PUT/POST /api/v1/collections/{id}/prompts`、`DELETE /api/v1/collections/{id}/prompts/{promptId}`；封面字段必须成对提供，删除收藏夹不删提示词。
- `GET /api/v1/prompts/{id}` 的 `images[]` 增加 `filePath`、`thumbPath`；`GET /api/v1/meta` 增加能力位 `promptPatch`、`imagePaths`、`v1Uploads`、`v1Collections` 与真实 `limits.uploadMaxMb`。
- 抽出共享上传服务 `lib/uploads.ts`，`/api/admin/upload` 复用同一规则。
- 服务端集成测试 `tests/api.test.mjs`（8 项，`npm run test:api`）。

### 新增 / 变更（Android 2.0.0）

- 统一认证与登录态：持有 token 即发送，401 按「token 仍匹配」原子作废对应服务器登录态并全局提示「登录已失效」；网络/5xx/解析错误不清登录态。
- 首页下拉刷新、搜索 320ms 防抖与旧请求作废、错误分类文案、分页加载更多与到底提示、最近浏览（按服务器隔离，可清空）。
- 服务器管理：连接测试只读 `/api/v1/meta` 并展示站点名/API 版本/单图上限；`http://` 服务器默认拒绝，需勾选风险确认；应用层在请求前阻断未授权明文 HTTP。
- 图片管理：相册多选（≤20 张）、压缩为最长边 ≤2048 WebP、逐张进度/取消/重试/移除、角色循环切换、移除刚上传图片的补偿删除（404 视为成功、失败保留提示）、详情全屏图片预览。
- 编辑器：按「服务器 + 新建/提示词」自动保存草稿与待上传队列；保存/删除成功才清草稿；编辑走 PATCH，未改图片省略 `images`；已入库图片移除仅保存时生效。
- 收藏夹：列表、详情、新建、编辑（含封面上传/替换/移除）、删除；详情搜索并加入/移出提示词。
- 系统分享：`ACTION_SEND`（文本/单图）与 `ACTION_SEND_MULTIPLE`（多图）快速创建，文本预填正向提示词与来源链接，超长截断 20000 字；图片立即压缩复制后自动上传。
- 深链：`http(s)://<已保存服务器>/p/{id}` 同源匹配后打开详情；未匹配提示，不自动添加服务器。
- 本地缓存：图片缓存可在设置页清理，不影响草稿/最近浏览/登录态；发送 `singleTask` + `onNewIntent`，移除服务器清理该服务器本机数据。
- 安全：token 改用 Android Keystore AES-256-GCM 加密存储并自动迁移旧明文；旧 `http://` 授权平滑迁移。
- 发布：release 仅从环境变量读取正式签名（缺省输出未签名 APK，绝不回退 debug keystore）；开启 R8 压缩/混淆与资源压缩；`versionName=2.0.0`、`versionCode=5`。
- CI：Android workflow 增加单测、release 签名校验步骤（可选 secrets 解码 keystore）并上传测试报告与 mapping。
- 测试：新增 69 个 Android JVM 单测（纯逻辑、MockWebServer 驱动的 `RemoteApi`、仓库、首页与编辑器 ViewModel）。

### 文档

- 新增 `docs/API_CONTRACT_V2.md`、`docs/DATA_MIGRATION_V2.md`、`docs/TEST_REPORT_V2.md`、`docs/SECURITY_CHECK_V2.md`、`docs/RELEASE_BUILD_V2.md`。
- 更新 `README.md`、`android/README.md`；基线审计见 `docs/audit/*`。

### 已知限制

- 本次未在真机/模拟器执行 UI 手测，手测清单见 `docs/TEST_REPORT_V2.md` §5。
- 本机未提供正式 release keystore，`app-release-unsigned.apk` 为未签名产物，发布前需按 `docs/RELEASE_BUILD_V2.md` 签名。

## v1.2.0（基线）

- Android 1.2.0（versionCode 4）：可切换服务器的浏览、搜索、标签筛选、详情复制/分享与基础新建/编辑/删除（PUT 全量更新）。
- 服务端 v1 8 个接口：`meta`、`auth/token`、`prompts` 列表/详情/新建/更新/删除、`tags`。
