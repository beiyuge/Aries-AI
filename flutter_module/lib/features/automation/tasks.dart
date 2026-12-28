import 'package:flutter/material.dart';
import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
import 'task_copy.dart';
import 'task_page.dart';

class AriesTasks extends StatefulWidget {
  const AriesTasks({super.key, this.host});
  final TaskHost? host;

  @override
  State<AriesTasks> createState() => _AriesTasksState();
}

class _AriesTasksState extends AndroidSurface<AriesTasks, TaskFrame>
    implements TaskListener {
  late final host = widget.host ?? TaskHost();
  @override
  TaskPalette? palette;

  @override
  String get retryLabel => TaskCopy.reconnect;
  @override
  void listen(bool enabled) => TaskListener.setUp(enabled ? this : null);

  @override
  Future<TaskFrame> attach() async {
    final previous = palette;
    final next = await host.palette();
    if (mounted && identical(palette, previous)) appearance(next);
    return host.attach();
  }

  @override
  void appearance(TaskPalette value) {
    if (!mounted) return;
    final initial = palette == null;
    setState(() => palette = value);
    if (initial && frame != null) reportLayout(frame!);
  }

  @override
  bool accepts(TaskFrame old, TaskFrame next) =>
      old.runId == next.runId && old.sequence <= next.sequence;
  @override
  Future<void> displayed(TaskFrame frame) =>
      host.displayed(frame.runId, frame.sequence);

  @override
  Widget content(TaskFrame frame) => TaskPage(
    frame: frame,
    palette: palette!,
    send: (origin, command, text) => dispatch(
      origin,
      () => host.submit(
        origin.runId,
        origin.sequence,
        origin.promptId,
        command,
        text,
      ),
      rejected: TaskCopy.stale,
    ),
  );
}
