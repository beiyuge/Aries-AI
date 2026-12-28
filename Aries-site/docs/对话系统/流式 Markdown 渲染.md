# Markdown 渲染体系

对话正文、思考和代码展示由 Flutter 实现。Rust 解析模型流和结构化任务建议，Android 读写会话。渲染层只负责把文本画在屏幕上，Markdown 中出现的工具名或 JSON 不会触发设备操作。

## 从流式消息到最终正文

1. `ChatStream` 分别积累正文和思考，合并相邻的网络增量。完整内容保留原始换行和缩进。
2. `MessageWindow` 提供已存消息的分页读取。流式尾部与任务卡状态单独更新，录音和任务计时不会让整个历史重新解析。
3. `streamingSnapshot` 暂时补齐未闭合的代码围栏、隐藏尚未成形的短标记。收到闭合围栏或完整回答后直接使用原文。复制、重试和持久化不会带上临时补齐的字符。
4. `RichMessage` 在当前消息变化时生成文档。解析失败时仍可阅读原文。用户也可以在外观设置中选择纯文本显示。

## 实现入口

各文件位于 `flutter_module/lib/features/conversation/`。

| 文件 | 职责 |
| --- | --- |
| `timeline.dart` | 读取历史页、绑定会话和消息版本、跟随新内容 |
| `message.dart` | 排版消息、思考、附件和消息操作 |
| `markdown_document.dart` | 保留代码段，处理公式和 GitHub 风格 Markdown，用 `html` 生成文档树 |
| `rich_message.dart` | 用 Flutter 组件展示段落、嵌套列表、表格、引用、链接和公式 |
| `code_block.dart` | 语法高亮、自动换行、行号、折叠、复制和导出 |
| `media.dart` | Mermaid、SVG、图片展示及缩放 |
| `chat_actions.dart` | 消息相关操作及用户反馈 |

## 处理来自模型的内容

- HTML 只解析为数据，支持的元素映射到 Flutter 控件。页面不启动浏览器脚本运行环境。普通链接由用户点按后交给系统。
- 远程图片需要点按才会加载。只接受 HTTPS，校验解析出的 IP 后直接连接已校验的地址，禁止自动跳转。单张图片上限为 12 MiB。
- 内嵌图片支持 PNG、JPEG、GIF 和 WebP。SVG 在交给绘制组件前拒绝包含外部资源、脚本或事件处理器的内容。
- Mermaid 和公式在设备上绘制。代码高亮使用 `re_highlight`，公式使用 `flutter_math_fork`。
- 只有用户主动导出才会写入「下载」。`TranscriptFiles.kt` 限制扩展名和文件大小，统一生成文件名，写入失败时清理未完成的条目。单次导出上限为 16 MiB。

## 回归验证

在 `flutter_module/` 内运行下列测试。特别检查未闭合代码块在最后一段到达时是否完整、公式是否影响代码原文、相同问题的编辑是否落到正确消息，以及新任务日志是否导致历史重复读取。

```bash
flutter test test/markdown_document_test.dart test/transcript_test.dart
```

相关页面有[消息转录与卡片系统](./消息转录与卡片系统.md)和[对话界面与会话管理](./对话历史与会话管理.md)。
