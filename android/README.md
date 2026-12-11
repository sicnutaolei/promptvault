# PromptVault Android

PromptVault 的原生 Android 客户端：**可切换任意兼容服务器的壳子应用**，为 Android 16（API 36）构建，由 GitHub Actions 自动出包。

它不内置任何服务器地址，也不在设备上保存提示词：添加一台实现了 `/api/v1` 的 PromptVault 站点就能浏览，多台服务器可随时切换，各服务器的登录状态彼此独立。

## 功能边界

| 能力 | 说明 |
| --- | --- |
| 服务器管理 | 增删、连接测试（读 `GET /api/v1/meta`）、切换当前服务器、保存多台 |
| 登录 | `POST /api/v1/auth/token` 换 7 天 Bearer token，退出即清空 |
| 浏览 | 公开列表、关键词搜索、标签筛选、游标分页无限滚动 |
| 详情 | 图片翻页、参数表、正向/负向提示词复制、系统分享、网页打开 `/p/{id}` |
| 写入 | 登录后可新建、编辑、删除（`POST /api/v1/prompts`、`PUT`/`DELETE /api/v1/prompts/{id}`），400 的字段级错误直接标在对应输入框 |
| 外观 | 深/浅/跟随系统、动态取色 |
| 不提供 | 上传图片（v1 没有上传接口；编辑时省略 `images` 字段，服务端保留现有图片） |

## 技术栈与选型

| 维度 | 选择 | 理由 |
| --- | --- | --- |
| 语言 | Kotlin 2.1 | Android 官方首选，协程/Flow 与 Compose 配套 |
| UI | Jetpack Compose + Material 3 | Google 推荐的设计体系；动态取色、无障碍与深色模式开箱可用 |
| 导航 | Navigation Compose | 单 Activity + 少量路由，够用且无额外依赖 |
| 网络 | OkHttp + kotlinx.serialization | 手写薄客户端，不引 Retrofit，减少一层版本风险 |
| 图片 | Coil | 远程图片 + 内存/磁盘缓存，零配置 |
| 本地存储 | DataStore Preferences | 只存服务器列表与 token，不需要数据库 |
| 构建 | AGP 8.10 + Gradle 8.13 + JDK 21 | 编译 SDK 36 / 目标 SDK 36 / 最低 26 |

## 目录结构

```
android/
├── app/src/main/
│   ├── java/xyz/promptvault/app/
│   │   ├── data/            # DTO、RemoteApi、ServerStore、仓库、模型
│   │   ├── di/              # AppContainer：手写依赖注入
│   │   └── ui/              # home / detail / editor / servers / settings / common / theme
│   ├── res/                 # 图标、主题、字符串
│   └── AndroidManifest.xml  # INTERNET 权限，允许 http 明文（自托管常见）
└── gradle/libs.versions.toml
```

## 关键实现

- **地址规范化**：`ServerUrls.normalize` 补协议、去尾斜杠、剥掉 `/api/v1`，统一以站点根为 `baseUrl`；接口路径由客户端拼。
- **兼容性判定**：只有 `GET /api/v1/meta` 能解析出 `api.version` 才收下这台服务器，同时读出站点名、features 与分页上限。
- **错误处理**：`ApiException(code, message, fields)` 统一承载 `VALIDATION_ERROR / UNAUTHORIZED / NOT_FOUND / RATE_LIMITED / NETWORK`，界面直接展示服务端文案，400 的 `fields` 落到对应输入框。
- **鉴权**：匿名可读公开内容；登录后请求自动带 `Authorization: Bearer`；token 过期按未登录处理并引导重新登录。写操作先在本地判一次登录态。
- **写入**：`PUT` 是全量语义，界面不编辑的旧字段（模型、采样器、步数等）从详情原样回传；请求体不带 `images`，服务端保留现有图片。保存/删除成功后不拼本地列表，而是让上一页重新向服务器取数。
- **资源地址**：服务端返回 `/media/...` 相对路径，客户端统一补成绝对 URL 再交给 Coil。

## 构建

不在本地构建，交给 CI：

1. 推送到 `SaaSUI` / `main` 且改动落在 `android/**`，或手动触发 `Android` workflow。
2. Actions 里跑 `assembleDebug` 与 `assembleRelease`，产物以 `promptvault-debug-apk`、`promptvault-release-apk` 附件形式保留 30 天。
3. 仓库内 `keystore/debug.keystore` 是公开的调试签名，只为让 CI 产物可以覆盖安装；正式发布请换成自己的 keystore。

仅调试时可本地构建：`cd android && ./gradlew assembleDebug`（需要 JDK 21 与 Android SDK 36）。
