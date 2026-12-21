# 实施路线图 · PromptVault Android v2.0

> 前置：`ANDROID_ARCHITECTURE_AUDIT.md`、`API_CAPABILITY_MATRIX.md`、`SECURITY_AUDIT.md`。
> 原则：先服务端契约与实现，再 Android；每阶段可构建、可测试；无必要不引入 Room/大型框架；不触碰 NAS。

## 阶段 0：基线（已完成审计）

- 基线构建：`npm run typecheck`、Next build 通过；Android debug 构建记录于测试报告。
- 无测试基础设施，需要从零建立。

## 阶段 1：服务端 API 补齐（Android 之前）

| 任务 | 文件 | API 依赖 | 数据影响 | 风险 | 验收 |
| --- | --- | --- | --- | --- | --- |
| 抽出上传服务（大小/MIME/sharp/像素/清理） | 新增 `lib/uploads.ts`，改 `app/api/admin/upload/route.ts` | 复用 admin 上传行为 | 无表变更 | 回归后台粘贴/拖拽上传 | 现有响应字段不变；后台构建通过 |
| v1 上传/删除 | 新增 `app/api/v1/uploads/route.ts`，`validators.ts` | `POST/DELETE /api/v1/uploads` | 复用 `uploads/` 文件 | 引用检查、路径约束、失败清理 | 上传成功返回路径+URL；被引用删除 409；未登录 401 |
| 图片引用校验 | `_lib/v1.ts` | v1 prompt 写接口 | 无 | 旧客户端只引用已上传文件 | 不存在路径 400；filePath 必须 original/、thumbPath 必须 thumb/ |
| Prompt PATCH + 图片路径返回 | `app/api/v1/prompts/[id]/route.ts`, `_lib/v1.ts` | `PATCH /api/v1/prompts/{id}` | 无 | 字段合并非全量覆盖 | 只改 title 时 model/notes/images 保留 |
| 收藏夹 v1 全套 | 新增 `app/api/v1/collections/**`，`_lib/v1.ts` | list/detail/create/update/delete/整组与单项关联 | 复用现有表 | 全部登录；删除不删提示词；单项加入幂等 | 未登录 401；关联增删返回最新 promptIds |
| meta 能力位 | `app/api/v1/meta/route.ts` | `GET /api/v1/meta` | 无 | 旧字段保持 | features 增加 uploads/collections 真实反映 |
| 集成测试 | 新增 `tests/api.test.mjs` + `package.json` script | 真实 HTTP 路由 | 独立临时 DATA_DIR，不碰真实数据 | 端口/临时目录清理 | 全绿；覆盖鉴权/401/404/校验/上传/收藏夹/PATCH |

## 阶段 2：Android 基础体验

| 任务 | 文件 | 数据影响 | 测试 |
| --- | --- | --- | --- |
| 统一错误分类 + 用户文案 | `data/ApiErrors.kt`、`RemoteApi.kt` | 无 | RemoteApi 对本地 HttpServer 的 401/5xx/坏 JSON/超时/DNS |
| Token Keystore 加密与旧数据迁移 | `data/TokenCipher.kt`、`ServerSnapshotCodec.kt`、`ServerStore.kt` | DataStore `snapshot` 内 token 改为密文；旧明文迁移 | 编解码/迁移/解密失败/多服务器隔离单测 |
| 401 服务器级失效 + 去重 | `PromptRepository.kt`、`PromptVaultRoot.kt` | 只清对应 server token 并发事件 | 假 API 并发/多服务器/网络错误测试 |
| 服务器连接测试 + HTTP 显式授权 | `ServersViewModel/Screen.kt`、`ServerProfile.kt` | 新增 `allowInsecureHttp`，旧 HTTP 服务器迁移为 true | 连接测试不改登录态；HTTP 未授权被拒 |
| 首页下拉刷新 + 请求代次 | `HomeViewModel.kt`、`HomeScreen.kt` | 无 | 刷新取消分页、旧响应不覆盖、保留搜索/标签 |
| 本地草稿/最近浏览 | `data/LocalDataStore.kt`、`EditorViewModel.kt`、`DetailViewModel.kt` | DataStore `local_data`，按 serverId 命名空间 | 序列化/隔离/清理/保存成功才清草稿测试 |

