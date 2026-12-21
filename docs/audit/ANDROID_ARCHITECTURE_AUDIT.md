# Android 架构审计 · PromptVault v1.2.0 基线

> 审计时间：2026-12-21
> 审计基线：`D:\UserData\Downloads\qoder\promptvault`，分支 `main`，提交 `a6d9cf8`，工作区干净
> 说明：以下均为读源码后的实际结论，未把历史文档当成事实。

## 1. 构建与版本现状

| 项 | 实测结果 |
| --- | --- |
| 模块位置 | `android/`，包名 `xyz.promptvault.app` |
| 版本 | `versionCode = 4`、`versionName = "1.2.0"`（`android/app/build.gradle.kts`） |
| 技术栈 | Kotlin 2.1.21、AGP 8.10.1、Compose BOM 2025.06.00、OkHttp 4.12.0、Coil 2.7.0、DataStore 1.1.7、kotlinx.serialization 1.8.1 |
| 架构 | 单 Activity + Compose NavHost + 手写 `AppContainer` + ViewModel/StateFlow + Repository + `RemoteApi` |
| 构建脚本 | 仅 `assembleDebug assembleRelease`，**没有 `test` 任务/测试源码** |
| 签名 | release 复用仓库内公开 `keystore/debug.keystore`，`isMinifyEnabled=false`、`isShrinkResources=false` |
| 网络安全 | `AndroidManifest.xml` 设置 `usesCleartextTraffic="true"`，全局允许明文 HTTP |
| 本地数据 | 仅 DataStore `servers`（含明文 token）与 `settings`；`allowBackup=false`，无导出/清理入口 |

基线校验命令与结果：

- `npm run typecheck`：通过。
- `DATA_DIR=./data-dev npm run build`：通过（Next.js 15 生产构建）。
- `./gradlew --no-daemon assembleDebug`：执行中，结果见交付测试报告。

## 2. 页面与导航

`ui/PromptVaultRoot.kt` 定义路由：`home`、`detail/{id}`、`editor`、`editor/{id}`、`servers`、`settings`。编辑器保存/删除后通过上一页 `savedStateHandle["refresh"]` 触发重新拉取，没有本地乐观改写列表，方向正确。

问题：

| 级别 | 位置 | 当前行为 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| P1 | `ui/PromptVaultRoot.kt` | 无 `collections`、快速创建分享入口、App Links 路由 | 移动端缺少核心工作流 | 新增收藏夹路由、分享/深链入口 |
| P2 | `MainActivity.kt` | 仅标准 `onCreate`，无 `onNewIntent`/`launchMode=singleTask` 处理 | 已运行实例无法接收分享/深链 | 统一 Intent 入口处理 |
| P2 | `ui/home/HomeScreen.kt` | 列表直接用 `LazyColumn`，无下拉刷新容器 | 只能点搜索/错误重试，不能手势刷新 | 使用 Material3 `PullToRefreshBox` |

## 3. 状态管理、并发与错误处理

| 级别 | 位置 | 当前行为 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| P1 | `ui/home/HomeViewModel.kt` `load()` | 单 `loadJob` 在每次 `load()` 前取消；`loadMore()` 与 `refresh()` 共用同一状态，无请求代次/筛选快照校验 | 慢请求或连续搜索/标签切换时，旧响应可能覆盖新条件结果；刷新与分页竞争时 `nextCursor` 可能错位 | 引入请求代次 + 捕获 query/tag/serverId 快照，完成时校验代次 |
| P1 | `data/RemoteApi.kt` `call()` | 所有 `IOException` 归一为 `NETWORK`；非 2xx 直接取服务端 JSON | DNS/超时/连接拒绝/5xx/解析失败不可区分；直接展示原始异常 message，可能暴露底层细节 | 细分错误码并映射为简洁用户文案 |
| P1 | `data/RemoteApi.kt` + `PromptRepository.kt` | 仅本地按 `expiresAtMillis` 判断 token 是否有效，过期即不再发送 `Authorization`；任何 401 不会清除该服务器 token | 本地时钟/服务端改密/服务端重启密钥变化导致 token 实际失效时，客户端仍显示已登录，写操作反复失败；且无法以服务端认证结果为准 | 只要存有 token 就发送；统一捕获 401 -> 只失效该服务器 token -> 发认证事件 -> 提示重新登录 |
| P1 | `ui/editor/EditorViewModel.kt` | 仅检查 `canWrite` 更新按钮文案；未登录时点保存才报错；保存中切服务器/退出页面无取消与代次保护 | 可能跨服务器提交编辑器内容或重复提交 | 编辑会话固定 serverId，提交前校验服务器未切换，使用提交锁/代次 |
| P2 | `data/PromptRepository.kt` | `requireActive()` 每次动态取当前服务器，`EditorViewModel` 未固定服务器 | 编辑期间切换服务器后保存会写到新服务器 | 编辑/上传/收藏夹操作显式携带 serverId |
| P2 | `ui/detail/DetailViewModel.kt` | `load()` 可被重复触发，无并发去重 | 快速重试时旧结果覆盖 | 增加加载代次/Job 取消 |
| P2 | `diag/CrashReporter.kt` | 堆栈写应用私有目录，同时复制到 `getExternalFilesDir` 下 | 应用专属外部目录虽不需权限，但取证文件可被本机其他途径读取；当前异常路径不含 token | 保持不记录请求头/token；评估去掉外部副本 |

