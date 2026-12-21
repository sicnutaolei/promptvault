# PromptVault Android

PromptVault 的原生 Android 客户端（**2.0.0**，versionCode 5）：**可切换任意兼容服务器的壳子应用**，为 Android 16（API 36）构建，由 GitHub Actions 自动出包与跑单测。

它不内置任何服务器地址，也不在设备上保存提示词：添加一台实现了 `/api/v1` 的 PromptVault 站点即可浏览、编辑、上传图片、管理收藏夹；多台服务器可随时切换，各服务器的登录状态、草稿、最近浏览与待上传文件彼此独立。

## 功能

| 能力 | 说明 |
| --- | --- |
| 服务器管理 | 增删、连接测试（只读 `GET /api/v1/meta`，显示站点名 / API 版本 / 单图上限）、切换当前服务器、保存多台；`http://` 默认拒绝，需勾选风险确认才能连接 |
| 认证 | `POST /api/v1/auth/token` 换 7 天 Bearer token，token 用 Android Keystore AES-GCM 加密后保存；退出登录清空；401 只作废对应服务器的登录态并弹「登录已失效」 |
| 浏览 | 公开列表、关键词搜索（320ms 防抖）、标签筛选、游标分页无限滚动、下拉刷新；首页展示当前服务器的最近浏览（可清空） |
| 详情 | 图片角色优先排序、点击全屏预览（可左右翻页）、参数表、正向/负向/来源复制、系统分享、网页打开 `/p/{id}`、加入收藏夹 |
| 编辑 / 新建 | 登录后新建、编辑、删除提示词；编辑保存走 `PATCH /api/v1/prompts/{id}` 只提交可编辑字段，未改图片时省略 `images`；400 `fields` 落到对应输入框；保存/删除成功后才清草稿 |
| 图片管理 | 系统相册多选（最多 20 张，Photo Picker 免存储权限），客户端压缩为最长边 ≤2048 的 WebP 后上传；逐张显示进度、支持取消/重试/移除；移除「本次刚上传」的图片会调用 `DELETE /api/v1/uploads` 补偿删除（失败保留图片并提示）；已入库图片仅在保存时通过 `images[]` 提交 |
| 收藏夹 | 收藏夹列表、详情（含提示词列表）、新建、编辑（名称/描述/公开开关/封面上传、替换、移除）、删除（不影响提示词）；详情页搜索并加入提示词、移出提示词；权限以服务端为准，未登录只展示提示 |
| 系统分享 / 深链 | 接收 `ACTION_SEND`（`text/plain`、`image/*`）与 `ACTION_SEND_MULTIPLE`（多图）：文本预填正向提示词，首行前 40 字作标题，提取 URL 作来源链接；图片立即压缩复制到私有目录后进入新建页自动上传。`http(s)://<已保存服务器>/p/{id}` 深链只在同源已保存服务器里跳转详情，未匹配时提示、不自动添加/请求 |
| 草稿与离线 | 编辑器草稿（含已上传图片引用、待上传队列）按「服务器 + 新建/提示词 id」自动保存；网络失败/杀进程后恢复，中断的上传标记失败由用户重试（不自动重传）；未登录/断网时仍可编辑并保留草稿 |
| 本地缓存 | Coil 图片内存/磁盘缓存；设置页「清理图片缓存」仅清图片缓存，不动草稿、最近浏览与登录态 |
| 外观 | 深/浅/跟随系统、动态取色（Material 3） |

## 技术栈与选型

| 维度 | 选择 | 说明 |
| --- | --- | --- |
| 语言 | Kotlin 2.1.21 | 协程 / Flow |
| UI | Jetpack Compose + Material 3（BOM 2025.06.00） | 单 Activity + Navigation Compose |
| 状态 | ViewModel + StateFlow | 手写 `AppContainer` 注入，无 DI 框架 |
| 网络 | OkHttp 4.12.0 + kotlinx.serialization 1.8.1 | `RemoteApi` 手写薄客户端，不引 Retrofit |
| 图片 | Coil 2.7.0 | 远程图片加载与缓存；上传前压缩使用平台 `ImageDecoder`/`BitmapFactory` |
| 本地存储 | DataStore Preferences 1.1.7（`servers` + `local_data` 两个文件） | 数据量小，**不引入 Room**；待上传/分享临时文件放应用私有 `filesDir` |
| 加密 | Android Keystore AES-256-GCM | 别名 `promptvault_token_key_v1` |
| 构建 | AGP 8.10.1 + Gradle 8.13 + JDK 21 | compileSdk/targetSdk 36，minSdk 26 |
| 测试 | JUnit 4.13.2、kotlinx-coroutines-test 1.10.2、OkHttp MockWebServer 4.12.0 | 仅 `testImplementation`，不进 APK |

## 目录结构

