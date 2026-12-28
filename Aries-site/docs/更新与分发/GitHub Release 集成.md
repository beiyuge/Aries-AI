# 更新检查与 GitHub Release

Aries AI 从 GitHub Releases 获取发布记录。应用启动时会检查缓存及静默检查间隔。手动检查和版本历史位于「设置 → 关于 Aries」。如果只想安装应用，参见 [APK 下载与安装](./APK%20下载与安装.md)。

## 架构

| 位置 | 职责 |
| --- | --- |
| `flutter_module/lib/features/guides/about.dart` | 当前版本、检查状态、可用更新及反馈入口 |
| `flutter_module/lib/features/guides/releases.dart` | 版本列表、预发布过滤、版本说明、选择下载源 |
| `app` 下的 `AboutViewModel` 和 `UpdateHistoryViewModel` | 比较当前版本、管理加载状态、记录分页位置 |
| `app` 下的 `AboutRoute`、`UpdateHistoryScreen` 和 `ReleaseActions.kt` | 将发布信息投影为当前页面的数据，校验操作并调用系统浏览器或下载管理器 |
| `feature/updates` | 请求 GitHub、处理 Atom 回退、缓存版本、发送通知及下载 APK |
| `core/common` 下的 `VersionComparator` | 比较版本的数字部分 |

## 核心流程

### 启动时静默检查

`MainActivity` 调用 `UpdateStartupCoordinator.silentCheckOnLaunch`。启动时先读取 `UpdateStore`，若缓存版本比当前版本新，优先尝试发出提醒。距上次静默检查达到 6 小时才发起新请求，发起前记录时间。这个间隔由启动动作触发，应用关闭期间不会每 6 小时主动唤醒。

后台检查失败不会打断启动。发现新版本后保存发布快照并尝试通知。缓存包括标签、版本、标题、日期、说明、发布页和公开下载地址。

### 用户手动检查更新

点击「检查更新」调用 `AboutViewModel.checkForUpdates()`。手动检查不受启动时的 6 小时间隔限制。检查期间按钮暂时不可重复提交，Android 在后台查询正式版本并与 `BuildConfig.VERSION_NAME` 比较。

- 发现更高版本时，保存版本信息并在关于页展示说明和下载操作。
- 找到的版本不高于当前版本时，显示「当前已是最新版本」。
- 没有符合条件的条目或网络请求失败时，显示对应提示。用户可以再次检查。

### 更新日志与版本详情

「更新日志」对应 `updateHistory` 路由。`UpdateHistoryViewModel` 每页请求 20 条记录，按版本标签去重。默认隐藏预发布记录，切换「显示预发布版本」只改变本地可见列表。请求进行中改变筛选条件，返回的数据仍会加入已加载列表。

列表过滤后为空时，只要上一批仍有发布记录，就能继续加载更早版本。失败时保留已显示的版本，重试同一页。成功收到空页后停止翻页。

点击「版本说明」时，Android 按当前列表项确定版本标签，Flutter 再显示该版本的正文。返回列表不必重新下载已经加载的记录。

### 多级回退策略

启动检查与手动检查都使用 `fetchLatestReleaseResilient(includePrerelease = false)`。

1. 每次调用 `fetchLatestRelease` 最多扫描 3 页，每页 10 条，返回第一个符合条件的版本。
2. 请求失败时，最多尝试 3 次，前两次失败后的等待间隔分别为 500 毫秒和 1 秒。请求成功但没有符合条件的条目时，直接返回空结果。
3. 请求连续失败时，读取 `releases.atom` 的第一条记录。Atom 路径取不到 API 提供的附件 ID 和预发布字段，会根据标签和约定文件名拼出下载地址。因此需要在原发布页确认具体版本与附件。

更新日志按页直接调用 GitHub API。Atom 只提供一条记录，无法替代完整历史列表，分页失败时由用户选择重试。

## 核心组件详解

### GitHubApiClient 与 ReleaseRepository

仓库和文件名在 `feature/updates/src/main/java/com/ai/phoneagent/updates/UpdateConfig.kt` 中定义。当前读取 [ZG0704666/Aries-AI 的 Releases](https://github.com/ZG0704666/Aries-AI/releases)。

`GitHubApiClient.listReleases` 通过 OkHttp 调用 `GET /repos/{owner}/{repo}/releases`，使用 `page` 和 `per_page` 分页。`ReleaseRepository.fetchReleasePage` 排除草稿，并将 GitHub 返回值转换为 `ReleaseEntry`。

| 字段 | 来源与用途 |
| --- | --- |
| `versionTag`、`version` | 保留原始标签并提取用于比较的版本 |
| `title`、`date`、`body` | 标题、发布日期和版本说明 |
| `isPrerelease` | 控制预发布筛选和页面标记 |
| `releaseUrl` | 原发布页，用于核对版本及附件 |
| `apkUrl`、`apkAssetId` | 优先选择名为 `app-release.apk` 的资产，否则选第一个以 `.apk` 结尾的资产 |

### VersionComparator

比较器忽略 `v` 或 `V` 前缀，按主版本、次版本、修订号和构建号逐段比较数字。构建号优先来自加号后的数字，缺失时取基础版本中的第四个数字。空缺部分按零处理。预发布状态来自 GitHub 的 `prerelease` 字段，不应只靠标签中的 Alpha 或 Beta 字样判断。

### Flutter 与 Android 之间的操作

`GuideFrame` 只携带当前页面所需的数据。列表使用 `GuideHistory` 和不含正文的 `GuideRelease`，关于页的可用更新与独立详情页包含正文。Flutter 完成绘制后回报版本号。

下载、打开发布页和查看说明使用 `GuideAction`。Android 会拒绝旧页面发来的操作、缺失或越界的列表索引，以及无法对应到当前发布记录的下载源。页面刷新后，已经展开的下载源选择会收起，避免在不同版本之间误选。

### 下载与镜像

常规构建使用 `ReleaseUiUtil.mirroredDownloadOptions` 生成下载源名称和链接。GitHub Release 资产通常有「官方直连」和「镜像加速」。页面只接收名称，选定后由 Android 打开外部链接。当前页面不发起镜像测速请求。详见 [下载和安装步骤](./APK%20下载与安装.md)。

## 配置选项

公开构建的 `GITHUB_TOKEN` 默认为空。仅在本地调试需要时，`feature/updates/build.gradle.kts` 才会把 `local.properties` 中的 `github.token` 注入调试构建。令牌会进入该调试包，请勿提交凭据或分发带令牌的调试 APK。

使用令牌且有资产 ID 时，下载管理器可通过 GitHub 的发布资产接口获取文件。应用签名密钥和 GitHub API 令牌分别用于验证 Android 包身份和授权网络请求，二者不能互换。

官网的发布数据由站点构建流程生成。安装包内的更新检查独立请求 GitHub，官网缓存不会参与应用内版本比较。参见 [版本发布与遥测](./版本发布说明.md)。

## 更新通知

`UpdateNotificationUtil` 使用低优先级的 `update_channel` 渠道。Android 13 及以上若未授予通知权限，应用会尝试用短提示告知有更新。成功发出通知后，`UpdateStore` 才会记录最近提醒过的版本标签。

点击通知可打开 Aries 主界面。要查看完整说明和下载选项，请进入「设置 → 关于 Aries」，点「检查更新」或「更新日志」。
