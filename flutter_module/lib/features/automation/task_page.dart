import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';
import '../../design_system/motion.dart';
import 'task_copy.dart';
import 'task_progress.dart';
import 'task_state.dart';

typedef SendCommand =
    Future<bool> Function(TaskFrame frame, TaskCommand command, String text);

class TaskPage extends StatefulWidget {
  const TaskPage({
    required this.frame,
    required this.palette,
    required this.send,
    super.key,
  });
  final TaskFrame frame;
  final TaskPalette palette;
  final SendCommand send;
  @override
  State<TaskPage> createState() => _TaskPageState();
}

class _TaskPageState extends State<TaskPage> {
  final input = TextEditingController();
  bool sending = false;

  TaskFrame get frame => widget.frame;
  TaskState get state => TaskState.from(frame);

  @override
  void didUpdateWidget(TaskPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    final old = oldWidget.frame;
    if (old.runId != frame.runId ||
        old.promptId != frame.promptId ||
        state != TaskState.input) {
      input.clear();
    }
  }

  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  Future<void> send(TaskCommand command) async {
    final origin = frame;
    if (command == TaskCommand.back) {
      await widget.send(origin, command, '');
      return;
    }
    if (sending) return;
    final answering = command == TaskCommand.answer;
    final text = answering && state == TaskState.input ? input.text.trim() : '';
    if (answering &&
        (origin.promptId <= 0 || state == TaskState.input && text.isEmpty)) {
      return;
    }
    setState(() => sending = true);
    try {
      await widget.send(origin, command, text);
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final gap = widget.palette.gap;
    final pad = widget.palette.padding;
    final done = state.done;
    void back() => unawaited(send(TaskCommand.back));
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) back();
      },
      child: Scaffold(
        appBar: AriesPageBar(
          title: done ? TaskCopy.result : TaskCopy.details,
          onBack: back,
        ),
        body: SafeArea(
          top: false,
          child: Align(
            alignment: Alignment.topCenter,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 680),
              child: ListView(
                padding: EdgeInsets.all(pad),
                children: [
                  TaskProgress(
                    frame: frame,
                    palette: widget.palette,
                    input: input,
                  ),
                  SizedBox(height: pad),
                  if (frame.goal.isNotEmpty) ...[
                    Text(
                      TaskCopy.goal,
                      style: theme.textTheme.labelLarge?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                    SizedBox(height: gap),
                    Text(
                      frame.goal,
                      style:
                          (frame.goal.runes.length > 36
                                  ? theme.textTheme.titleLarge
                                  : theme.textTheme.headlineSmall)
                              ?.copyWith(
                                fontWeight: FontWeight.w700,
                                height: 1.3,
                              ),
                    ),
                    SizedBox(height: pad),
                  ],
                  if (frame.log.isNotEmpty)
                    _TaskLog(
                      key: ValueKey((frame.runId, done)),
                      initial: !done,
                      log: frame.log,
                      pad: pad,
                    ),
                ],
              ),
            ),
          ),
        ),
        bottomNavigationBar: SafeArea(
          top: false,
          child: Center(
            heightFactor: 1,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 680),
              child: Padding(
                padding: EdgeInsets.all(pad),
                child: ValueListenableBuilder(
                  valueListenable: input,
                  builder: (context, text, _) => _TaskActions(
                    state: state,
                    onCommand: sending ? null : send,
                    ready:
                        (!state.waiting || frame.promptId > 0) &&
                        (state != TaskState.input ||
                            text.text.trim().isNotEmpty),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _TaskActions extends StatelessWidget {
  const _TaskActions({
    required this.state,
    required this.ready,
    required this.onCommand,
  });
  final TaskState state;
  final bool ready;
  final ValueChanged<TaskCommand>? onCommand;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final primary = state.command;
    final stop = state.waiting ? TaskCommand.reject : TaskCommand.cancel;
    final submit = onCommand;
    if (state.done) {
      return FilledButton(
        onPressed: submit == null ? null : () => submit(TaskCommand.next),
        child: Text(state.action),
      );
    }
    const padding = WidgetStatePropertyAll(
      EdgeInsets.symmetric(horizontal: 8, vertical: 12),
    );
    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        Expanded(
          child: FilledButton.tonal(
            style: ButtonStyle(
              foregroundColor: WidgetStatePropertyAll(colors.onErrorContainer),
              backgroundColor: WidgetStatePropertyAll(colors.errorContainer),
              shape: Expressive.connected(0, primary == null ? 1 : 2),
              padding: padding,
            ),
            onPressed: submit == null ? null : () => submit(stop),
            child: Text(state.waiting ? TaskCopy.reject : TaskCopy.stop),
          ),
        ),
        if (primary != null) ...[
          const SizedBox(width: Expressive.gap),
          Expanded(
            child: FilledButton(
              style: ButtonStyle(
                shape: Expressive.connected(1, 2),
                padding: padding,
              ),
              onPressed: submit == null || !ready
                  ? null
                  : () => submit(primary),
              child: Text(state.action),
            ),
          ),
        ],
      ],
    );
  }
}

class _TaskLog extends StatefulWidget {
  const _TaskLog({
    super.key,
    required this.initial,
    required this.log,
    required this.pad,
  });
  final bool initial;
  final String log;
  final double pad;
  @override
  State<_TaskLog> createState() => _TaskLogState();
}

class _TaskLogState extends State<_TaskLog> {
  late bool show = widget.initial;
  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final pad = widget.pad;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Expanded(
              child: Text(
                TaskCopy.activity,
                style: theme.textTheme.titleMedium,
              ),
            ),
            if (show)
              IconButton(
                icon: const Icon(Icons.copy_outlined),
                tooltip: TaskCopy.copyActivity,
                onPressed: () async {
                  await Clipboard.setData(ClipboardData(text: widget.log));
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(content: Text(TaskCopy.activityCopied)),
                    );
                  }
                },
              ),
            TextButton(
              onPressed: () => setState(() => show = !show),
              child: Text(show ? TaskCopy.collapse : TaskCopy.expand),
            ),
          ],
        ),
        MotionReveal(
          show: show,
          child: Material(
            color: colors.surfaceContainerLow,
            borderRadius: BorderRadius.circular(Expressive.radius),
            child: Padding(
              padding: EdgeInsets.all(pad),
              child: SelectionArea(
                child: Text(
                  widget.log,
                  style: theme.textTheme.bodyMedium?.copyWith(height: 1.75),
                ),
              ),
            ),
          ),
        ),
      ],
    );
  }
}
