import 'dart:async';

import 'package:clock/clock.dart';
import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import '../automation/task_copy.dart';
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
    final inspectApp = line.inspectApp;
    final summary =
        card.blocker ??
        card.summary ??
        ((phase == 'PROPOSED' || phase == 'REVIEWING') && inspectApp != null
            ? TaskCopy.inspect(inspectApp)
            : null);
    final (icon, label) = switch (phase) {
      'REJECTED' => (Icons.block_rounded, TaskCopy.rejected),
      'PROPOSED' => (Icons.pan_tool_alt_outlined, TaskCopy.proposed),
      'REVIEWING' => (Icons.fact_check_outlined, TaskCopy.reviewing),
      'BLOCKED' => (Icons.lock_outline_rounded, TaskCopy.blocked),
      'STARTING' => (Icons.hourglass_top_rounded, TaskCopy.starting),
      'STOPPING' => (Icons.stop_circle_outlined, TaskCopy.stopping),
      _ => (
        state.icon,
        switch (state) {
          TaskState.submitted => TaskCopy.verifyAlarm,
          TaskState.reported => TaskCopy.pendingVerification,
          TaskState.stopped => TaskCopy.autoStopped,
          TaskState.cancelled => TaskCopy.cancelled,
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
      CardAction.retry => TaskCopy.retry,
      CardAction.setup => TaskCopy.setup,
      CardAction.authorize => TaskCopy.authorize,
      CardAction.confirm => TaskCopy.confirm,
      CardAction.stopReview => TaskCopy.manualReview,
      CardAction.cancel => card.enabled ? TaskCopy.stop : TaskCopy.cancelling,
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
                  background ? TaskCopy.isolated : TaskCopy.foreground,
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
                        child: const Text(TaskCopy.details),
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
      Text(TaskCopy.countdown(widget.label, seconds));
}
