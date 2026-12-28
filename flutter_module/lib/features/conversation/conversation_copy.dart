/// Simplified Chinese resources for conversations and message content.
abstract final class ConversationCopy {
  static const stale = '消息状态已变化，请重新查看';
  static const reload = '重新读取消息';
  static const latest = '回到最新消息';
  static const copied = '已复制';
  static const clipboardError = '无法访问剪贴板';
  static const saved = '已保存到下载目录';
  static const saveError = '保存失败，请检查可用空间或重新打开消息';
  static const regenerateTitle = '从这里重新生成？';
  static const regenerateHint = '该条提问之后的消息会被新回答替换。';
  static const cancel = '取消';
  static const regenerate = '重新生成';
  static const copyMessage = '复制消息';
  static const edit = '编辑消息';
  static const generating = '正在生成';
  static const editHint = '发送后会替换这条消息之后的对话。';
  static const resend = '重新发送';
  static const details = '详细内容';
  static const code = '代码';
  static const showSource = '查看源码';
  static const preview = '预览';
  static const copyCode = '复制代码';
  static const codeOptions = '代码选项';
  static const saveCode = '保存代码';
  static const saveChart = '保存图表';
  static const collapseCode = '收起代码';
  static const chartExportError = '无法导出图表，可保存源代码';
  static const closePreview = '关闭预览';
  static const saveImage = '保存图片';
  static const chartRenderError = '无法绘制图表，请查看源码';
  static const zoomChart = '放大图表';
  static const imageUnavailable = '图片不可用';
  static const viewImage = '查看图片';
  static const image = '图片';

  static String expandCode(int lines) => '展开全部 $lines 行';
  static String loadImage(String host) => '加载图片 · $host';

  static String reasoning(int? elapsedMs) {
    const title = '思考过程';
    if (elapsedMs == null || elapsedMs <= 0) return title;
    final seconds = (elapsedMs / 1000).toStringAsFixed(
      elapsedMs < 10000 ? 1 : 0,
    );
    return '$title · $seconds 秒';
  }
}
