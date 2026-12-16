# 设计系统、图标与资源

Aries 的「历史对话 / 主页 / 设置」顶栏沿用原来的 `AriesLiquidTabs`。其余主要页面由 Flutter 使用 Material 3 Expressive 主题绘制。Android 管理系统窗口、原生导航和悬浮控件，Flutter 和 Android 共用当前外观选择。

## 主题组成

| 入口 | 控制内容 |
| --- | --- |
| `core/designsystem/.../theme/AriesMaterialTheme.kt` | 用户强调色、深浅色与背景 |
| `core/designsystem/.../theme/ContentColors.kt` | 原生内容和背景的对比度 |
| `flutterPalette()` 与 Pigeon 的 `TaskPalette` | 向每个 Flutter 视图传递颜色、字体和缩放 |
| `flutter_module/lib/design_system/aries_theme.dart` | 用 `DynamicSchemeVariant.expressive` 派生配色并调整文字可读性 |
| `flutter_module/lib/design_system/expressive.dart` | 相连列表项、按压形状、动效时长和强调图标 |
| `flutter_module/lib/design_system/page.dart` | 子页面返回栏和分区标题 |

Flutter 会先补齐中文排版使用的字号，再套用应用内的字号倍率。加载帧与内容帧采用相同的字体继承方式，切换字号时可平滑过渡。系统的文字缩放设置仍然生效。

## 列表与操作

- 同一组设置使用 `GroupItem`。外侧圆角较大，内部边缘使用小圆角，相邻行保留 2 个逻辑像素的间距。按下时形状变化，减少动态效果时缩短过渡。
- 主要操作使用填充按钮。次要操作可以使用色调、描边或文字按钮。按钮最小触控高度为 48 个逻辑像素。
- 当前密钥等选中状态同时显示图标、颜色和可访问性状态。独立图标操作提供具体的工具提示。
- 列表、模型选择、任务确认和引导页需要考虑窄屏、长文本与软键盘。打开模态层时屏蔽底层焦点和语义，关闭后回到原页面。

## Android 窗口与资源

通用主题、形状、字号及颜色位于 `core/designsystem/src/main/res/values/` 和夜间资源目录。应用特有的悬浮控件样式位于 `app/src/main/res/values/m3t.xml`。`automation_overlay.xml` 使用系统窗口内的 Material 控件，用户可留在当前应用里完成确认。

Flutter 的图标使用 Material Icons。Android 资源引用时区分应用与 `core/designsystem` 的 `R` 命名空间，避免重复定义同名主题和尺寸。

## 验证清单

检查首页顶栏是否保留、深浅色和纯黑背景下文字是否可读、140% 字号是否挤压按钮、窄屏下的设置与确认页是否可滚动、键盘弹出时输入和保存操作是否可达。还需检查停用动画、旋转屏幕、Android 返回键和语音输入期间的焦点。

相关入口见[设置、引导与导航界面](./设置界面体系.md)和[流式消息渲染](../对话系统/流式%20Markdown%20渲染.md)。
