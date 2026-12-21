# 安全检查报告 · PromptVault Android 2.0.0

> 基线风险来自 [`audit/SECURITY_AUDIT.md`](./audit/SECURITY_AUDIT.md)（对 `main@a6d9cf8` 的只读审计）。
> 本文记录 v2.0 已落地的控制措施、**实际验证证据**与仍存在的残余风险；未改动 NAS 生产配置/数据。
> 结论：审计中的 **P0 项均已修复**；仍有 1 项发布流程前提（正式 keystore 由发布方提供）与 2 项已记录的 P2 既有风险。

## 1. 风险处置总览

| 原级别 | 风险 | v2.0 状态 | 证据 |
| --- | --- | --- | --- |
| P0 | 多服务器 Bearer token 明文存 DataStore | ✅ 已修复：Android Keystore AES-256-GCM 加密后存储，旧明文启动时自动迁移 | `data/TokenCipher.kt`、`data/ServerSnapshotCodec.kt`、`data/ServerStore.kt`；`PureLogicTest` 编码不含明文/往返/损坏密文仅清单服务器 |
| P0 | release 复用公开 `debug.keystore` | ✅ 已修复：release 只从环境变量读取独立正式签名，缺省输出未签名包 | `android/app/build.gradle.kts`；本次实测产物 `app-release-unsigned.apk`，`apksigner verify` 未签名；`.gitignore` 排除 `*.jks/*.keystore`（仅保留公开 debug keystore） |
| P1 | 401 不触发单服务器登录态失效、本地过期后不发 token | ✅ 已修复：持有 token 即发送；401 按"token 仍匹配"原子作废并广播事件；网络/5xx 不动登录态 | `PromptRepository.withAuth`、`ServerStore.invalidateTokenIfMatches`、`PromptVaultRoot` 登录失效对话框；`RepositoryTest` 并发 401、`RemoteApiTest` 错误映射 |
| P1 | 编辑保存走全量 PUT 会覆盖客户端不编辑的参数（模型、采样器、步数等） | ✅ 已缓解：新增 `PATCH /api/v1/prompts/{id}`，客户端编辑只提交可编辑字段，图片无变化时省略 `images` | `app/api/v1/prompts/[id]/route.ts`、`PromptRepository.updatePrompt`、`RemoteApiTest`/`RepositoryTest`/`EditorViewModelTest` |
| P1 | 未授权 HTTP 明文传输 token/内容 | ✅ 已收紧：新 HTTP 服务器默认拒绝，需勾选风险确认；请求前在 `RemoteApi.buildUrl` 阻断未授权 http（`CLEARTEXT_BLOCKED`） | `RemoteApi.kt`、`ServersScreen.kt`、`ServersViewModel.kt`；`RemoteApiTest.cleartextBlockedBeforeAnyRequest`（请求计数 0）、`RepositoryTest` |
| P2 | 7 天 JWT 无设备维度/吊销 | ⏸ 保持现状（契约兼容）；本次不新增服务端吊销接口，改密可令旧 token 全部失效 | `docs/audit/SECURITY_AUDIT.md` §1 |
| P2 | `CrashReporter` 崩溃文本复制到外部专属目录 | ⏸ 既有行为未改动；未在日志/崩溃文本中新增 token、密码或请求头 | `diag/CrashReporter.kt`（仅时间/版本/设备/面包屑/堆栈） |
| P2 | 上传接口缺少 v1 侧统一限制（v1 无上传能力） | ✅ 新增 v1 上传复用同一 `storeUpload`：大小/类型/真实格式/像素上限/SVG 拒绝/失败清理 | `lib/uploads.ts`、`app/api/admin/upload/route.ts`、`app/api/v1/uploads/route.ts`、`tests/api.test.mjs` |

## 2. 凭证与加密实现核查

