# 测试报告 · PromptVault v2.0（2026-12-21）

> 测试环境：Windows（Administrator），Node v22.23.4，JDK 21，`ANDROID_HOME=C:\src\android-sdk`（compileSdk 36 / build-tools 36.0.0）。
> 所有结果均为本次实际执行得到的输出，未在真机/模拟器上执行 UI 手测（见 §5 待办）。

## 1. 结果总览

| 范围 | 命令 | 结果 |
| --- | --- | --- |
| 服务端类型检查 | `npm run typecheck` | ✅ 通过（`tsc --noEmit` 无错误） |
| 服务端生产构建 | `npm run build` | ✅ 通过（Next.js 15.5.28，新增 v1 路由均出现在路由表） |
| 服务端 API 集成测试 | `npm run test:api` | ✅ **8 / 8 通过**（`tests/api.test.mjs`，临时 `DATA_DIR`，不触碰生产数据） |
| Android JVM 单测 | `cd android && ./gradlew --no-daemon testDebugUnitTest` | ✅ **69 / 69 通过**，0 失败 0 跳过 |
| Android Debug 构建 | `./gradlew --no-daemon assembleDebug` | ✅ `app-debug.apk`（12,854,507 字节，公开 debug 签名） |
| Android Release 构建（R8） | `./gradlew --no-daemon assembleRelease` | ✅ `app-release-unsigned.apk`（2,013,265 字节，**未签名**，原因见 §3） |

## 2. 服务端测试（8 项）

`tests/api.test.mjs` 以 `next start` 启动真实服务（随机端口 + 独立临时 `DATA_DIR`），逐项覆盖：

1. `/api/v1/meta` 能力位与 `uploadMaxMb`；
2. 未登录访问 v1 写接口 / 上传 / 收藏夹均 401；
3. `PATCH /api/v1/prompts/{id}` 局部更新：只改出现的字段，省略 `images` 保留原图，`images: []` 清空；
4. `PUT /api/v1/prompts/{id}` 旧客户端全量语义回归；
5. `POST /api/v1/uploads` 上传（sharp 重编码 webp + 400px 缩略图）、非法类型/大小/像素校验、引用校验；
6. `DELETE /api/v1/uploads` 未引用可删、被提示词引用返回 409、路径目录校验；
7. 收藏夹 `GET/POST/PATCH/DELETE`、封面成对/移除规则、`prompts` 整体重设/单项加入（幂等）/移出（幂等）、删除收藏夹不删提示词；
8. 后台 `/api/admin/upload` 抽离共享上传服务后的站内响应形状回归。

## 3. Android 单测（69 项）

| 测试类 | 用例数 | 覆盖点 |
| --- | --- | --- |
| `PureLogicTest` | 16 | `ServerUrls` 规范化/拼接/同源判断；`ShareParser` URL 提取（含中文标点截断）、截断、`/p/{id}` 深链解析与非法拒绝；`ErrorMapper` 分类文案；草稿校验与标签解析；图片角色循环与 `toSummary` 缩略图角色优先；`ServerSnapshotCodec` 密文落盘/旧明文迁移/旧 http 授权迁移/损坏密文仅清对应服务器/全失败兜底清空；`ServerProfile` 登录态派生 |
| `RemoteApiTest` | 8 | 用 OkHttp `MockWebServer` 驱动真实 `RemoteApi`：未授权 HTTP 在发请求前被 `CLEARTEXT_BLOCKED` 拦截（请求计数 0）；meta 解析与 404/缺字段 → `INCOMPATIBLE`；401/403/404/409/413/429(`Retry-After`)/5xx/非 JSON/400(`fields`) 映射与 `Authorization: Bearer`；列表/详情 URL 解析、PATCH 仅含出现的字段且无 `images`；multipart 上传（`role`/`file` 字段、进度回调到 1f）与删除 body；收藏夹全套编解码；清空封面显式 `null`；已关闭端口映射网络错误且不泄露 token |
| `RepositoryTest` | 15 | 并发 401：仅 token 仍匹配的服务器失效、其他服务器不受影响、只广播一次 `AuthEvent`；5xx/超时/坏响应不清 token；旧 token 晚到不误清新 token；未授权 HTTP 拒绝且不探测、勾选确认后添加并记住、重复添加复用 id 与授权；HTTPS 默认不开明文；不兼容拒绝；连接测试只读 meta 不改登录态；登录/登出/失败不落盘；新建字段映射与图片引用校验；PATCH 的 `null`/`[]`/列表三态；未登录读写边界；草稿/最近浏览按服务器隔离；删除服务器触发本地清理 |
| `HomeViewModelTest` | 9 | 初始加载列表/标签/最近浏览；无服务器空态；下拉刷新期间保留旧列表、完成后替换；关键词 320ms 防抖、旧请求取消/结果丢弃、仅展示最新查询结果；分页追加去重与无游标停止；标签筛选与反选；网络错误文案且不清 token、刷新恢复；401 清 token 并提示"登录已失效，请重新登录"；切换服务器重置列表与最近浏览 |
| `EditorViewModelTest` | 21 | 新建保存成功清草稿；校验拦截不发请求；保存失败保留草稿并映射字段错误；上传中阻塞保存、上传完成转图片引用并清临时文件；上传失败保留文件可重试、重试成功；取消上传保留失败项与文件；移除待上传删临时文件；移除已上传图片：5xx 保留并提示、成功、404 视为成功；编辑已入库图片：移除只 PATCH 提交 `[]`、未改图片 PATCH `images=null`；图片/待上传项角色循环；恢复草稿时中断的上传标失败且不自动重传；分享快速创建预填并自动上传（未登录时失败、登录后重试成功）；超长分享截断到 20000 字 + 图片错误提示；已有草稿时合并分享不覆盖；删除提示词清草稿；详情加载失败重试恢复；编辑会话固定原服务器；带角色入队保存提交 GENERATED；未登录拦截上传/保存 |

