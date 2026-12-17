import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';

/// One description for the status, tone and permitted action on each frame.
/// Unknown bridge values cannot fall through to a pause or confirmation.
enum TaskState {
  running(
    'RUNNING',
    '正在执行',
    Icons.auto_awesome_rounded,
    TaskCommand.pause,
    '暂停',
  ),
  paused('PAUSED', '已暂停', Icons.pause_circle_outline, TaskCommand.resume, '继续'),
  input(
    'WAITING_INPUT',
    '需要补充信息',
    Icons.edit_outlined,
    TaskCommand.answer,
    '提交回答',
  ),
  confirm(
    'WAITING_CONFIRM',
    '等待你的确认',
    Icons.pan_tool_alt_outlined,
    TaskCommand.answer,
    '仅允许本次',
  ),
  takeover(
    'TAKE_OVER',
    '需要手动操作',
    Icons.touch_app_outlined,
    TaskCommand.answer,
    '已处理，继续',
  ),
  verify(
    'VERIFY',
    '请核实操作结果',
    Icons.fact_check_outlined,
    TaskCommand.answer,
    '已核实，继续',
  ),
  submitted.result('SUBMITTED', '已提交给系统时钟', Icons.alarm_rounded),
  success.result('SUCCEEDED', '任务已完成', Icons.check_circle_outline),
  observed.result('OBSERVED', '已读取页面文字', Icons.text_snippet_outlined),
  reported.result('MODEL_REPORTED_COMPLETE', '模型报告已完成', Icons.info_outline),
  cancelled.result('CANCELLED', '已停止', Icons.stop_circle_outlined),
  stopped.result('STOP', '已停止', Icons.stop_circle_outlined),
  failed.result('FAILED', '执行失败', Icons.error_outline, error: true),
  timeout.result('TIMEOUT', '已超时', Icons.timer_outlined, error: true),
  interrupted.result('INTERRUPTED', '任务已中断', Icons.error_outline, error: true),
  unavailable.result('UNAVAILABLE', '找不到本次任务', Icons.search_off_rounded),
  unknown('', '等待连接', Icons.sync_rounded, null, '');

  const TaskState(this.wire, this.title, this.icon, this.command, this.action)
    : error = false;
  const TaskState.result(this.wire, this.title, this.icon, {this.error = false})
    : command = TaskCommand.next,
      action = '开始新任务';

  final String wire, title, action;
  final IconData icon;
  final TaskCommand? command;
  final bool error;
  bool get done => command == TaskCommand.next;
  bool get waiting => command == TaskCommand.answer;
  static final _fromWire = {for (final value in values) value.wire: value};
  static TaskState from(TaskFrame frame) => fromWire(frame.status);
  static TaskState fromWire(String status) => _fromWire[status] ?? unknown;

  (Color, Color) tones(ColorScheme colors) {
    if (error) return (colors.errorContainer, colors.onErrorContainer);
    if (waiting) return (colors.tertiaryContainer, colors.onTertiaryContainer);
    if (done && this != success) {
      return (colors.secondaryContainer, colors.onSecondaryContainer);
    }
    return (colors.primaryContainer, colors.onPrimaryContainer);
  }
}
