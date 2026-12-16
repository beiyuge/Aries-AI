import 'package:flutter/material.dart';
import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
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

class _AutomationPanelState extends AndroidSurface<AutomationPanel, PanelFrame>
    implements PanelListener {
  late final host = widget.host ?? PanelHost();
  bool sending = false;

  @override
  TaskPalette? get palette => frame?.palette;
  @override
  String get retryLabel => PanelCopy.reconnect;
  @override
  void listen(bool enabled) => PanelListener.setUp(enabled ? this : null);
  @override
  Future<PanelFrame> attach() => host.attach();
  @override
  bool accepts(PanelFrame old, PanelFrame next) =>
      old.revision <= next.revision;
  @override
  Future<void> displayed(PanelFrame frame) => host.displayed(frame.revision);

  Future<void> submit(
    PanelFrame origin,
    PanelCommand command, [
    String value = '',
  ]) async {
    if (sending || !active(origin)) return;
    setState(() => sending = true);
    try {
      await dispatch(
        origin,
        () => host.submit(origin.revision, command, value),
        rejected: PanelCopy.changed,
      );
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget content(PanelFrame frame) =>
      PanelView(frame: frame, pending: sending, submit: submit);
}
