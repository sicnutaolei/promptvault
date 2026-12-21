# 数据迁移说明 · PromptVault v2.0

> 范围：Android 2.0.0（versionCode 5）升级与回退；服务端本次**无数据库结构变更**。
> 结论先行：**服务端数据零迁移**；Android 端只涉及本机 DataStore 中 token 的加密迁移与一个旧字段补全，升级不丢草稿/服务器/登录态。

## 1. 服务端（NAS / Docker）

| 项 | 结论 |
| --- | --- |
| 数据库表结构 | **无变化**：未新增/删除表、列、索引；复用既有 `collections`、`collection_prompts`、`prompts`、`prompt_images`、`tags` 等表 |
| 迁移脚本 | 无需执行 |
| 历史数据 | 现有提示词、图片、收藏夹、管理员密码、`site_settings` 保持原样 |
| 文件目录 | 继续使用 `/data/uploads/original`、`/data/uploads/thumb`；v1 上传写入同一目录，命名规则 `original/<uuid>.webp`、`thumb/<uuid>.webp` |
| 备份 | 现有自动备份/离线备份脚本格式不变（`app.db` + `uploads/*` + `manifest.json`），恢复流程不变 |
| 回退 | 旧服务端镜像不认识新 v1 路由时：Android 仍可浏览/登录/编辑，只是 meta 不含 `v1Uploads`/`v1Collections`/`promptPatch`/`imagePaths`，对应入口隐藏（见 `docs/API_CONTRACT_V2.md` §7） |

> 本次未触碰任何 NAS 生产配置或数据；服务端改动只在本地仓库与临时 `DATA_DIR` 上验证。

## 2. Android 本机数据：升级（1.2.0 / 更早 → 2.0.0）

### 2.1 服务器列表与 token 加密迁移

- 存储位置不变：Preferences DataStore 文件 `servers`（应用私有目录 `files/datastore/servers.preferences_pb`），Key 仍为 `snapshot`，JSON 布局不变；仅 `token` 字段值变化。
- 加密方式：Android Keystore AES-256-GCM，密钥别名 `promptvault_token_key_v1`（不可导出，不随数据目录落盘）。
- 密文格式：`enc:v1:` + Base64(`[1 字节 IV 长度][IV][密文+认证标签]`)，Base64 `NO_WRAP`。
- 升级后首次启动（`ServerStore` 初始化 `migrateIfNeeded()`）：

| 读到的情况 | 处理 | 用户感知 |
| --- | --- | --- |
| `token` 为旧版明文 | 本次照常使用；立即用 Keystore 加密并原地写回同一 Key | 无需重新登录，服务器列表、当前激活服务器不变 |
| `token` 已是 `enc:v1:` 且可解密 | 解密供本次使用；不重复写盘 | 无感 |
| `token` 为 `enc:v1:` 但解密失败（密钥失效/数据损坏/换机恢复） | 仅把**该服务器** token 置空，写回；其他服务器不受影响 | 该服务器回到未登录状态，重新登录即可 |
| 旧记录缺少 `allowInsecureHttp` 且 `baseUrl` 为 `http://` | 迁移为 `allowInsecureHttp=true`（沿用旧版本已授权的明文访问） | 存量局域网 HTTP 服务器升级后仍可连接 |
| 旧记录缺少 `allowInsecureHttp` 且 `baseUrl` 为 `https://` | 迁移为 `allowInsecureHttp=false` | 无变化 |
| 极端失败（Keystore 整体不可用，无法加密写回） | 兜底把全部 token 清空后写回，保留服务器列表 | 各服务器需重新登录一次；不保留明文落盘 |

- 兼容旧版本回退：若从 2.0 回退安装 1.2.0 且保留数据，旧版会把 `enc:v1:...` 当普通字符串发送，服务端返回 401 → 旧版按未登录处理；重新登录后旧版会以明文覆盖写回（属于回退降级，建议不要长期停留在旧版）。应用未开启系统备份（`allowBackup=false`），不会把密文或明文随云备份跨设备传播。

### 2.2 新增本机数据（不迁移、随用随建）

全部保存在 `files/datastore/local_data.preferences_pb`（Preferences DataStore，未引入 Room）：

| Key 模式 | 内容 | 上限 / 清理 |
| --- | --- | --- |
| `draft:<serverId>:<key>`（`key` 为 `new` 或 `prompt-<id>`） | 编辑器草稿：`PromptDraft`、已上传图片引用、待上传队列（失败时含 error）、`dirty` | 保存/删除成功才删除；每个「服务器 + 新建/某条提示词」独立 |
| `recent:<serverId>` | 最近浏览摘要（最多 30 条，打开详情即记录） | 首页可「清空」当前服务器最近浏览；移除服务器时一并删除 |
| `filesDir/share_inbox/` | 系统分享进入的图片临时副本（最多 10 张，24 小时前自动清理） | 路由入队后拷贝为上传临时文件；`onCreate` 清理过期文件 |
| `filesDir/upload_queue/<serverId>/` | 编辑器压缩后的待上传 WebP 临时文件 | 上传成功/移除待上传项/删除提示词后删除；移除服务器时整目录删除 |
| Coil 图片缓存 | 封面/缩略图磁盘缓存（约 100MB，由 Coil 管理） | 设置页「清理图片缓存」手动清理，不影响草稿/最近浏览/登录态 |

### 2.3 服务器增删的本地数据范围

| 操作 | 影响 |
| --- | --- |
| 删除服务器 | 调用 `LocalDataStore.clearServer(serverId)`：删除该服务器的草稿键、最近浏览键、待上传临时目录，并停止相关界面；**不影响该服务器上的任何远端数据**，也不影响其他服务器的本地数据 |
| 切换当前服务器 | 各服务器登录态、草稿、最近浏览按 `serverId` 完全隔离；编辑会话创建时固定 `serverId`，切换服务器不影响正在编辑的目标 |
| 401 / token 失效 | 只清对应服务器的 token/过期时间，草稿、最近浏览和待上传队列保留，重新登录后可重试上传/保存 |

## 3. 回退与排障

| 场景 | 处理 |
| --- | --- |
| 升级后某服务器显示未登录 | 属于预期（token 过期/指纹变化/解密失败），重新输入密码登录即可；草稿与最近浏览仍在 |
| 从旧备份恢复 Android 数据 | 旧明文服务器快照会在下次启动自动重新加密；无需手工操作 |
| 需要彻底重置本机数据 | 系统「清除应用数据」或卸载重装；不会影响远端服务器数据 |
| 正式签名首装 | 正式 release 签名的包不能覆盖安装公开 debug 签名（含 1.2.0 调试包），首次需卸载；**卸载会清本机草稿/登录态**，请先在编辑器确认无未保存草稿，或之后重新登录 |

## 4. 验证记录

- 服务端：`npm run typecheck`、`next build`、`npm run test:api`（8/8，通过临时 `DATA_DIR` 与临时上传目录运行，未读写生产数据）。
- Android 迁移逻辑单测（`PureLogicTest`）：密文不含明文且可往返、旧明文自动迁移、旧 `http://` 补 `allowInsecureHttp=true`、损坏密文仅清对应服务器、全部解密失败时清空所有 token。