```
android/
├── app/src/main/java/xyz/promptvault/app/
│   ├── data/            # 模型、DTO、错误映射、ServerStore/TokenCipher/Codec、
│   │                    # LocalDataStore、PromptRepository、RemoteApi、ImageCompressor、
│   │                    # ShareParser、IntentRouter
│   ├── di/              # AppContainer（手写依赖注入）
│   ├── diag/            # CrashReporter（崩溃取证；不记录凭证）
│   └── ui/              # home / detail / editor / collections / servers / settings / common / theme
│                        # + PromptVaultRoot（NavHost、401 对话框、深链与分享事件路由）
├── app/src/test/java/xyz/promptvault/app/
│   ├── testutil/Fakes.kt        # 内存版 ServerStore/LocalStore/ImageStore/PromptApi 与可逆 TokenCipher
│   ├── PureLogicTest.kt         # URL/分享解析、草稿校验、错误映射、迁移编解码
│   ├── RemoteApiTest.kt         # MockWebServer 驱动真实 RemoteApi
│   ├── RepositoryTest.kt        # 401 单服务器失效、明文策略、上传/收藏夹转发、草稿隔离
│   ├── HomeViewModelTest.kt     # 刷新、搜索防抖、分页、错误分类、切换服务器
│   └── EditorViewModelTest.kt   # 草稿、上传进度/失败/取消/重试、补偿删除、分享预填、保存
├── app/build.gradle.kts         # 版本、正式签名（环境变量）、R8
├── app/proguard-rules.pro       # 序列化器 / 数据类 / 网络库保留规则
├── gradle/libs.versions.toml
└── keystore/debug.keystore      # 公开调试签名，仅 debug 构建使用
```

## 关键实现

- **地址规范化与匹配**：`ServerUrls.normalize` 补协议、去尾斜杠、剥掉 `/api/v1`；`resolve` 把 `/media/...` 补成绝对 URL；`sameOrigin` 按 scheme/host/port 精确判断同源（深链匹配）。
- **兼容性判定**：只有 `GET /api/v1/meta` 返回合法 JSON 对象且能解析出 `api.version` 才接受服务器；404/405/非 JSON/缺版本判为 `INCOMPATIBLE`。客户端按 `features.promptPatch/imagePaths/v1Uploads/v1Collections` 决定是否展示编辑、图片引用、上传与收藏夹入口。
- **统一错误分类**：`ApiException(code, message, fields, httpStatus, retryAfterSeconds)`；`ErrorMapper` 把异常映射为中文文案（登录失效、超时、无法连接、TLS 等），400 的 `fields` 映射到表单字段。401 只在 token 仍匹配时清对应服务器登录态，网络/5xx/解析错误不触碰登录态。
- **Token 与迁移**：`ServerSnapshotCodec` 沿用 DataStore `servers` 文件与 `snapshot` Key，`token` 存为 `enc:v1:<AES-GCM Base64>`；旧明文启动时自动加密迁移；解密失败只清该服务器 token；旧 `http://` 记录迁移为已授权明文。详见 [`../docs/DATA_MIGRATION_V2.md`](../docs/DATA_MIGRATION_V2.md)。
- **明文 HTTP 策略**：Manifest 保留 `usesCleartextTraffic="true"`（无法按动态添加的主机配置静态规则），但应用层默认阻断：新增 `http://` 服务器需勾选确认，`RemoteApi.buildUrl` 在发请求前检查 `allowInsecureHttp`，未授权直接抛 `CLEARTEXT_BLOCKED`。
- **图片**：`ImageCompressor` 先解码采样/缩放（`ImageDecoder` API 28+ 目标尺寸，否则 `BitmapFactory` 采样），再压缩为 WebP（质量 85，最长边 ≤2048）；上传使用 `ProgressRequestBody`（8KB 缓冲）回调进度，协程取消会 `call.cancel()`。
- **编辑器状态机**：`EditorViewModel` 在创建时固定 `serverId`；`images`（已入库或已上传）与 `pending`（queued/uploading/failed）分离；只有 `pending` 清空且 `imagesChanged` 时才在保存时提交 `images`；草稿写盘在独立 `persistScope` + `Mutex` 中完成，页面退出（`onCleared`）也会补写一次。
- **分享与深链**：`IntentRouter` 在 IO 线程立即压缩外部 URI 到 `filesDir/share_inbox`（最多 10 张）；`ShareParser` 只解析 `http(s)://host[:port]/p/{正整数}`；`PromptVaultRoot` 只匹配本地已保存服务器。

## 本地数据与清理