## 阶段 3：图片管理

| 任务 | 文件 | 测试 |
| --- | --- | --- |
| 相册多选、压缩（≤2048px WebP）、待上传队列、进度/重试/取消 | `ImageCompressor.kt`、`EditorViewModel.kt`、`EditorScreen.kt`、`RemoteApi.kt` | 压缩单测（JVM 无 Bitmap 则测路径/限额策略）；上传状态 reducer 测试；真实服务端集成手工清单 |
| 图片角色展示/修改、移除确认、失败恢复 | Editor | 新上传移除调用 DELETE 失败回滚；已入库图片保存时由服务端清理 |
| 全屏查看/加载失败占位 | `DetailScreen.kt`、`common/Components.kt` | 编译 + 手测清单 |
| 服务端失败补偿 | `lib/mutations.ts` 既有逻辑 + 新 v1 uploads | 集成测试：被引用 409；删 prompt 后文件可删 |

## 阶段 4：收藏夹

| 任务 | 文件 | 测试 |
| --- | --- | --- |
| 模型/DTO/映射 + API | `Models.kt`、`Dto.kt`、`RemoteApi.kt`、`PromptRepository.kt` | DTO 映射/权限错误单测 |
| 列表/详情/编辑/删除/封面 | `ui/collections/*`，路由 | ViewModel 假服务测试增删关联；编译 |
| 加入/移出（详情页加入、收藏夹详情移除/搜索添加） | `DetailViewModel.kt`、`CollectionDetailViewModel.kt` | 单项接口幂等；确认删除不删提示词文案 |

## 阶段 5：系统分享 / App Links / 快速创建

| 任务 | 文件 | 测试 |
| --- | --- | --- |
| Manifest 分享/VIEW filter、singleTask + onNewIntent | `AndroidManifest.xml`、`MainActivity.kt`、`IntentRouter.kt` | 编译；Intent 解析纯逻辑单测（文本 URL 提取、超长截断、深链解析） |
| 安全落盘分享 URI（立即压缩/复制到私有目录） | `IntentRouter.kt`、`ImageCompressor.kt` | 文件存在性/权限失败提示 |
| 快速创建预填 + 待上传队列 + 草稿 | `EditorViewModel.kt` | 假 store 恢复/保存失败保留草稿 |
| 深链匹配服务器（不自动添加不可信地址） | `PromptVaultRoot.kt`、`ServersScreen.kt` | 匹配/未匹配仅预填地址，不执行敏感操作 |

## 阶段 6：缓存、安全与发布

| 任务 | 文件 | 测试 |
| --- | --- | --- |
| Coil 显式缓存 + 手动清理 | `AppContainer.kt`、`SettingsViewModel.kt`、`SettingsScreen.kt` | 编译 + 手测清单 |
| 明文策略落地 | `RemoteApi.kt`、`ServerProfile.kt` | 未授权 HTTP 拒绝单测 |
| Release R8 + 条件正式签名 + CI 测试 | `app/build.gradle.kts`、`proguard-rules.pro`、`.github/workflows/android.yml` | `assembleDebug assembleRelease testDebugUnitTest` 实际通过 |
| 文档与交付报告 | `README.md`、`android/README.md`、`docs/**` | 核对无虚假“已完成” |

## 明确不在本轮范围

- Room / 离线全文搜索 / 多设备冲突同步。
- 服务端表结构迁移、refresh token/设备吊销、媒体鉴权改造。
- NAS 生产部署（需另行授权并先备份）。
- 仪器化 UI 测试（无模拟器环境）；以 JVM 单测 + 构建 + 接口集成测试为主，并列出真机手测清单。
