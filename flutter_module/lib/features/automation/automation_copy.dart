/// Shared labels for the home composer, automation preferences and task details.
abstract final class AutomationCopy {
  static const preferences = '自动化设置';
  static const automatic = '自动执行';
  static const automaticNote = 'Aries 会根据任务和权限选择执行方式。指定后台时，只在隔离屏幕中操作，无法隔离时会停止。';
  static const active = '任务正在运行，结束后可修改设置。';
  static const reasoning = '模型思考强度';
  static const reasoningNote =
      '用于主对话和自动化子 Agent，默认 medium。部分提供商仅支持开关，或不支持所选强度。';
  static const localNote = '本地模型不支持调节思考强度。切回在线模型后会沿用已选档位。';
  static const efforts = [
    'minimal',
    'low',
    'medium',
    'high',
    'xhigh',
    'max',
    'ultra',
  ];
  static String selected(String? value) => value == 'none'
      ? 'minimal'
      : efforts.contains(value)
      ? value!
      : 'medium';
  static const policy = '操作确认方式';
  static const levels = {
    'CAUTIOUS': ('谨慎', '首次进入敏感应用前也会询问。'),
    'BALANCED': ('均衡', '浏览、滚动和返回可直接执行，修改内容前询问。'),
    'CONVENIENT': ('便捷', '允许在普通输入框中编辑。发送、删除和交易仍需确认或接管。'),
    'SMART': ('智能', '普通操作、应用跳转和提交未付款订单可直接执行。发送、支付等关键操作前询问。'),
    'FULL': ('完全', '直接执行已授权的操作，包括输入、发送、提交和删除。仅用于可信任务。'),
  };
  static const smartTitle = '启用智能审批？';
  static const smartBody =
      '可直接浏览、点击、填写表单、确认应用跳转和提交未付款订单。下单可能产生履约义务，请留意免密支付设置。'
      '\n\n发送消息、支付、删除或敏感授权前会暂停。密码和验证码由你在设备上输入。私密应用的云端读取仍需许可。'
      '\n\n任务启动和指定闹钟操作可能由独立审批助手核对你的原话与任务信息，额外调用自动化模型可能产生费用。';
  static const manualStartWarning = '需点按任务卡启动，执行中按新档位处理。';
  static const smartStartWarning = '符合条件的任务卡经审批后会自动启动，没有倒计时。';
  static const fullStartWarning = '符合条件的任务卡会立即启动，不经审批或倒计时。';
  static const smartEnable = '启用智能审批';
  static const smartStart = '审批通过后自动启动';
  static const smartStartNote = '关闭后仍由你点按任务卡启动。任务执行期间继续使用智能审批。';
  static const warning = '启用完全执行？';
  static const warningBody =
      '后续任务可以直接读取私密应用、发送消息、提交订单、确认交易和删除内容。可能产生费用或无法撤销。使用云端模型时会将界面内容交给模型处理。\n\n系统授权、密码和验证码仍由你处理。信息缺失或上次操作结果不明时会暂停。可在任务结束后切回均衡。';
  static const enable = '启用完全执行';
  static const cancel = '取消';
  static const immediate = '直接启动任务';
  static const immediateNote = '开启后，主对话中符合条件的任务会立即启动，没有倒计时。关闭后需点按任务卡启动。';
  static const countdown = '普通任务倒计时启动';
  static const countdownNote = '倒计时结束后启动首页普通任务。执行中是否询问由上方档位决定。';

  static (String, String) startOption(String level) => switch (level) {
    'SMART' => (smartStart, smartStartNote),
    'FULL' => (immediate, immediateNote),
    _ => (countdown, countdownNote),
  };

  static String summary(String? level, bool? autoStart) {
    final name = levels[level]?.$1;
    if (level == null || name == null || autoStart == null) {
      return '权限范围、思考强度与操作确认';
    }
    final start = autoStart ? startOption(level).$1 : '手动启动任务';
    return '$name · $start';
  }

  static const chatTools = '主对话工具';
  static const chatToolsHint = '主助手可以查询日期和时区。需要操作手机时，会按下面的确认方式交给自动化子 Agent。';
  static const web = '网页读取与搜索';
  static const webHint = '读取公开 HTTPS 网页。支持搜索的提供商会收到搜索词，搜索可能单独计费。';
  static const systemQueries = 'Shizuku 系统查询';
  static const systemQueriesHint = 'Shizuku 已授权并连接时，允许查询显示参数、电池和 Android 版本。';
  static const systemQueriesDisabled = '仅在完全档可用，需要 Shizuku 已连接并授权。';
}
