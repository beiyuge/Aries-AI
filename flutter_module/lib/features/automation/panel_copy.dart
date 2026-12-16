/// Simplified Chinese resources shared by the preferences and console pages.
abstract final class PanelCopy {
  static const preferences = '自动化设置';
  static const console = '自动化控制中心';
  static const reconnect = '重新连接';
  static const changed = '页面状态已变化或设置未保存，请检查后重试';
  static const automatic = '自动执行';
  static const automaticNote = 'Aries 会根据任务和权限选择执行方式。指定后台时，只在隔离屏幕中操作，无法隔离时会停止。';
  static const permissions = '界面操作权限';
  static const refresh = '刷新状态';
  static const accessibility = '无障碍设置';
  static const viewTask = '查看当前任务';
  static const logs = '执行记录';
  static const noLogs = '暂无执行日志';
  static const copy = '复制日志';
  static const active = '任务正在运行，结束后可修改设置。';
  static const reasoning = '模型思考强度';
  static const reasoningNote = '下次在线聊天或自动化任务生效。默认沿用模型设置，部分模型仅支持开关或不支持调节。';
  static const localNote = '本地模型不支持调节思考强度。切回在线模型后会沿用已选档位。';
  static const efforts = {
    'default': '默认',
    'none': '关闭',
    'low': '低',
    'medium': '中',
    'high': '高',
  };
  static const policy = '操作确认方式';
  static const levels = {
    'CAUTIOUS': ('谨慎', '首次进入敏感应用前也会询问。'),
    'BALANCED': ('均衡', '浏览、滚动和返回可直接执行，修改内容前询问。'),
    'CONVENIENT': ('便捷', '允许在普通输入框中编辑。发送、删除和交易仍需确认或接管。'),
    'FULL': ('完全', '直接执行已授权的操作，包括输入、发送、提交和删除。仅用于可信任务。'),
  };
  static const warning = '启用完全执行？';
  static const warningBody =
      '后续任务可以直接读取私密应用、发送消息、提交订单、确认交易和删除内容。可能产生费用或无法撤销。使用云端模型时会将界面内容交给模型处理。\n\n系统授权、密码和验证码仍由你处理。信息缺失或上次操作结果不明时会暂停。可在任务结束后切回均衡。';
  static const enable = '启用完全执行';
  static const cancel = '取消';
  static const countdown = '普通任务倒计时启动';
  static const countdownNote = '倒计时结束后启动首页普通任务。执行中是否询问由上方档位决定。';
}
