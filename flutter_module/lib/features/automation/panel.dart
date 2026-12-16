import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import 'panel_copy.dart';
import 'panel_page.dart';

/// A separate Flutter entrypoint keeps permission and task panels independent.
/// Only the Android runtime persists settings and owns a running task.
class AutomationPanel extends StatefulWidget {
  const AutomationPanel({super.key, this.host});
  final PanelHost? host;

  @override
  State<AutomationPanel> createState() => _AutomationPanelState();
}

class _AutomationPanelState extends State<AutomationPanel>
    implements PanelListener {
  late final PanelHost host = widget.host ?? PanelHost();
  final messenger = GlobalKey<ScaffoldMessengerState>();
  PanelFrame? current;
  bool sending = false;
  bool disconnected = false;

  @override
  void initState() {
    super.initState();
    PanelListener.setUp(this);
    connect();
  }

  @override
  void dispose() {
    PanelListener.setUp(null);
    super.dispose();
  }

  Future<void> connect() async {
    try {
      changed(await host.attach());
    } catch (_) {
      if (mounted) setState(() => disconnected = true);
    }
  }

  @override
  void changed(PanelFrame frame) {
    if (!mounted || (current?.revision ?? -1) > frame.revision) return;
    setState(() {
      current = frame;
      disconnected = false;
    });
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (!mounted || current != frame) return;
      try {
        await host.displayed(frame.revision);
      } catch (_) {
        if (mounted && current == frame) setState(() => disconnected = true);
      }
    });
  }

  Future<void> submit(
    PanelFrame frame,
    PanelCommand command, [
    String value = '',
  ]) async {
    if (sending || disconnected || frame != current) return;
    setState(() => sending = true);
    try {
      final ok = await host.submit(frame.revision, command, value);
      if (mounted && !ok) {
        messenger.currentState
          ?..clearSnackBars()
          ..showSnackBar(const SnackBar(content: Text(PanelCopy.changed)));
        await connect();
      }
    } catch (_) {
      if (mounted) setState(() => disconnected = true);
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final frame = current;
    return MaterialApp(
      scaffoldMessengerKey: messenger,
      debugShowCheckedModeBanner: false,
      supportedLocales: const [Locale('zh', 'CN')],
      localizationsDelegates: GlobalMaterialLocalizations.delegates,
      theme: ariesTheme(frame?.palette),
      home: disconnected
          ? Scaffold(
              body: Center(
                child: FilledButton.icon(
                  onPressed: connect,
                  icon: const Icon(Icons.sync),
                  label: const Text(PanelCopy.reconnect),
                ),
              ),
            )
          : frame == null
          ? const Scaffold(body: Center(child: CircularProgressIndicator()))
          : PanelView(frame: frame, pending: sending, submit: submit),
    );
  }
}