| 数据 | 位置 | 清理时机 |
| --- | --- | --- |
| 服务器列表与加密 token | `servers` DataStore | 删除服务器/退出登录 |
| 草稿（`draft:<serverId>:new\|prompt-<id>`） | `local_data` DataStore | 保存成功、删除提示词成功；移除服务器时 |
| 最近浏览（`recent:<serverId>`，≤30 条） | `local_data` DataStore | 首页「清空」；移除服务器时 |
| 待上传压缩文件 | `filesDir/upload_queue/<serverId>/` | 上传成功、移除待上传项、删除提示词、移除服务器时 |
| 分享临时图 | `filesDir/share_inbox/` | 使用后删除；启动时清理 24 小时前的文件 |
| 图片缓存 | Coil 缓存目录 | 设置页手动清理 |

- `android:allowBackup="false"`：上述数据不随系统备份导出。
- 移除服务器只清本机该服务器的数据，不影响远端服务器。

## 构建与测试

需要 JDK 21 与 Android SDK 36。`android/local.properties` 写 `sdk.dir=C:/src/android-sdk`（Windows 下请用正斜杠，反斜杠转义会导致 Gradle 报路径语法错误）。

```bash
cd android
./gradlew --no-daemon testDebugUnitTest        # 69 个 JVM 单测（无需设备）
./gradlew --no-daemon assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew --no-daemon assembleRelease          # R8 + 资源压缩；无正式签名时为 app-release-unsigned.apk
```

推送 `android/**` 到 `main` / `SaaSUI` 或手动触发 `Android` workflow：CI 依次跑 `testDebugUnitTest`、`assembleDebug assembleRelease`，可选解码正式签名 keystore、校验签名，并上传 APK、测试报告与 R8 mapping。

### 正式 Release 签名

仓库不放任何正式签名材料。release 构建仅从环境变量读取：

| 变量 | 说明 |
| --- | --- |
| `PROMPTVAULT_RELEASE_STORE_FILE` | 正式 keystore 路径（本地构建） |
| `PROMPTVAULT_RELEASE_STORE_PASSWORD` | keystore 口令 |
| `PROMPTVAULT_RELEASE_KEY_ALIAS` | key 别名 |
| `PROMPTVAULT_RELEASE_KEY_PASSWORD` | key 口令 |

缺少任一项时 release 产物**不签名**（`app-release-unsigned.apk`），不会回退使用 `keystore/debug.keystore`。CI 中可用 Secrets `PROMPTVAULT_RELEASE_KEYSTORE_BASE64`（keystore 的 base64）、`PROMPTVAULT_RELEASE_STORE_PASSWORD`、`PROMPTVAULT_RELEASE_KEY_ALIAS`、`PROMPTVAULT_RELEASE_KEY_PASSWORD` 提供。生成签名包、校验指纹与首次换签说明见 [`../docs/RELEASE_BUILD_V2.md`](../docs/RELEASE_BUILD_V2.md)。

## 安全与隐私要点

- token 加密存储、不写日志、不随备份导出；改密后旧 token 由服务端失效，客户端收到 401 会清除本机该服务器的登录态。
- 明文 HTTP 默认阻断，需用户显式确认；不自定义 TLS 信任链、不放行主机名校验失败。
- 深链只做「已保存服务器同源匹配」，不自动添加服务器、不自动执行任何写操作；未做 App Links 域名验证（域名由用户自行添加），未匹配时由系统浏览器打开。
- 接收外部分享文本/图片时仅在私有目录处理压缩后的副本；外部文本按 20000 字截断。
- 发送给第三方服务器的内容以该服务器 `/api/v1` 契约为准；客户端不内置任何追踪或统计 SDK。

## 已知限制

- 不支持在客户端编辑模型、采样器、步数、CFG、种子、尺寸、LoRA 等生成参数；新建提示词时这些字段留空，编辑时通过 PATCH 保留服务端原值。
- 收藏夹权限为单管理员登录制；`isPublic` 仅作为收藏夹属性展示，匿名端（含本客户端未登录状态）不开放收藏夹读取。
- 系统分享/深链进入时若没有当前服务器，会引导先到服务器页添加；分享图片最多一次导入 10 张，编辑器最多 20 张。
- 未做 App Links 的 `autoVerify`；部分系统/浏览器可能优先用浏览器打开 `/p/{id}`。

## 版本记录

| 版本 | versionCode | 日期 | 内容 |
| --- | --- | --- | --- |
| 2.0.0 | 5 | 2026-12-21 | 统一认证与 401 单服务器失效；下拉刷新/搜索防抖/错误分类/连接测试；草稿与最近浏览按服务器隔离；图片上传（相册多选、压缩、进度、重试、取消、补偿删除、全屏预览）与角色管理；收藏夹页面；系统分享快速创建与 `/p/{id}` 深链；本地缓存清理；Keystore token 加密迁移与明文 HTTP 策略；正式 release 签名/R8/单测与 CI（详见 [`../CHANGELOG.md`](../CHANGELOG.md)） |
| 1.2.0 | 4 | 基线 | 可切换服务器的浏览/搜索/复制/基础编辑客户端（v1 8 接口），release 用公开 debug 签名且未压缩混淆 |