最近一次运行（`/tmp/pv-test4.log`）：

```
> Task :app:testDebugUnitTest
BUILD SUCCESSFUL in 46s
TOTAL 69 fail 0 err 0 skip 0
```

> 测试基建：JUnit 4.13.2、kotlinx-coroutines-test 1.10.2、OkHttp MockWebServer 4.12.0（均为 `testImplementation`，不进入 APK）。`Fakes.kt` 提供内存版 `ServerStoreApi` / `LocalDataStoreApi` / `ImageStore` / `PromptApi` 与可逆 `TokenCipher`。

### 测试过程中发现并修复的问题

| 问题 | 处理 |
| --- | --- |
| 服务端 `GET /api/v1/prompts/{id}` 的坏 JSON 在 lenient 解析下被当作 JSON 字符串，`BAD_RESPONSE` 丢失 HTTP 状态码 | `RemoteApi.parseSuccess` 要求成功响应顶层必须是 JSON 对象，非对象统一 `BAD_RESPONSE` 并带状态码 |
| 分享文本仅在入口层截断，直接构造的超长 `Share` 在编辑器中可超过 20000 字 | `EditorViewModel.applyShare` 再做一次上限截断并给出提示 |
| `ShareParser` 提取来源链接会把中文正文（`https://a.test/p/12，很不错`）吞进 URL | URL 正则排除全角标点（`，。；：！？、）】》` 等） |
| 单测里 `backgroundScope` 不执行从 `UnconfinedTestDispatcher` 再 launch 的任务，草稿落盘断言不稳定 | 编辑器测试改用独立的 Unconfined `persistScope`，立即落盘可断言 |
| 单测期望 `PromptDraft.type == "sd-xl"`（把模型名误当类型） | 修正为 `text2img`；模型名不在客户端可编辑字段内，PATCH 不提交 |

## 4. 构建与产物校验

| 项 | 结果 |
| --- | --- |
| `compileDebugKotlin` | 通过（Kotlin 2.1.21 / AGP 8.10.1 / Gradle 8.13） |
| `assembleDebug` | 成功；`aapt2 dump badging`：`package xyz.promptvault.app.debug`、`versionCode=5`、`versionName=2.0.0-debug`、`targetSdk=36`，声明的权限仅 `INTERNET`、`ACCESS_NETWORK_STATE`（另有 AndroidX 自动生成的 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`）；`apksigner verify --print-certs` 显示 `CN=Android Debug`（公开调试签名） |
| `assembleRelease` | 成功；`versionCode=5`、`versionName=2.0.0`，`minifyReleaseWithR8` 已执行，产出 `app-release-unsigned.apk` 与 `mapping.txt`（37.8 MB） |
| Release 签名校验 | 本机未配置正式签名环境变量，产物为 `-unsigned.apk`；`apksigner verify` 明确报未签名，**未回退使用 debug keystore** |
| R8 保留规则 | `mapping.txt` 中 `xyz.promptvault.app.data.*$$serializer` 与数据类均保持原名不被混淆，`seeds.txt` 含全部序列化器 |

产物明细与签名/发布流程见 [`RELEASE_BUILD_V2.md`](./RELEASE_BUILD_V2.md)。

## 5. 未执行项与手测清单

本次环境没有可用的 Android 模拟器/真机，以下仅通过编译与 JVM 单测覆盖，**尚未在设备上实际点按**，发布前需按清单手测：

- [ ] 全新安装 → 添加 HTTPS 服务器 → 连接测试显示 `API v1 · 单图上限 10MB`
- [ ] 添加 `http://` 服务器：默认拒绝，勾选风险确认后可添加；已授权的旧 http 服务器升级后可直接用
- [ ] 登录、杀掉进程重开仍保持登录；改密后旧设备 401 弹「登录已失效」并只影响该服务器
- [ ] 首页下拉刷新、搜索防抖、标签筛选、加载更多到底提示、无图占位
- [ ] 相册多选 >20 张截断、压缩上传进度/取消/失败重试、应用退后台杀进程后恢复草稿（失败项不自动重传）
- [ ] 移除刚上传图片的补偿删除；断网时移除提示"图片已保留"；详情已入库图片移除后保存生效
- [ ] 收藏夹：列表空态/刷新、新建、编辑（改名/公开开关/封面上传/替换/移除）、详情加入与移出提示词、删除确认
- [ ] 系统分享纯文本、长文本、单图/多图（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）；从应用列表冷启动与热启动
- [ ] 点击 `/p/{id}` 深链：已保存同源服务器跳详情；未保存服务器提示且不自动添加；HTTPS 未验证 App Links（见安全报告）
- [ ] 设置页清理图片缓存后封面可重新加载，草稿/最近浏览/登录态不受影响
- [ ] 移除服务器确认文案与清理范围（草稿/最近浏览/待上传临时文件）
- [ ] 用正式 release 签名包覆盖安装旧 release，验证数据与草稿保留

## 6. 复现命令

```bash
# 服务端
npm run typecheck
npm run build
npm run test:api

# Android
cd android
./gradlew --no-daemon testDebugUnitTest
./gradlew --no-daemon assembleDebug assembleRelease
```