| 项 | 实现事实 |
| --- | --- |
| 算法与密钥 | `AndroidKeystoreTokenCipher`：AndroidKeyStore 别名 `promptvault_token_key_v1`，AES 256 位 GCM（`AES/GCM/NoPadding`，128 位 tag），密钥不可导出、不写入应用数据目录 |
| 存储格式 | DataStore `servers` 文件、Key `snapshot` 不变，`token` 值为 `enc:v1:` + Base64(`[ivLen 1B][iv][ciphertext+tag]`)，`NO_WRAP` |
| 旧数据迁移 | `ServerSnapshotCodec.decode` 识别旧明文并标记迁移，`ServerStore.migrateIfNeeded()` 启动时加密写回；密文解密失败仅清对应服务器 token；加密整体失败兜底清空全部 token（不落明文） |
| 多服务器隔离 | token 失效校验 `id + tokenUsed` 精确匹配才清空；`RemoteApi` 每次请求只使用目标 `ServerProfile` 的 token，不读取其他服务器凭证 |
| 本地暴露面 | `android:allowBackup="false"`（不随系统备份导出）；根目录与仓库均无签名密钥；构建产物 `*.apk` 未被 git 跟踪 |
| 日志 | 业务代码无 `Log.d/println` 输出 token/密码/请求头；唯二日志点为 `CrashReporter`（堆栈 + 面包屑，不含凭证） |
| 内存与界面 | 登录密码仅作为 `POST /auth/token` 请求体一次性发送，不写入 DataStore；设置页不展示 token |

单测证据（`PureLogicTest`）：加密编码结果不含明文 token；密文可正确往返；旧明文记录迁移后写回密文；旧 `http://` 记录迁移为 `allowInsecureHttp=true`；损坏密文仅清该服务器；编码失败时全量 token 兜底清空。

## 3. 网络安全与明文策略

| 项 | 事实 / 残余风险 |
| --- | --- |
| HTTP 默认策略 | `Repository.addServer(rawUrl, allowInsecureHttp=false)`：`http://` 未授权直接抛 `CLEARTEXT_BLOCKED`（不探测、不保存）；已有同步的 `http://` 服务器首次添加即视为旧授权；UI 仅在用户勾选"已了解风险"复选框后才允许提交 |
| 请求层拦截 | `RemoteApi.buildUrl` 对 `parsed.scheme == "http" && !allowInsecureHttp` 抛 `CLEARTEXT_BLOCKED`；该检查在任何 OkHttp 调用之前，单测验证服务器收到 0 个请求 |
| Manifest 明文开关 | `android:usesCleartextTraffic="true"` **保留**（原因：无法按用户动态添加的主机逐条配置静态 network security config）；平台层不拦截，由应用层策略强制。这是有意的折中，非疏漏 |
| 残余风险 1 | 图片加载（Coil）直接按服务端返回的 URL 请求，不经过 `RemoteApi.buildUrl`；一个已授权/恶意服务器若返回 `http://` 图片地址，平台允许其加载。图片不含凭证，但明文图片可被链路窃听。后续可改为在 `ServerUrls.resolve` 阶段按服务器策略过滤 `http://` 图片地址 |
| 残余风险 2 | TLS 校验保持系统默认（不自定义 TrustManager、不 `hostnameVerifier` 放行）；若用户信任了自定义 CA，属系统层信任范围 |
| 深链（App Links） | 未做 `autoVerify`（服务器域名由用户自行添加，无法预置 `assetlinks.json`）；任何应用可声明打开 `http(s)://*/p/*` 链接。应用内约束：`ShareParser.parsePromptLink` 仅接受 `http/https` + `/p/{正整数}`（不接受其它路径、userinfo 绕过）；`PromptVaultRoot` 只与本地**已保存服务器**按 scheme/host/port 精确同源匹配，匹配前不切换服务器、不发请求、不自动添加；未匹配只弹提示。深链目标为详情页（只读）而非编辑/删除操作 |
| 系统分享 | `IntentRouter` 在 IO 线程立即读取一次性 URI 授权并压缩为私有目录 WebP，最多 10 张；外部文本按 20000 字截断；不执行任何外部内容 |
| 权限 | 仅 `INTERNET`、`ACCESS_NETWORK_STATE`；无存储/相机/定位/联系人权限（相册选择使用系统 Photo Picker，无需读存储权限） |
| 导出组件 | 仅 `MainActivity`（`exported=true`，launcher + 分享 + 深链 `intent-filter`）；`singleTask` + `onNewIntent` 复用；无 Service/Receiver/Provider/WebView |
| 依赖 | 新增仅为**测试**依赖（JUnit、coroutines-test、MockWebServer），不进入 APK；运行时依赖未新增 Room/Retrofit 等 |

## 4. 服务端安全检查（本次新增面）

