# 偏好设置仓储 (Preferences)

Android 使用 Preferences DataStore 保存小型配置，Room 管理会话。Flutter 页面接收当前界面所需的状态快照。配置变更由对应的 Android 仓储和 Rust 校验逻辑处理。

## 数据分布

| DataStore 名称 | 读写入口 | 内容 |
| --- | --- | --- |
| `app_preferences` | `AppPreferencesRepository` | 主题、阅读、协议同意、引导和本地模型下载状态 |
| `app_secrets` | `AppPreferencesRepository`、`ProviderVault` | 提供商目录、密钥密文、连接检测结果和账号凭据 |
| `app_prefs` | `AppPreferencesRepository` | 仅用于搬迁旧版本混合存储 |
| `main_ui_preferences` | `MainUiPreferencesRepository` | 活跃会话、纯文本模式和思考默认展开状态 |
| `virtual_display_config` | `VirtualDisplayConfigRepository` | 虚拟屏分辨率、DPI、操作确认、任务卡自动启动、主对话工具和思考强度 |
| `automation_results` | `AutomationResultsRepository` | 最近一次任务运行标识、目标、结果和摘要 |
| `telemetry_prefs` | `TelemetryPreferencesRepository` | 遥测相关设置 |

`AutomationSettings.autoStart` 沿用 `auto_approve_automation` 存储键，保留原有开关值。它控制主对话中任务卡的启动，不代表用户已批准具体操作。审批档位单独存放在 `rust_preview_level`。临时审批编号、用户与提议的授权关联不会写入偏好设置。

## 从旧版本迁移

首次启动时，仓储先将旧混合配置拆分到普通和敏感存储。已经存在的新值优先。完成写入后，旧存储只移除自读取快照以来没有被其他写入改变的条目。历史明文凭据通过 `SecretStore` 加密，遇到密钥服务不可用时不覆盖原值。公开读写等待本次启动的迁移过程结束。

`ProviderVault.migrate` 首次生成 `provider_registry_v1` 时，给旧共享密钥与独立自动化密钥分配不同的 ID，并绑定到升级时对应的服务。旧托管账号使用共享密钥且没有单独凭据时，将其移入托管账号专用槽。缺少有效自定义地址时保留原条目，禁止自动改用其他服务。

从 `alpha` 升级时，已有的 AI Ping API 密钥只绑定到 `https://aiping.cn/api/v1/`。聊天模型和自动化模型经校验、去重后进入已启用列表，优先使用原聊天模型。旧网页登录令牌和账号展示信息不再保留。已装过早期预览版的用户也会在启动时清理普通偏好中的遗留凭据，补入缺少的提供商，同时保持当前选择。此操作仅修复本机存储，无法撤回之前可能生成的备份。

## 保存多把密钥

`ProviderBook` 保存配置版本、所选提供商和服务列表。每个服务有自己的地址、模型 ID、密钥备注列表和活动密钥 ID。密钥原文不进入这个对象。

1. 页面提交当前帧版本和待编辑项。原有密钥的输入框为空时只改备注。
2. Android 为新密钥生成独立 ID，Rust 校验名称、归属、地址锁定和选择关系。
3. Android 用 Keystore 支持的 AES-GCM 存储器加密新值。一次 DataStore 编辑同时更新元数据与密文，清理被替换或移除条目的连接检查结果。
4. 提交前再次读取当前记录。若另一个操作已经修改这一版配置，拒绝写入。请求获取密钥时也会对照 `ChatProfile`，防止旧请求使用新账号。

检测结果与服务、地址、所选密钥和模型匹配后才可复用。旧检查请求晚到时不能把替换后的密钥误标为可用。自动探测目录属于页面状态，离开或切换服务时清除。

## 备份和测试

`backup_rules.xml` 与 `data_extraction_rules.xml` 排除敏感 DataStore 和旧混合存储。不要把 API Key、认证头或完整配置写入日志、截图、测试夹具和反馈模板。卸载或更换设备前确认仍然能从服务商重新获取凭据。

- `AppPreferencesSecretsTest` 验证真实 DataStore 的拆分、迁移与加密。
- `ProviderVaultTest` 验证多密钥隔离、替换、删除、过期提交与旧地址缺失。
- `ModelDirectoryTest` 验证模型列表请求、鉴权、响应大小与错误分类。
- `ProviderDeviceTest` 在模拟器内使用临时数据和测试服务，贯通 Android Keystore、JNI 和 Flutter 页面。

参见[会话存储与仓储](./会话存储与仓储.md)及[多模型接入与本地推理](../多模型接入/多模型接入总览.md)。