## 4. 认证与多服务器隔离

- `ServerStore` 把 `List<ServerProfile>`（含每台服务器 `token` 明文）作为一段 JSON 存入 Preferences DataStore `servers`，Key 为 `snapshot`。文件位于应用私有目录、`allowBackup=false`，但 root/备份提取即可得到明文 token。
- `ServerProfile.hasValidToken` 用本地 `expiresAtMillis` 判断；`RemoteApi.call()` 在 `hasValidToken == false` 时完全不发送 token。
- Token 登录接口 `POST /api/v1/auth/token` 返回 7 天 JWT；服务端已加入密码哈希指纹（改密立即失效全部旧 token），但**没有按设备吊销/刷新 token**，服务端 401 是唯一真实失效信号。
- 多服务器本身列表隔离、登录按 serverId 更新；没有本地草稿/最近浏览，因此不存在现有串数据；新增本地数据必须以 `serverId` 为命名空间并在移除服务器时显式清理。
- `ServersViewModel.addServer` 探测 `/api/v1/meta` 后切换为当前；没有单独的“测试连接”动作（README 中“连接测试”只指添加前探测）。

## 5. API 客户端与数据契约

- `RemoteApi` 手写 JSON 解码，`ignoreUnknownKeys = true`，响应结构变化容错尚可。
- `PromptDraft` 注释称“PUT 全量语义所以原样回传旧字段”，实际 `PromptRepository.toRequest()` 会把 `notes/sourceUrl/negative` 的空字符串转为 `null`，编辑时若服务端字段被其他端修改，存在覆盖风险；图片通过省略字段保留。
- `PromptImage` 只保留 `id/url/thumbUrl`，没有 `filePath/thumbPath`，且 v1 详情当前不返回这两个字段，客户端无法构造带图片的写请求，因此 v1.2.0 完全不能编辑图片。
- 服务端图片字段校验仅正则路径，不验证文件是否真实存在；v1 写接口可通过伪造合法格式路径插入失效引用（单管理员场景风险有限，但契约不严谨）。
- `fetchMeta` 读取 `features` 布尔表并存入 `ServerProfile.features`，但 UI 除添加服务器外几乎不使用，也从未重新刷新 (`refreshMeta` 无调用方)。

## 6. 图片、缓存与性能

| 级别 | 位置 | 现状 |
| --- | --- | --- |
| P2 | `HomeScreen.kt`/`DetailScreen.kt` | Coil 默认单例，缩略图 + 详情页原图；无显式内存/磁盘容量配置，无手动清理缓存 |
| P2 | `DetailScreen.kt` `PromptGallery` | 固定 1:1 区域、`ContentScale.Fit`；点击图片不能全屏查看，无加载失败占位/重试 |
| P2 | 全项目 | 无本地图片上传、无图片角色 UI、无待上传队列 |
| P3 | `HomeScreen.kt` | 顶部搜索框每次输入触发 320ms 防抖 + 全量重置，但没有取消旧网络调用的 OkHttp Call 取消 |

## 7. 本地数据与离线

- 目前只有服务器与外观设置，没有草稿、最近浏览、离线提示、缓存容量管理。
- `CrashReporter` 和 DataStore 是仅有的落盘数据；卸载即丢，符合“不在本机保存提示词库”的旧定位，但 v2.0 要新增草稿/最近浏览，需要明确留存与清理语义。

## 8. Manifest、权限与系统集成

- 仅声明 `INTERNET`、`ACCESS_NETWORK_STATE`；未申请存储权限，符合使用系统 Photo Picker / SAF 的方向。
- 无 `ACTION_SEND`、`ACTION_SEND_MULTIPLE`、`ACTION_VIEW` intent-filter，无 App Links。
- `usesCleartextTraffic="true"` 使所有域明文放行；应改为按服务器/用户显式同意的策略，同时兼顾已有局域网 HTTP 服务器迁移。

## 9. Release 与 CI

- `.github/workflows/android.yml`：push `main` 或 `android/**` 变更时构建 debug + release 并上传 APK；`permissions: contents: read`，无发布 release 步骤。
- release 使用公开调试签名、未开启 R8/资源压缩。无法作为正式发布签名；`keystore/debug.keystore` 已在 Git 中，不能用于正式包。
- 没有测试步骤、没有 lint/typecheck 步骤。

## 10. 审计结论（基线风险排序）

1. **P0**：正式 release 使用公开 debug 签名（可被伪造升级包/供应链风险）；必须在发布前改为外部正式密钥，仓库不得含私钥。
2. **P0**：Token 明文落 DataStore；设备被 root/备份提取即泄露 7 天管理员 Bearer。改 Android Keystore 加密并迁移旧 token。
3. **P1**：401 不触发服务器级失效处理 + 本地过期即不发 token，认证状态与服务端真实状态脱节。
4. **P1**：首页并发请求无代次/快照保护，存在状态竞争。
5. **P1**：Android 缺失图片、收藏夹、系统分享、本地草稿，无法达成 v2.0 定位。
6. **P1**：全局明文放行且无用户告知。
7. **P2**：错误分类粗糙、连接测试缺失、详情图片体验与缓存管理不足、无自动化测试。