| 项 | 核查结果 |
| --- | --- |
| 新路由鉴权 | `/api/v1/uploads`（POST/DELETE）、`/api/v1/collections*`（7 路由）全部要求 `getSession()`，否则 401；带 `Origin` 须同源否则 403 |
| 上传校验 | 依赖 `file.type` 初筛 + sharp 以 `failOn:'error'` 实际解码校验真实格式（jpeg/png/webp）；拒绝 SVG（含 `.svg` 扩展名）；`limitInputPixels=50_000_000`；大小上限 `UPLOAD_MAX_MB`（默认 10MB，超出 413）；重编码为 WebP，输出文件名为随机 UUID；任意失败清理本次写出文件 |
| 路径安全 | 上传返回/接受的路径必须以 `original/` 与 `thumb/` 开头，落盘与删除经 `resolveUploadPath` 限定在 `DATA_DIR/uploads` 内；`DELETE /uploads` 不接受任意外部路径 |
| 引用保护 | 被提示词/收藏夹（含封面）引用的文件 `DELETE /api/v1/uploads` 返回 409；提示词/收藏夹删除后的文件清理沿用"仅删无引用文件"生命周期，不会误删共享图 |
| 收藏夹权限 | 全部需登录；`is_public` 不作为匿名读取放行条件（服务端为准）；Android 界面仅按 meta 能力位与登录态显示入口，最终由服务端 401 决定 |
| 401 文案 | v1 未登录统一 `UNAUTHORIZED`；不泄露 SQL/堆栈，校验失败只返回字段级消息 |
| 数据完整性 | 提示词/收藏夹写操作使用现有事务函数；未修改 `lib/db.ts`，无 schema 漂移 |
| 回归 | `tests/api.test.mjs` 8/8 通过（含未登录 401、被引用 409、封面成对校验、孤立上传清理） |

## 5. 发布与签名检查

| 项 | 结果 |
| --- | --- |
| Debug 签名 | 仓库公开 `android/keystore/debug.keystore`（`CN=Android Debug`），仅 `debug` buildType 使用，带 `.debug` 后缀避免与正式包混淆 |
| Release 签名 | 仅从环境变量 `PROMPTVAULT_RELEASE_STORE_FILE/STORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD` 读取；文件不存在或口令为空则不创建 release signingConfig，产物为 `app-release-unsigned.apk`。**不回退使用 debug 签名** |
| 本次实测 | `apksigner verify --print-certs app-release-unsigned.apk` → `DOES NOT VERIFY: Missing META-INF/MANIFEST.MF`（确认未签名）；debug APK 验证为 `CN=Android Debug` |
| R8 | release 开启 `isMinifyEnabled=true`、`isShrinkResources=true`；`proguard-rules.pro` 保留 kotlinx.serialization 序列化器与 `xyz.promptvault.app.data.**`、`BuildConfig`；`mapping.txt` 已核实序列化器未被重命名，`seeds.txt` 含全部序列化器 |
| CI | `.github/workflows/android.yml`：JDK 21 → 单测 `testDebugUnitTest`（构建失败即阻断）→ `assembleDebug assembleRelease` → 可选从 `PROMPTVAULT_RELEASE_KEYSTORE_BASE64` secret 解码正式 keystore 到 `$RUNNER_TEMP` 并签名 → 校验签名（未配置时仅输出 notice，不伪造签名）→ 上传 debug/release APK、测试报告、mapping |
| 仓库卫生 | `git ls-files` 仅含 `android/keystore/debug.keystore` 一个 keystore；`.gitignore` 已排除 `*.jks *.keystore *.p12 *.pfx signing.properties keystore.properties`（保留 debug 例外）；APK/mapping/`.next` 均未纳入版本控制 |

## 6. 发布前仍需人工确认的事项

1. 通过 GitHub Secrets（或本地环境变量）提供正式 release keystore 与口令，跑一次带签名的 release 并核对 `apksigner verify --print-certs` 指纹；正式 keystore 由发布方生成并离线备份，不要提交仓库。
2. 首次从 1.2.0 调试签名切换到正式签名属于换签，设备需卸载旧包（会清本机草稿/登录态，见数据迁移说明）。
3. 按 [`TEST_REPORT_V2.md`](./TEST_REPORT_V2.md) §5 在真机完成手测，尤其是分享/深链/相册多选/后台恢复草稿。
4. 若后续处理残余风险 1，可在图片 URL 解析处按服务器明文策略过滤并补单测。
