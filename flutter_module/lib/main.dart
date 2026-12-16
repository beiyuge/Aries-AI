import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'core/task_api.g.dart';
import 'design_system/aries_theme.dart';
import 'features/automation/task_page.dart';
import 'features/automation/panel.dart';
import 'features/home/home.dart';

void main() => runApp(const AriesTasks());

@pragma('vm:entry-point')
void automationPanelMain() => runApp(const AutomationPanel());

@pragma('vm:entry-point')
void homeMain() => runApp(const AriesHome());

class AriesTasks extends StatefulWidget {
  const AriesTasks({super.key, this.host});
  final TaskHost? host;

  @override
  State<AriesTasks> createState() => _AriesTasksState();
}

class _AriesTasksState extends State<AriesTasks> implements TaskListener {
  late final TaskHost host = widget.host ?? TaskHost();
  TaskFrame? frame;
  TaskPalette? palette;
  bool disconnected = false;

  @override
  void initState() {
    super.initState();
    TaskListener.setUp(this);
    connect();
  }

  Future<void> connect() async {
    try {
      appearance(await host.palette());
      changed(await host.attach());
    } catch (_) {
      if (mounted) setState(() => disconnected = true);
    }
  }

  @override
  void dispose() {
    TaskListener.setUp(null);
    super.dispose();
  }

  @override
  void changed(TaskFrame value) {
    if (!mounted) return;
    final old = frame;
    if (old != null &&
        (old.runId != value.runId || old.sequence > value.sequence)) {
      return;
    }
    setState(() {
      frame = value;
      disconnected = false;
    });
    // Acknowledge only the newest frame that actually made it through layout.
    // A delayed callback must not make a previous prompt actionable again.
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (!mounted || disconnected || frame != value || palette == null) return;
      try {
        await host.displayed(value.runId, value.sequence);
      } catch (_) {
        if (mounted && frame == value) setState(() => disconnected = true);
      }
    });
  }

  @override
  void appearance(TaskPalette value) {
    if (mounted) setState(() => palette = value);
  }

  Future<bool> send(TaskFrame origin, TaskCommand command, String text) async {
    try {
      final ok = await host.submit(
        origin.runId,
        origin.sequence,
        origin.promptId,
        command,
        text,
      );
      if (!ok && mounted) await connect();
      return ok;
    } catch (_) {
      if (mounted) setState(() => disconnected = true);
      return false;
    }
  }

  @override
  Widget build(BuildContext context) => MaterialApp(
    debugShowCheckedModeBanner: false,
    supportedLocales: const [Locale('zh', 'CN')],
    localizationsDelegates: GlobalMaterialLocalizations.delegates,
    theme: ariesTheme(palette),
    home: disconnected
        ? Scaffold(
            body: Center(
              child: FilledButton.icon(
                onPressed: connect,
                icon: const Icon(Icons.refresh),
                label: const Text('重新连接任务'),
              ),
            ),
          )
        : frame == null || palette == null
        ? const Scaffold(body: Center(child: CircularProgressIndicator()))
        : TaskPage(frame: frame!, palette: palette!, send: send),
  );
}
