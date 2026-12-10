# PromptVault Android

PromptVault 的原生 Android 客户端：**纯本地、不依赖服务器**，为 Android 16（API 36）构建。数据只存在手机上，应用连网络权限都没有申请。

## 技术栈与选型

| 维度 | 选择 | 理由 |
| --- | --- | --- |
| 语言 | Kotlin 2.1 | Android 官方首选，协程/Flow 与 Compose 配套 |
| UI | Jetpack Compose + Material 3 | Google 推荐的设计体系；动态取色、无障碍与深色模式开箱可用 |
| 架构 | 单 Activity + MVVM + 单向数据流 | 状态从 ViewModel 单向流到 UI，事件回传，符合官方架构指南 |
| 导航 | Navigation Compose（类型安全路由） | 路由是 `@Serializable` 对象/数据类，编译期校验参数 |
| 持久化 | Room（KSP）+ DataStore | 结构化数据用 Room，偏好设置用 DataStore，都是官方推荐组件 |
| 依赖注入 | 手写 `AppContainer` | 应用规模小，少一层注解处理，CI 更快更稳 |
| 图片 | 系统 Photo Picker + Coil | 无需存储权限；图片复制进应用私有目录，Coil 负责解码与 EXIF 方向 |
| 构建 | Gradle 8.13 + AGP 8.10 + GitHub Actions | 本机不装 SDK 也能出包，见下文 |

最低支持 Android 8.0（API 26），目标与编译 API 36。

## 目录

```
android/
├── app/src/main/java/xyz/promptvault/app/
│   ├── MainActivity.kt            edge-to-edge + 主题装配
│   ├── PromptVaultApp.kt          Application，持有 AppContainer
│   ├── di/AppContainer.kt         手动依赖注入
│   ├── data/                      Room 实体/DAO/仓库、DataStore、导入导出
│   ├── ui/home/                   列表、搜索、标签筛选
│   ├── ui/detail/                 详情、复制、分享、删除
│   ├── ui/edit/                   新建/编辑、图片选择
│   ├── ui/settings/               主题、导入导出、关于
│   ├── ui/common/                 卡片与空状态
│   └── ui/theme/                  品牌色与 Material 3 主题
├── app/src/main/res/              自适应图标、主题、备份规则
├── keystore/debug.keystore        公开的调试签名，仅为让 CI 产物可覆盖安装
├── gradle/libs.versions.toml      版本目录
└── build.gradle.kts / settings.gradle.kts
```

## 功能

- 提示词列表：自适应网格、关键词搜索（标题/正向/负向/标签）、标签筛选。
- 详情：图片左右翻页、正/负向提示词一键复制、系统分享、删除二次确认。
- 编辑：标题、标签（逗号分隔）、正/负向提示词、最多 9 张图片（Photo Picker）。
- 备份：导出 zip（`prompts.json` + `images/`）、从 zip 导入；撤消/取消编辑留下的图片会在启动 1 小时后自动清理。
- 设置：浅色/深色/跟随系统、动态取色（Android 12+）、条目统计。

## 构建

**推荐：GitHub Actions 自动构建。** 推送 `android/**` 的改动或手动触发 `Android CI` 工作流，构建完成后在该次运行页面下载产物：

- `promptvault-debug-apk`：可直接安装，包名带 `.debug` 后缀，可与正式版共存。
- `promptvault-release-apk`：同一套代码的非调试构建。

工作流使用 `gradle/actions/setup-gradle` + 仓库自带的 Gradle Wrapper（8.13）与 runner 预装的 Android SDK。

本地构建（需要 JDK 17+ 与 Android SDK 36）：

```bash
cd android
./gradlew assembleDebug          # Windows 用 gradlew.bat；或 Android Studio 直接打开 android/ 目录
```

## 安装

1. 打开 Actions 运行页，下载 `promptvault-debug-apk` 并解压。
2. 传到手机，允许「安装未知来源应用」后安装。
3. 首次进入是空列表，点右下角「新建」录入；或用「设置 → 导入备份」导入之前的导出包。

> 仓库里的 `debug.keystore` 是公开调试签名，只用于个人侧载与 CI 覆盖安装。要上架或长期分发，请换成自己的 keystore 并只放在 CI Secrets 里。

## Android 16 适配要点

- `targetSdk = 36`，强制 edge-to-edge，界面用 `enableEdgeToEdge()` + Scaffold inset 处理状态栏与手势区。
- 预测性返回默认开启，Navigation Compose 原生支持，不需要额外配置。
- 使用系统 Photo Picker，不申请 `READ_MEDIA_IMAGES`。
- 纯 Kotlin、无自带原生库，不受 16 KB page size 影响（Room 用系统 SQLite）。
- 不声明 `INTERNET` 权限，系统层面保证不会偷偷上传。

## 与服务器版的关系

两端共用一个产品概念，但**数据不互通**：Android 端是离线个人库，服务端是自托管站点。迁移靠 zip 备份，后续如需同步，建议在 `data/` 层新增一个 WebDAV 适配器（与服务端备份同一套思路），而不是让 App 依赖某个站点 API。
