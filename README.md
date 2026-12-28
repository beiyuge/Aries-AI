<div align="center">

<img src="logo.png" width="140" alt="Aries AI">

# Aries AI

**开源 Android AI 自动化引擎**

当前开发版本为 **2.0.0 Alpha**（versionCode 21）。本页描述 `xuanyu/flutter-rust-preview` 分支，[上游发布版](https://github.com/ZG0704666/Aries-AI/releases) 的功能可能不同。

用自然语言描述目标，让 AI 理解手机界面、规划步骤并执行操作。

[![License](https://img.shields.io/badge/License-AGPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2011+-green.svg)](#-快速开始)
[![Flutter](https://img.shields.io/badge/Flutter-3.44.0-02569B)](./flutter_module/pubspec.yaml)
[![Rust](https://img.shields.io/badge/Rust-1.100.1-B34B22)](./rust/rust-toolchain.toml)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-purple.svg)](./gradle/libs.versions.toml)
[![Stars](https://img.shields.io/github/stars/ZG0704666/Aries-AI?style=social)](https://github.com/ZG0704666/Aries-AI)

[快速开始](#-快速开始) • [核心特性](#-核心特性) • [技术文档](./Aries-site/docs/TECHNICAL_OVERVIEW.md) • [FAQ](./Aries-site/docs/常见问题与支持/FAQ%20常见问题.md)

</div>

---

## 🎯 项目简介

Aries AI 是一个开源的 Android UI 自动化引擎，通过接入大语言模型，让 AI 理解屏幕内容并自动执行复杂任务。

**核心亮点**：
- 🖥️ **虚拟屏自动化**：通过独立显示、焦点管理与定向输入，减少后台任务对主屏操作的干扰
- ⚡ **自动执行** 根据任务和已授予的权限选择操作方式。单次闹钟可直接交给系统时钟，无需配置模型。
- 🔓 **完全开源**：代码透明，可自由定制和扩展
- 🔌 **模型提供商** 支持多个兼容服务，每个服务可加密保存多把 API Key，切换后自动获取当前账号可见的模型。
- 🎙️ **对话与语音**：支持流式回复、会话历史、附件输入与 sherpa-onnx（X-ASR-zh-en）离线语音识别

**适用场景**：跨应用信息查询、重复界面操作、预订流程辅助和应用测试。任务完成情况取决于模型能力、目标应用和设备环境。

---

## ✨ 核心特性

### 虚拟屏与输入控制

需要继续使用主屏时，可以说「在后台打开日历，查看本周安排」。模型通过 `background=true` 选择独立显示屏，`false` 选择主屏。Rust 在第一次读屏之前固定选择。无法建立隔离时，任务会提示原因，不会自动转到主屏继续输入。

| 特性 | 说明 |
|------|------|
| **虚拟屏焦点管理** | 使用焦点恢复与定向输入机制；实际隔离效果取决于设备和系统能力 |
| **OpenGL 分发** | 同时支持截图和预览，无需切换 Surface |
| **截图检测** | 检测并等待非黑帧，降低空白画面对模型判断的影响 |
| **输入法协调** | 配合输入法策略与焦点恢复机制，处理部分设备上的输入冲突 |

> 虚拟屏隔离和输入定向能力依赖 Android 版本、ROM、Shizuku 授权及设备实现；请以目标设备上的实际验证为准。

### 执行与对话体验

| 能力 | 实现方式 |
|------|----------|
| 截图处理 | 支持压缩、缓存与节流，减少重复采集与传输 |
| 流式响应 | 主对话增量显示正文和思考。模型通过 `run_automation` 委托手机操作，任务结束后在原会话总结结果。 |
| 状态采集 | 结合截图和 UI 状态，为模型提供当前页面上下文 |
| 输入执行 | 普通界面任务需要无障碍服务，已授权的 Shizuku 可辅助输入。明确要求后台操作的任务只使用隔离屏幕。 |
| 对话管理 | 保存会话历史，支持 Markdown、代码块和附件展示 |
| 离线语音 | 通过 sherpa-onnx（X-ASR-zh-en 模型，自带标点）在设备端识别语音，需要准备语音模型 |

实际响应时间受设备性能、画面内容、模型服务和网络影响；此处列出实现能力，不作为速度或成功率基准。

### 模型提供商与密钥

打开「设置 → 模型与 API」，选中「智谱官方」或点「添加提供商」。支持 DeepSeek、OpenAI、阿里云百炼、硅基流动模板，也可以填写兼容 OpenAI Chat Completions 的地址。

1. 在当前提供商内添加密钥并填写用途备注。点按备注可切换账号，勾选项用于新请求。
2. 点「选择模型」搜索目录。接口不提供目录时，可以「手动填写」模型 ID。
3. 点「测试连接」。有多个模型时先选择要测试的模型，本次选择不改变当前模型。测试只发送一次简短请求，可能产生费用。自动探测只请求 `GET /models`。

切换服务或密钥会重新获取目录。各服务单独保存模型，密钥保存在本机，失败时不会换用其他账号。详见[密钥管理和迁移说明](./Aries-site/docs/快速开始/API%20Key%20与模型配置.md)。

| 模式 | 配置方式 | 适用场景 |
|------|----------|----------|
| 智谱官方及自定义提供商 | 选择服务、当前密钥和模型 ID | 云端模型或自部署兼容服务 |
| Aries API | 登录 Aries 账号并使用平台提供的模型 | 使用集成的账号与模型配置流程 |
| 本地 MNN | 下载模型文件并检查就绪状态 | 在设备端运行模型，当前预置为 Qwen3.5-9B MNN |

接口兼容不等于能力一致：屏幕理解需要模型支持图像输入，工具调用也取决于服务端实现。原生 Claude、Gemini 等接口不能仅凭修改模型名直接接入，需使用兼容端点或适配服务。本地模型首次下载需要网络，运行效果取决于设备内存和 native 运行环境。

详见 [多模型接入与本地推理](./Aries-site/docs/多模型接入/多模型接入总览.md) 和 [语音输入](./Aries-site/docs/对话系统/输入栏与语音波形.md)。

---

## 🚀 快速开始

### 用户安装

**系统要求**为 Android 11（API 30）及以上，支持 `arm64-v8a` 与 `x86_64`。本地 MNN 推理仅支持 ARM64。

1. **安装预览版** 登录 GitHub，打开[专用打包工作流](https://github.com/beiyuge/Aries-AI/actions/workflows/build-on-demand.yml?query=branch%3Aci%2Fbuild)，选择源分支为 `xuanyu/flutter-rust-preview` 的成功构建。签名作业通过后，可以在摘要下载 `Aries-AI-preview.apk`，产物保留 7 天。预览包使用预编译的 Flutter 模块。覆盖安装前请比对[预览签名](Aries-site/docs/开发规范与工具/构建脚本与工具链.md#配置预览签名)。[专用构建 #13](https://github.com/beiyuge/Aries-AI/actions/runs/49814325656) 使用固定证书，和早期调试包的签名不同。
2. **试用单次闹钟** 在首页直接输入「定个闹钟」，填入 `0730`，核对日期和时间后点「设置闹钟」。也可以先输入「定个早上七点半的闹钟」，再确认预填时间。有可用的悬浮窗时可在卡片上操作，否则使用应用内对话框。这个流程无需模型、无障碍或 Shizuku。系统时钟是否实际保存了闹钟，请在时钟应用中核实。
3. **使用跨应用自动化** 在「设置 → 模型与 API」配置可用模型，再到「设置 → 系统权限」检查无障碍连接。希望在后台完成任务时，还需要连接并授权 [Shizuku](https://shizuku.rikka.app/)。按需授予悬浮窗、麦克风或通知权限。

### 执行时如何确认

主助手委托的跨应用操作在原对话显示任务卡。可以点卡片或通知打开详情，在「执行记录」里查看和复制记录。任务结束后，原模型收到状态、步数和简短结果。原始设备日志和截图不会随任务卡回传。任务执行期间，自动化偏好保持只读。

点悬浮窗标题可展开或收起，拖动标题可移动。需要确认时，卡片会自动展开。可以直接点「允许一次」或「拒绝并停止」，也能补充信息、暂停、继续和核实结果。没有悬浮窗时可在任务页处理。

在「设置 → 自动化偏好 → 操作确认方式」选择档位。默认「均衡」会询问修改操作。「谨慎」还会在首次进入敏感应用前询问。「便捷」允许在普通输入框中直接编辑。

**智能** 需单独启用。独立审批助手用你当前的自动化模型核对本轮原话与具体提议。可打开「审批通过后自动启动」，也可在审批时点「改为手动确认」。关闭自动启动后仍可在执行中逐项审批。审批会额外调用模型，使用云端模型时可能产生费用。发送、删除、付款、隐私授权和无法核实的操作仍由你处理。

**完全** 需要主动启用。后续任务可以直接发送消息、提交订单、确认交易和删除内容，可能产生费用或无法撤销。使用云端模型时也可能发送私密应用的界面内容。只对可信指令和模型使用。明确时间的单次闹钟也会直接提交。缺少时间、系统权限、密码、验证码和结果不明的步骤仍需要本人处理。任务结束后可以随时切回「均衡」。

### 开发者构建

```bash
# 克隆仓库
git clone --branch xuanyu/flutter-rust-preview https://github.com/beiyuge/Aries-AI.git
cd Aries-AI

# 首次构建以及修改 Rust、Flutter 或 Pigeon 后，先生成两端产物
python3 scripts/build_android.py --check
bash gradlew assembleDebug
```

仓库无子模块。离线语音模型不入库（约 128MB）：按 `app/src/main/assets/sherpa-models/README.md` 放置 X-ASR 模型后再使用语音功能，或直接使用 CI 产出的 APK（构建时已自动下载模型）。Windows PowerShell 使用 `./gradlew.bat` 替代 `./gradlew`。

| 项目 | 当前配置 |
|------|----------|
| JDK | Flutter 使用 JDK 17，Gradle 守护进程使用 JDK 25 |
| Android SDK | compileSdk 37 / targetSdk 36，minSdk 30 |
| Build Tools | CI 安装 37.0.0 |
| Gradle / AGP | Wrapper 9.4.1 / AGP 9.2.1 |
| Kotlin | 2.4.10，应用模块 Java / Kotlin 字节码目标为 17 |
| 语音库 | sherpa-onnx 预编译 `.so` 随 APK 打包，语音库不需本地编译 |
| 任务引擎和界面 | Flutter 3.44.0、Rust 1.100.1、cargo-ndk 4.1.2、NDK 28.2.13676358、SDK 36 和 Python 3 |
| ABI / 应用 ID | `arm64-v8a`、`x86_64` / `com.ai.phoneagent` |

本分支使用 Rust 处理任务循环、对话协议、屏幕工具与提供商配置。Flutter 负责对话、历史、任务、设置、引导和更新等页面，使用 Material 3 Expressive 组件。Android 保留原有顶部导航、悬浮窗、权限、无障碍、系统时钟、文件和密钥存储。

配置 Android SDK 路径后构建，Debug APK 输出为 `app/build/outputs/apk/debug/app-debug.apk`。上述版本来自 [应用构建配置](./app/build.gradle.kts)、[依赖版本目录](./gradle/libs.versions.toml) 和 [CI 工作流](./.github/workflows/ci.yml)。

详细构建指南请查看 [BUILDING.md](./Aries-site/docs/BUILDING.md)

---

## 📖 使用说明

<a id="三种使用方式"></a>

### 直接描述任务

| 输入 | 接下来会发生什么 |
|---|---|
| 定个闹钟 | 先补时间并确认，只提交一次。 |
| 设置明天早上七点半的闹钟 | 预填 `07:30`，检查下一次响铃是否在明天。日期不符时不会提交。 |
| 打开日历，查看本周安排 | 自动选择已授权的操作方式。读取私密信息时可能需要确认。 |
| 在后台打开日历，查看本周安排 | 在隔离屏幕内运行。权限或设备能力不足时会提示原因。 |

**闹钟范围** 在线对话可把单次闹钟交给自动化子 Agent。使用本地模型或未配置在线密钥时，单独发送不带附件的单次创建指令，也可离线打开系统闹钟入口。系统接口只表达下一次响铃。今天上午 6 点发出「明天早上 7 点半」时，下一次 7 点半仍是今天，请在时钟应用中指定日期。重复、取消、修改或多步任务不走快捷入口。

**遇到页面刷新** 界面任务会在窗口切换时短暂等候，再定位控件。能识别目标控件时，旁边时钟跳秒通常不会打断操作。若目标或焦点确实改变，原确认会失效。只有坐标或截图可用时，画面变化仍可能需要重新定位。

**遇到操作失败** 尚未发送的动作可以重新规划。可能已经生效的动作不会因超时而自动重发。看到核实提示时先检查目标应用，避免重复提交。首页自动启动开关只决定任务卡如何启动。关掉它后，智能档仍可核对执行中的低风险操作。

### 首页与会话

- 直接在同一输入框提问或委托操作。主助手可以同时请求读取和自动化，手机任务按顺序执行。指定应用的查看任务返回摘录后，同一批只允许接着查看其他指定应用，后续通用操作会标记为未执行。正文里的代码、示例和历史标记都不能启动设备操作。
- 只想看看某个应用的首页推荐时，可以说「打开美团看看首页有哪些吃的」。任务卡标明只查看时，子 Agent 只能打开指定应用并读取内容。「已读取页面文字」显示设备摘录，「模型报告已完成」表示模型自行总结。
- 主助手可以查时间。在「设置 → 自动化偏好 → 主对话工具」管理网页获取、提供商搜索和 Shizuku 系统查询。只有完全档且已连接并获授权时才能查询显示参数、电池或 Android 版本。
- 点「思考」在原工具栏内选择 `minimal`、`low`、`medium`、`high`、`xhigh`、`max`、`ultra`。新值应用于下一次在线对话和自动化请求。部分服务会合并相邻档位或只支持开关。本地模型不显示强度选择。
- 切换会话时，未发送的文字和附件跟随原会话。它们只在本次使用期间保留。历史页支持按标题或摘要搜索，删除前需要确认。
- [首页模块说明](./Aries-site/docs/对话系统/对话历史与会话管理.md) 列出了 Flutter、Rust 和 Android 各自的入口。

### 按提交核对迁移进度

GitHub 首页按默认分支统计语言。核对预览分支时，可以用 [GitHub Linguist](https://github.com/github-linguist/linguist) 直接读取指定提交。下表用 Linguist 9.8.2 复算，百分比的分母包含站点等仓库中全部计入统计的代码。表中只列出迁移涉及的三种语言。

| 预览分支提交 | Kotlin | Rust | Dart |
| --- | ---: | ---: | ---: |
| `988748b` 迁移前 | 80.75% | 0% | 0% |
| `34079eb` 任务主循环及思考强度 | 72.90% | 7.85% | 1.21% |
| `a54be58` 任务设置、闹钟和模型协议 | 67.36% | 10.63% | 2.28% |
| `c8faf9e` 首页输入、历史、闹钟确认与对话解析 | 63.58% | 11.25% | 5.04% |
| `5bb78fc` 对话、设置、引导、提供商与模型目录 | 51.41% | 12.97% | 14.35% |
| `0d69b11` 任务直达和设置页整合 | 51.44% | 13.06% | 14.08% |
| `28de715` 闹钟编辑器焦点恢复 | 51.57% | 13.03% | 14.03% |
| `61095df` 统一对话入口、子助手与多工具调用 | 49.42% | 14.96% | 14.95% |
| `1bc1851` 动态推荐页摘录与任务恢复 | 48.81% | 16.23% | 14.71% |
| `db4ddfe` 入口决策、连续查看与 Flutter 任务卡 | 48.59% | 16.65% | 14.72% |

从 `19aae13` 到 `61095df`，[MainActivity.kt](./app/src/main/java/com/ai/phoneagent/MainActivity.kt) 从 4,339 行减到 91 行。排除 Pigeon 生成接口后，Android 主源码中的 Kotlin 净减 19,753 行。Flutter 接管对话、设置、任务和引导页面，Rust 负责工具调用、对话协议、提供商编辑规则和目录解析。Android 继续管理系统授权、原生顶栏、设备输入、文件、密钥和悬浮窗。

单独比较 `28de715` 和 `61095df` 的三端主源码，Kotlin 净减 39,653 字节，Dart 增加 27,244 字节，Rust 增加 66,756 字节。在这三部分中，Kotlin 占 62.48%，Dart 占 17.58%，Rust 占 19.94%。下方脚本可以复核这组数据。

从 `1bc1851` 到 `db4ddfe`，排除生成接口后 Android 主源码净减 130 行（5,362 字节）。三端主源码按字节计算，Kotlin 占 60.53%，Dart 占 17.24%，Rust 占 22.23%。包含测试和生成接口的全部 Kotlin 文件增加了 10,037 字节。可以按[实际调用链](./Aries-site/docs/TECHNICAL_OVERVIEW.md)检查各端的职责与验证范围。

```bash
github-linguist . --rev 34079eb
github-linguist . --rev HEAD
```

若要单独查看 Android 主源码的变化，只需 Python 3 和包含对应提交历史的 Git 仓库。

```bash
python3 scripts/migration_stats.py 988748b HEAD
python3 scripts/migration_stats.py 28de715 61095df
python3 scripts/migration_stats.py 1bc1851 db4ddfe
```

可将 `988748b` 换成任一基准提交。前三行按 Android 主源码、Flutter 的 `lib/` 和 Rust 各 crate 的 `src/` 统计字节数，排除 Pigeon 生成的接口。Rust 内联测试随源码统计。后三行列出包含测试与生成文件的全仓库扩展名总量。GitHub Linguist 另有分类规则。移植逻辑和清理废弃实现都会改变代码量，功能覆盖请结合测试结果判断。

### 开发集成

[Rust 入口](./rust/crates/aries-agent/src/entry.rs) 选择闹钟或界面流程，Android 的 `ExecutionPlan` 绑定日期并检查设备权限。界面任务由 [Rust 主循环](./rust/crates/aries-agent/src/runtime.rs) 选屏、请求观察和模型决策、校验动作、处理确认与回执，并决定下一步。`AndroidTaskHost` 每次执行一项请求，Flutter 任务页与原生悬浮窗共用同一条确认记录。

- [Agent 主循环](./Aries-site/docs/自动化引擎/自动化%20Agent%20主循环.md)：任务调度、模型请求与动作执行。
- [Agent 数据模型与状态](./Aries-site/docs/自动化引擎/Agent%20数据模型与状态.md)：执行步数、截图、重试和流式响应配置。
- [依赖注入](./Aries-site/docs/技术架构/DI%20依赖注入%20(Koin).md)：组件创建与依赖关系。

---

## 🏗️ 技术架构

```
┌─────────────────────────────────────────────────────────┐
│                      Aries AI                            │
├─────────────────────────────────────────────────────────┤
│  UI 层 → 控制层 → 核心引擎层 → 模型接入层               │
│                                                          │
│  虚拟屏隔离层（核心技术）：                              │
│  ├─ VirtualDisplayController（统一入口）                │
│  ├─ ShizukuVirtualDisplayEngine（核心引擎）             │
│  ├─ VdGlFrameDispatcher（OpenGL 分发）                  │
│  └─ InputHelper（输入注入）                              │
│                                                          │
│  系统服务层：无障碍服务 + Shizuku 权限管理              │
└─────────────────────────────────────────────────────────┘
```

**核心技术**：
- 虚拟屏焦点管理与定向输入（行为依赖设备和系统兼容性）
- OpenGL 分发架构（同时支持截图和预览）
- 智能截图策略（自动等待非黑帧）
- 输入法策略与焦点恢复（缓解输入冲突）
- 按系统能力适配虚拟屏创建和输入路径（兼容性需实机验证）

> 📚 **详细技术文档**：[TECHNICAL_OVERVIEW.md](./Aries-site/docs/TECHNICAL_OVERVIEW.md)

---

## 🛠️ 开发指南

### 项目结构

```text
Aries-AI/
├── app/                       # Android 应用、Agent、模型接入与 native 组件
├── core/
│   ├── common/                # 通用能力
│   ├── designsystem/          # 设计系统
│   ├── prompt/                # 提示词模块
│   └── shizuku/               # Shizuku 集成
├── feature/
│   └── updates/               # 更新模块
├── flutter_module/            # 对话、任务、设置、引导和更新页面与 Pigeon 协议
├── rust/                      # 任务引擎、聊天协议、提供商注册表、工具及 JNI
├── Aries-site/                # 官网与文档中心
│   └── docs/                  # 中文分类文档与英文兼容入口
├── .github/workflows/         # CI 工作流
└── settings.gradle.kts        # 模块与依赖仓库配置
```

### 开发文档

| 文档 | 说明 |
|------|------|
| [文档中心](https://docs.aries-agent.com/) | 在线技术文档（按主题分类，含全文搜索） |
| [BUILDING.md](./Aries-site/docs/BUILDING.md) | 环境配置、依赖安装、编译运行 |
| [代码规范](./Aries-site/docs/开发规范与工具/代码规范%20(CODING_STANDARDS).md) | 代码规范、命名规则、注释要求 |
| [Git 工作流](./Aries-site/docs/开发规范与工具/Git%20工作流.md) | Git 使用规范、分支管理、提交规范 |
| [TECHNICAL_OVERVIEW.md](./Aries-site/docs/TECHNICAL_OVERVIEW.md) | 核心技术实现与优势 ⭐ |
| [语音输入与波形](./Aries-site/docs/对话系统/输入栏与语音波形.md) | 语音输入流程、波形动画与离线识别链路 |

### 技术栈

- **Android 宿主** 使用 Kotlin 2.4.10，聊天协议和自动化决策使用 Rust
- **构建**：Gradle Wrapper 9.4.1 + AGP 9.2.1
- **异步**：Kotlin Coroutines
- **权限管理**：Shizuku（系统级权限）
- **界面** Flutter 渲染主要页面，Compose 承载顶部导航和 Android 宿主，系统悬浮控件使用 Material Components。
- **图形处理**：OpenGL ES 3.0+
- **虚拟屏**：VirtualDisplay + SurfaceTexture
- **存储与依赖注入**：Room + DataStore + Koin
- **设备端模型**：MNN 推理 + sherpa-onnx（X-ASR-zh-en）语音识别

### 检查与测试

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
# 需要已连接设备或模拟器
./gradlew connectedAndroidTest
```

[Android CI](./.github/workflows/ci.yml) 构建 Debug、AndroidTest 和未签名的 Release APK，校验 Flutter、Rust 和语音库，上传单元测试与 Lint 报告。安装包由专用工作流在 `ci/build` 分支签发。设备测试需单独运行；CI 构建成功不代表所有 ROM 上的虚拟屏、输入法和录音行为均已验证。

### 文档维护

项目文档统一维护在 `Aries-site/docs/`，按 8 个主题分类组织，并保留旧链接与英文兼容入口。新增专题时同步更新文档中心导航，核对源码、相对链接和 Mermaid 图表。

- [构建脚本与工具链](./Aries-site/docs/开发规范与工具/构建脚本与工具链.md)

---

## 🤝 贡献指南

我们欢迎所有形式的贡献！

### 如何贡献

1. Fork 项目到你的 GitHub 账号
2. 创建分支 (`git checkout -b feature/AmazingFeature`)
3. 提交更改 (`git commit -m 'feat: Add some AmazingFeature'`)
4. 推送分支 (`git push origin feature/AmazingFeature`)
5. 提交 Pull Request

### 贡献类型

- 🐛 Bug 修复
- ✨ 新功能
- 📝 文档改进
- ⚡ 性能优化
- 🧪 测试用例

详细规范请查看 [贡献指南](./CONTRIBUTING.md) 和 [Git 工作流](./Aries-site/docs/开发规范与工具/Git%20工作流.md)。

---

## 📄 开源协议

本项目采用 [AGPL-3.0](LICENSE) 协议开源。

你可以依照协议使用、修改和分发本项目。分发修改版本、或让用户通过网络与修改版本交互时，应遵守 AGPL 对许可证保留和对应源代码提供的要求；具体以 [LICENSE](./LICENSE) 正文为准。第三方组件遵循各自许可证。

---

## 🌟 社区

### 获取帮助

- 💬 **QQ 群**：[746439473](http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=&authKey=&noverify=0&group_code=746439473)
- 🐛 **问题反馈**：[GitHub Issues](https://github.com/ZG0704666/Aries-AI/issues)
- 💡 **功能建议**：[GitHub Discussions](https://github.com/ZG0704666/Aries-AI/discussions)
- 📧 **邮件联系**：zhangyongqi@njit.edu.cn

### 常见问题

> 💡 更多问题请查看 [完整 FAQ 文档](./Aries-site/docs/常见问题与支持/FAQ%20常见问题.md)

---

## 📊 项目状态

![GitHub stars](https://img.shields.io/github/stars/ZG0704666/Aries-AI?style=social)
![GitHub forks](https://img.shields.io/github/forks/ZG0704666/Aries-AI?style=social)
![GitHub issues](https://img.shields.io/github/issues/ZG0704666/Aries-AI)
![GitHub last commit](https://img.shields.io/github/last-commit/ZG0704666/Aries-AI)

---

<div align="center">

**如果这个项目对你有帮助，请给我们一个 ⭐ Star！**

Made with ❤️ by [ZG0704666](https://github.com/ZG0704666)

[返回顶部](#aries-ai)

</div>
