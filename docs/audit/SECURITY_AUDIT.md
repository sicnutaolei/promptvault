# 安全审计 · PromptVault（Android v1.2.0 + 服务端 a6d9cf8）

> 风险等级：P0 立即阻断发布；P1 核心缺陷；P2 需排期；P3 优化项。
> 本审计只读，未修改任何文件、NAS 配置或数据。

## 1. 凭证与 Token

| 级别 | 位置 | 发现 | 影响 | 方案 | 改服务端 | 迁移 |
| --- | --- | --- | --- | --- | --- | --- |
| P0 | `android/.../data/ServerStore.kt` | 多服务器 `token` 以明文 JSON 存在 Preferences DataStore（应用私有、无备份，但 root/提取可读） | 7 天管理员 Bearer 泄露即可改删全站内容 | 用 Android Keystore AES-GCM 加密 token 后再写入同一 `snapshot` 字段（`enc:v1:` 前缀）；旧明文迁移重写；解密失败按未登录处理并清理 | 否（可选后续按设备吊销） | 是：读取时识别明文并就地加密；降级旧版只会导致需重登 |
| P0 | `android/app/build.gradle.kts` | release 复用仓库公开 `keystore/debug.keystore` | 任何人可签同包名 APK 覆盖安装/分发 | release 仅从 CI Secret/环境变量读取独立 keystore；仓库只保留 debug keystore 供调试；无正式密钥时产出 unsigned release，不冒充已签名 | 否 | 否；首次正式签名需卸载 debug 签名旧包（数据丢失，需提前告知/导出草稿） |
| P1 | `RemoteApi.kt` + 各 ViewModel | 401 不触发服务器级 token 失效；本地过期后不发 token | 真实失效状态与 UI 不一致、无法引导重新登录 | 统一 401 捕获：只清对应服务器 token（校验请求时使用的 token 仍匹配，去重）、发认证事件、UI 提示重新登录；网络/5xx 不清 token | 否 | 否 |
| P2 | 服务端 `lib/auth.ts` | 7 天 JWT 无设备维度、无 refresh、无法单独吊销；改密才全失效 | 单设备 token 泄露后窗口较长 | 后续加 jti/设备表与吊销端点；本次保持契约兼容 | 是（后续） | 表结构新增，可向后兼容 |
| P2 | `diag/CrashReporter.kt` | 崩溃堆栈复制到 `getExternalFilesDir` 外部专属目录 | 取证文件可被本机其他途径读取；当前不含 token | 不记录请求头/Token/密码；可评估去掉外部副本 | 否 | 否 |
| 通过 | 服务端 `lib/auth.ts`, `api/v1/auth/token` | 密码 bcrypt 12；JWT HS256 + 密码指纹；日志不打印密码；初始密码只写 0600 文件或 env | — | 保持 | — | — |

## 2. 网络安全

| 级别 | 位置 | 发现 | 影响 | 方案 |
| --- | --- | --- | --- | --- |
| P1 | `AndroidManifest.xml` `usesCleartextTraffic="true"` | 全局无条件允许明文 HTTP | 公共 Wi-Fi 下可降级窃听 token/内容；与“默认优先 HTTPS”冲突 | 客户端按服务器显式授权：`ServerProfile.allowInsecureHttp`（新服务器默认 false，HTTP 地址必须用户勾选风险确认）；OkHttp 发送前强制校验，HTTP 未授权直接拒绝；旧数据中已有 http 服务器迁移默认 true 以免破坏存量；Manifest 暂保留明文开关由应用层把关（Android Network Security Config 难以按运行时服务器开关） |
| 通过 | `RemoteApi.kt` | 未自定义 TrustManager/HostnameVerifier，正常 TLS 校验 | — | 保持，不绕过校验 |
| P2 | 服务端 `/media/*` | 图片无鉴权，随机 UUID 路径；私有提示词图片若链接泄露可直接访问 | 低概率信息暴露 | 后续评估签名 URL/会话校验；本次不改，避免破坏 Web 与缓存 |
| 通过 | 服务端写接口 | `isSameOrigin` 有 Origin 时校验 Host；无 Origin 放行以兼容原生客户端 | 现代浏览器跨站写带 Origin；风险有限 | 保持并记录 |

## 3. 越权与数据完整性

