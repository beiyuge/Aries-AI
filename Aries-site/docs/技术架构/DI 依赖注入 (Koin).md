# Android 依赖注入与任务作用域

`AriesAgentApp.onCreate()` 启动 Koin，加载 `appModule`、`dataModule`、`networkModule` 和 `uiModule`。绑定清单位于 `app/src/main/java/com/ai/phoneagent/di/`。Rust 工具目录和 Flutter 界面分别由各自的运行时管理。

## Android 宿主的四个模块

| 模块 | 主要对象 | 用途 |
|---|---|---|
| `appModule` | `AutomationRuntime`、`AutomationOverlay`、`AutomationLiveNotification`、`ScreenshotOverlayGuard` | 维持进程内的一份运行状态，协调任务通知和悬浮窗 |
| `appModule` | `AutomationDispatchAuthenticator`、`AppPackageManager`、`InputHelper`、`ShizukuVirtualDisplayEngine` | 校验指令来源，解析已安装应用，访问输入和虚拟屏能力 |
| `appModule` | `AppState`、`AriesOidcAuthManager`、`ReleaseRepository`、`LocalMnnInferenceEngine`、`ModelScopeModelDownloader`、`TelemetryHeartbeatManager` | 账号、更新、本地模型和统计 |
| `dataModule` | `AriesDatabase`、会话 DAO、`SecretStore` 和各偏好仓储 | 读写会话、加密凭据、界面偏好、自动化配置和结果 |
| `networkModule` | `OkHttpClient`、`AutoGlmClient`、`AriesApiClient` | 连接复用、账号登录和模型请求 |
| `uiModule` | `ChatViewModel`、`AutomationViewModel`、`SettingsViewModel`、`AppearanceViewModel`、`AboutViewModel`、`UpdateHistoryViewModel` | 为活动或导航页面提供界面状态 |

## 为什么要区分进程和单次任务

`AutomationRuntime` 在整个进程中协调任务占用与设置写入。外部启动参数由 `HomeRouter` 校验后交给 `AutomationViewModel`，页面和悬浮窗使用同一份任务快照。关闭一个 Flutter 页面不会另建一份执行循环。

`AppPreferencesRepository` 持有 `ProviderVault`。聊天和自动化在发起请求时读取同一来源的配置，并按精确版本获取已选密钥。`SettingsViewModel` 持有当前目录请求，避免多个页面共享旧的模型列表。

`NativeAgent.run` 的每次调用拥有独立的 Rust 会话。每轮交换都核对 `runId` 和序号。`AutomationToolClient` 只为当前任务保留协议协商与模型续传状态。点开任务通知只会显示当前任务的详情，切换页面不会重启任务。

`SettingsRoute` 从 `AutomationRuntime` 读取自动化偏好，连同当前可编辑状态发送给 Flutter。保存设置时同时校验页面版本、偏好值和任务状态。用于任务确认的标识与页面版本属于不同协议，不能互换。详见[设置界面](../UI%20组件与设计系统/设置界面体系.md)。

## 修改绑定

1. 将 Android 对象注册到对应模块。需要共享可变状态的资源用 `single`，界面状态用 `viewModel`。新增模型工具时，先修改 [Rust 工具目录](../AI%20工具框架/工具系统架构.md)，再按需增加宿主能力。
2. 检查对象持有的生命周期。不要让进程级单例长期持有已销毁的 Activity、Fragment、Flutter 引擎或无障碍节点。
3. 先运行 `python3 scripts/build_android.py --check`，再运行 `bash gradlew :app:testDebugUnitTest --tests "com.ai.phoneagent.di.*"`。重点检查 `DependencyInjectionContractTest`、`KoinModuleCheckTest`、`KoinScopeTest` 和 `StatefulSingletonScopeTest`。
