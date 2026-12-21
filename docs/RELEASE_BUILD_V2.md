# Release 构建结果 · PromptVault Android 2.0.0

> 构建时间（UTC）：2026-12-21T15:02Z
> 环境：Windows（Administrator）、JDK 21、Gradle 8.13、AGP 8.10.1、Kotlin 2.1.21、compileSdk/targetSdk 36、minSdk 26
> 命令：`cd android && ./gradlew --no-daemon assembleDebug assembleRelease` → `BUILD SUCCESSFUL in 4m 13s`

## 1. 产物清单

| 产物 | 路径（`android/app/build/outputs/`） | 大小 | SHA-256 | 签名状态 |
| --- | --- | --- | --- | --- |
| Debug APK | `apk/debug/app-debug.apk` | 12,854,507 字节 | `0a0ccebfa03a84e291a9eda56434c6b999a823b097b25317f0d385b530545922` | 已签名：`CN=Android Debug`（仓库公开 `keystore/debug.keystore`） |
| Release APK | `apk/release/app-release-unsigned.apk` | 2,013,265 字节 | `f05593666f6203f73bc642aae8740ec95db7b3a4b36e6bc89970cdc210bcf4ac` | **未签名**（本机未提供正式签名环境变量；未回退 debug 签名） |
| R8 Mapping | `mapping/release/mapping.txt` | 37,868,849 字节 | — | 与 release APK 同一构建；同目录另有 `seeds.txt`、`usage.txt`、`configuration.txt`、`resources.txt` |

> 构建产物位于 `.gitignore` 覆盖的 `build/` 目录，不进入 Git 仓库。

## 2. 清单与版本信息（`aapt2 dump badging`）

| 项 | Debug | Release |
| --- | --- | --- |
| package | `xyz.promptvault.app.debug` | `xyz.promptvault.app` |
| versionCode | 5 | 5 |
| versionName | `2.0.0-debug` | `2.0.0` |
| targetSdkVersion | 36 | 36 |
| compileSdkVersion | 36 | 36 |
| 声明权限 | `INTERNET`、`ACCESS_NETWORK_STATE` | `INTERNET`、`ACCESS_NETWORK_STATE` |
| 自动生成权限 | `…DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | 同左 |

## 3. Release 签名与 R8 验证

- **未配置正式签名**：本机未设置 `PROMPTVAULT_RELEASE_STORE_FILE / STORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD`，`app/build.gradle.kts` 中未创建 `release` signingConfig，AGP 输出 `app-release-unsigned.apk`。`apksigner verify --print-certs` 输出 `DOES NOT VERIFY: Missing META-INF/MANIFEST.MF`（确认未签名）。
- **不会误用调试签名**：`signingConfig = signingConfigs.findByName("release")` 为 `null`，release 不会回退到 `debug.keystore`；debug 签名仅限 `applicationIdSuffix = ".debug"` 的调试包，不能作为 `xyz.promptvault.app` 的升级覆盖。
- **R8 已生效**：`minifyReleaseWithR8` 任务执行成功，release APK 体积从 debug 的 ~12.9MB 降到 ~2.0MB；`mapping.txt` 中全部 `xyz.promptvault.app.data.*$$serializer` 保持原名，`seeds.txt` 列出所有序列化器；`BuildConfig`、OkHttp/Okio、Coil、DataStore、Navigation/Compose 由 `proguard-rules.pro` 与应用自带 consumer 规则保留。

## 4. 生成正式签名 Release 的方式

### 本地（推荐发布负责人执行）

```bash
# 1) 生成正式 keystore（只保存在离线/受控位置，绝不提交仓库）
keytool -genkeypair -v -keystore promptvault-release.jks -alias promptvault \
  -keyalg RSA -keysize 4096 -validity 10000

# 2) 环境变量指向该 keystore（Git Bash 示例）
export PROMPTVAULT_RELEASE_STORE_FILE="D:/secure/promptvault-release.jks"
export PROMPTVAULT_RELEASE_STORE_PASSWORD='***'
export PROMPTVAULT_RELEASE_KEY_ALIAS='promptvault'
export PROMPTVAULT_RELEASE_KEY_PASSWORD='***'

cd android && ./gradlew --no-daemon assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk（已签名）
```

### GitHub Actions

在仓库 Settings → Secrets and variables → Actions 配置：`PROMPTVAULT_RELEASE_KEYSTORE_BASE64`（`base64 -w0 promptvault-release.jks`）、`PROMPTVAULT_RELEASE_STORE_PASSWORD`、`PROMPTVAULT_RELEASE_KEY_ALIAS`、`PROMPTVAULT_RELEASE_KEY_PASSWORD`。workflow 的 `Decode release keystore (optional)` 会把 keystore 写到 `$RUNNER_TEMP` 并导出 `PROMPTVAULT_RELEASE_STORE_FILE`，随后 `assembleRelease` 产出已签名 `app-release.apk`，并由 `Verify release APK signing` 步骤用 `apksigner verify --print-certs` 校验；未配置 secrets 时仅输出 `::notice::` 说明产物未签名，不伪造签名。

## 5. 发布前检查

1. 正式包使用与旧版不同的签名：首次安装正式包需卸载 1.2.0 调试包（清本机数据，见 [`DATA_MIGRATION_V2.md`](./DATA_MIGRATION_V2.md) §3）。
2. 在真机完成 [`TEST_REPORT_V2.md`](./TEST_REPORT_V2.md) §5 手测清单后再分发。
3. 保留每次发布的 `mapping.txt` 以便对线上崩溃堆栈做符号化还原（CI 已作为 `promptvault-android-reports` 附件上传 14 天，正式发布请长期归档）。
