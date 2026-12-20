import 'dart:async';

import 'package:clock/clock.dart';
import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import '../automation/task_state.dart';
import 'chat_actions.dart';

class TaskCard extends StatelessWidget {
  const TaskCard({
    super.key,
    required this.line,
    required this.card,
    required this.send,
    required this.pending,
  });
  final TranscriptLine line;
  final TranscriptCard card;
  final MessageAction send;
  final bool pending;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    // Android supplies machine state and the authorized command. Transient
    // presentation states and copy never become device commands.
    final phase = switch (card) {
      TranscriptCard(rejected: true) => 'REJECTED',
      TranscriptCard(blocker: != null) => 'BLOCKED',
      TranscriptCard(action: CardAction.stopReview) => 'REVIEWING',
      TranscriptCard(action: CardAction.confirm) => 'PROPOSED',
      TranscriptCard(action: CardAction.cancel, enabled: false) => 'STOPPING',
      _ => card.status ?? 'STARTING',
    };
    final state = TaskState.fromWire(phase);
    final summary =
        card.blocker ??
        card.summary ??
        ((phase == 'PROPOSED' || phase == 'REVIEWING') &&
                line.inspectApp != null
            ? '仅查看 ${line.inspectApp} 当前页面，不点击或输入'
            : null);
    final (icon, label) = switch (phase) {
      'REJECTED' => (Icons.block_rounded, '已拒绝执行'),
      'PROPOSED' => (Icons.pan_tool_alt_outlined, '等待确认'),
      'REVIEWING' => (Icons.fact_check_outlined, '正在核对你的要求'),
      'BLOCKED' => (Icons.lock_outline_rounded, '暂时无法执行'),
      'STARTING' => (Icons.hourglass_top_rounded, '正在启动'),
      'STOPPING' => (Icons.stop_circle_outlined, '正在停止任务'),
      _ => (
        state.icon,
        switch (state) {
          TaskState.submitted => '已提交闹钟，请在时钟里核实',
          TaskState.reported => '模型报告已完成 · 待核验',
          TaskState.stopped => '任务已自动终止',
          TaskState.cancelled => '任务已取消',
          _ => state.title,
        },
      ),
    };
    final tone = state.error
        ? colors.error
        : state.done && state != TaskState.success
        ? colors.onSurfaceVariant
        : colors.primary;
    final stop = card.action == CardAction.cancel;
    final perform = card.enabled && !pending
        ? () => send(HomeCommand.taskAction)
        : null;
    final action = switch (card.action) {
      CardAction.retry => '重新执行',
      CardAction.setup => '检查权限',
      CardAction.authorize => '开启无障碍',
      CardAction.confirm => '立即执行',
      CardAction.stopReview => '改为手动确认',
      CardAction.cancel => card.enabled ? '停止任务' : '正在停止',
      null => null,
    };
    return Material(
      color: colors.surfaceContainerLow,
      borderRadius: BorderRadius.circular(Expressive.large),
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                MotionSwap(
                  child: Icon(icon, key: ValueKey(phase), color: tone),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Semantics(
                    liveRegion: true,
                    child: Text(
                      label,
                      style: theme.textTheme.labelLarge?.copyWith(color: tone),
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            SelectionArea(
              child: Text(
                line.instruction ?? line.body,
                style: theme.textTheme.titleMedium?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
            if (line.background case final background?)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  background ? '在隔离屏幕中执行' : '在主屏幕执行',
                  style: theme.textTheme.labelLarge,
                ),
              ),
            if (summary != null && summary.isNotEmpty && summary != label)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  summary,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: colors.onSurfaceVariant,
                  ),
                ),
              ),
            if (card.details || action != null)
              Padding(
                padding: const EdgeInsets.only(top: 14),
                child: Wrap(
                  alignment: WrapAlignment.end,
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    if (card.details)
                      FilledButton.tonal(
                        onPressed: pending
                            ? null
                            : () => send(HomeCommand.taskDetails),
                        child: const Text('任务详情'),
                      ),
                    if (action != null && card.action == CardAction.retry)
                      OutlinedButton(onPressed: perform, child: Text(action))
                    else if (action != null)
                      FilledButton(
                        style: stop
                            ? FilledButton.styleFrom(
                                backgroundColor: colors.errorContainer,
                                foregroundColor: colors.onErrorContainer,
                              )
                            : null,
                        onPressed: perform,
                        child:
                            card.action == CardAction.confirm &&
                                card.countdownEndsAtMs != null
                            ? _Countdown(
                                label: action,
                                until: card.countdownEndsAtMs!,
                              )
                            : Text(action),
                      ),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// Only this label ticks. The host keeps its own monotonic timer and
/// revalidates the proposal; a zero here can never trigger a command.
class _Countdown extends StatefulWidget {
  const _Countdown({required this.label, required this.until});
  final String label;
  final int until;

  @override
  State<_Countdown> createState() => _CountdownState();
}

class _CountdownState extends State<_Countdown> {
  Timer? timer;
  int seconds = 0;

  @override
  void initState() {
    super.initState();
    _sync();
  }

  @override
  void didUpdateWidget(_Countdown oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.until != widget.until) _sync();
  }

  void _sync() {
    timer?.cancel();
    final left = widget.until - clock.now().millisecondsSinceEpoch;
    seconds = (left / 1000).ceil();
    if (left <= 0) return;
    timer = Timer(Duration(milliseconds: 1 + (left - 1) % 1000), () {
      if (mounted) setState(_sync);
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      Text(seconds > 0 ? '${widget.label} · $seconds 秒' : widget.label);
}