| 级别 | 位置 | 发现 | 影响 | 方案 | 改服务端 | 迁移 |
| --- | --- | --- | --- | --- | --- | --- |
| P1 | `app/api/v1/prompts/route.ts`, `[id]/route.ts`, `lib/validators.ts` | v1 写接口 `images[].filePath/thumbPath` 只做正则，不验证文件存在，也不强制 original/thumb 对应 | 写入失效引用；客户端可组合任意已存在文件路径；图片角色/路径错配 | v1 写接口新增文件存在性校验 + 目录匹配；管理后台保持兼容 | 是 | 否（只拒绝新非法写入） |
| P1 | `PUT /api/v1/prompts/{id}` 全量语义 | 旧客户端未回传的新字段会被覆盖为 NULL（如 notes/model） | 多端编辑丢字段 | 新增局部 `PATCH` 并让 Android 改用；PUT 保留仅作全量兼容并在文档标注 | 是 | 否 |
| P1 | `lib/mutations.ts` | DB 事务提交后才 unlink 无引用文件；unlink 失败为静默 catch | 极端情况留孤儿文件占磁盘，但不会留下失效 DB 引用 | 保留“先 DB 后文件”，孤儿由 `purge-orphan-uploads` 1 小时后清理；文档说明补偿 | 否 | 否 |
| P2 | 收藏夹权限 | 仅管理员可用，`is_public` 字段前台未使用 | 若 Android 按字段对匿名暴露会越权 | v1 收藏夹全部要求登录，响应保留 `isPublic` 仅作展示；删除收藏夹不删提示词 | 是 | 否 |
| 通过 | `lib/mutations.ts` | 提示词删除/图片替换在事务内完成；文件删除用 `unlinkIfUnused` 防共享误删；后台 `DELETE /api/admin/upload` 引用检查 409 | — | 保持 | — | — |
| 通过 | 服务端 `change-password` | 改密后旧 Cookie/Bearer 因密码指纹不匹配立即失效 | — | 保持 | — | — |

## 4. 认证与错误暴露

| 级别 | 位置 | 发现 | 方案 |
| --- | --- | --- | --- |
| P2 | `RemoteApi.kt` | 网络异常直接使用 `e.message` 展示；非 2xx 解析失败回退 “HTTP n” | 映射为固定用户文案；技术细节只进调试日志且不含 token |
| 通过 | v1 错误响应 | 校验失败只透出 zod 首条中文消息与字段错误，不透 SQL/堆栈 | 保持；上传服务新错误也用固定文案 |
| 通过 | 401/404 | 私有资源匿名 404；写接口未登录 401；来源非法 403 | 保持 |
| P2 | 登录限流 | 进程内存 Map，单实例；IP 取 `x-forwarded-for` 首段可被伪造（取决于反代是否覆盖） | 代理应覆盖该头；后续如需多实例改持久化限流，本次不动部署 |

## 5. Release 与供应链

| 级别 | 发现 | 方案 |
| --- | --- | --- |
| P0 | release 用 debug 签名、未混淆 | `release` 配置 R8 + shrinkResources（保留 kotlinx.serialization/OkHttp 必要规则）；仅当提供 `PV_ANDROID_KEYSTORE_FILE/PASSWORD/KEY_ALIAS/KEY_PASSWORD` 时签名，否则产出 unsigned；CI 通过 Secrets 注入，不提交密钥 |
| P2 | CI 无测试 | 增加 `testDebugUnitTest` 与构建前检查 |
| 通过 | `.gitignore` | 忽略 `local.properties`、`.gradle`、`build`；需确保 `*.jks`/`*.keystore`（除 debug）不入库 |

## 6. 数据删除与迁移策略

1. **Token 加密迁移**：同一 DataStore 文件、同一 `snapshot` Key 不变；`token` 字段由明文改为 `enc:v1:<ciphertext>`；服务端无感知。旧版 App 读到密文会当普通 token 发送并 401，不会泄露明文；用户降级只需重新登录。
2. **服务器移除**：确认弹窗明确“同时删除该服务器的本地草稿、最近浏览与待上传临时文件”；服务器端数据不受影响。收藏夹/提示词均在服务端，无需本地迁移。
3. **不迁移**：无 SQLite/Room；不删除/不改写 NAS 上 `/data`。本次服务端仅新增路由和校验，**无表结构变更**。

## 7. NAS 与部署边界

- 未登录/未操作生产 NAS；未修改反向代理、网络或数据。
- 服务端交付仅代码与本地测试。正式部署需另行授权：先备份 `app.db`（WAL 安全快照）+ uploads，检查磁盘与 `PRAGMA integrity_check`，重建容器后验证 `/api/health`、v1 鉴权与旧接口回归；不得直接删除 `/data` 或清空上传目录。
