import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import '../../design_system/expressive.dart';
import 'automation_copy.dart';
import 'task_copy.dart';
import 'task_state.dart';

class TaskProgress extends StatelessWidget {
  const TaskProgress({
    super.key,
    required this.frame,
    required this.palette,
    required this.input,
  });
  final TaskFrame frame;
  final TaskPalette palette;
  final TextEditingController input;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final pad = palette.padding;
    final gap = palette.gap;
    final state = TaskState.from(frame);
    final (fill, ink) = state.tones(colors);
    final accent = legible(state.error ? colors.error : colors.primary, fill);
    final start = DateTime.fromMillisecondsSinceEpoch(
      frame.startedAt,
    ).toLocal();
    final time = MaterialLocalizations.of(context).formatTimeOfDay(
      TimeOfDay.fromDateTime(start),
      alwaysUse24HourFormat: true,
    );
    final details = [
      if (AutomationCopy.levels[frame.level] case final level?)
        TaskCopy.level(level.$1),
      if (frame.startedAt > 0) TaskCopy.started(time),
    ];
    return DecoratedBox(
      decoration: BoxDecoration(
        color: fill,
        borderRadius: BorderRadius.circular(Expressive.large),
      ),
      child: Padding(
        padding: EdgeInsets.all(pad),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(state.icon, color: accent),
                SizedBox(width: gap),
                Expanded(
                  child: Semantics(
                    liveRegion: true,
                    child: Text(
                      state.title,
                      style: theme.textTheme.titleMedium?.copyWith(
                        fontWeight: FontWeight.w700,
                        color: ink,
                      ),
                    ),
                  ),
                ),
                DecoratedBox(
                  decoration: BoxDecoration(
                    color: colors.surface.withValues(alpha: .6),
                    borderRadius: BorderRadius.circular(Expressive.radius),
                  ),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 6,
                    ),
                    child: Text(
                      TaskCopy.steps(frame.steps),
                      style: theme.textTheme.labelLarge?.copyWith(
                        color: colors.onSurface,
                      ),
                    ),
                  ),
                ),
              ],
            ),
            if (details.isNotEmpty) ...[
              SizedBox(height: gap),
              Text(
                details.join(' · '),
                style: theme.textTheme.bodySmall?.copyWith(
                  color: legible(colors.onSurfaceVariant, fill),
                ),
              ),
            ],
            if (frame.message.isNotEmpty && frame.message != state.title) ...[
              SizedBox(height: pad),
              Text(
                frame.message,
                style: theme.textTheme.bodyLarge?.copyWith(color: ink),
              ),
            ],
            if (state == TaskState.reported) ...[
              SizedBox(height: gap),
              Text(
                TaskCopy.checkResult,
                style: theme.textTheme.bodyMedium?.copyWith(color: ink),
              ),
            ],
            if (state == TaskState.running) ...[
              SizedBox(height: pad),
              LinearProgressIndicator(
                color: accent,
                backgroundColor: colors.surface.withValues(alpha: .6),
                minHeight: 6,
                borderRadius: BorderRadius.circular(8),
                semanticsLabel: state.title,
              ),
            ],
            if (state == TaskState.input && frame.promptId > 0) ...[
              SizedBox(height: pad),
              TextField(
                controller: input,
                maxLength: 1024,
                minLines: 1,
                maxLines: 4,
                decoration: const InputDecoration(
                  labelText: TaskCopy.answer,
                  helperText: TaskCopy.answerHint,
                  helperMaxLines: 2,
                  filled: true,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}
