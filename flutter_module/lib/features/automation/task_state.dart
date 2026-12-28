import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import 'task_copy.dart';

/// One description for the status, tone and permitted action on each frame.
/// Unknown bridge values cannot fall through to a pause or confirmation.
enum TaskState {
  running(
    'RUNNING',
    TaskCopy.running,
    Icons.auto_awesome_rounded,
    TaskCommand.pause,
    TaskCopy.pause,
  ),
  paused(
    'PAUSED',
    TaskCopy.paused,
    Icons.pause_circle_outline,
    TaskCommand.resume,
    TaskCopy.resume,
  ),
  input(
    'WAITING_INPUT',
    TaskCopy.needsInput,
    Icons.edit_outlined,
    TaskCommand.answer,
    TaskCopy.submit,
  ),
  confirm(
    'WAITING_CONFIRM',
    TaskCopy.needsApproval,
    Icons.pan_tool_alt_outlined,
    TaskCommand.answer,
    TaskCopy.allowOnce,
  ),
  takeover(
    'TAKE_OVER',
    TaskCopy.needsHandoff,
    Icons.touch_app_outlined,
    TaskCommand.answer,
    TaskCopy.handled,
  ),
  verify(
    'VERIFY',
    TaskCopy.needsVerification,
    Icons.fact_check_outlined,
    TaskCommand.answer,
    TaskCopy.verified,
  ),
  submitted.result('SUBMITTED', TaskCopy.submitted, Icons.alarm_rounded),
  success.result('SUCCEEDED', TaskCopy.success, Icons.check_circle_outline),
  observed.result('OBSERVED', TaskCopy.observed, Icons.text_snippet_outlined),
  reported.result(
    'MODEL_REPORTED_COMPLETE',
    TaskCopy.reported,
    Icons.info_outline,
  ),
  cancelled.result('CANCELLED', TaskCopy.stopped, Icons.stop_circle_outlined),
  stopped.result('STOP', TaskCopy.stopped, Icons.stop_circle_outlined),
  failed.result('FAILED', TaskCopy.failed, Icons.error_outline, error: true),
  timeout.result(
    'TIMEOUT',
    TaskCopy.timedOut,
    Icons.timer_outlined,
    error: true,
  ),
  interrupted.result(
    'INTERRUPTED',
    TaskCopy.interrupted,
    Icons.error_outline,
    error: true,
  ),
  unavailable.result(
    'UNAVAILABLE',
    TaskCopy.unavailable,
    Icons.search_off_rounded,
  ),
  unknown('', TaskCopy.waiting, Icons.sync_rounded, null, '');

  const TaskState(this.wire, this.title, this.icon, this.command, this.action)
    : error = false;
  const TaskState.result(this.wire, this.title, this.icon, {this.error = false})
    : command = TaskCommand.next,
      action = TaskCopy.newTask;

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
