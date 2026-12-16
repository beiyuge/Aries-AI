import 'package:flutter/material.dart';

import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';

import '../automation/automation_copy.dart';
import '../automation/effort_options.dart';

part 'appearance.dart';
part 'automation.dart';
part 'connection.dart';
part 'pages.dart';
part 'provider_editor.dart';
part 'model_picker.dart';

/// One isolate across settings destinations. The activity owns navigation and
/// durable state, while unfinished text remains local to the active editor.
class AriesSettings extends StatefulWidget {
  const AriesSettings({super.key, this.host});
  final SettingsHost? host;

  @override
  State<AriesSettings> createState() => _AriesSettingsState();
}

typedef _Submit =
    Future<bool> Function(SettingsCommand command, [String value]);
typedef _Save =
    Future<bool> Function(Future<bool> Function(SettingsHost, int) write);

class _AriesSettingsState extends AndroidSurface<AriesSettings, SettingsFrame>
    implements SettingsListener {
  late final host = widget.host ?? SettingsHost();
  bool sending = false;

  @override
  TaskPalette? get palette => frame?.palette;
  @override
  String get retryLabel => '重新连接设置';
  @override
  void listen(bool enabled) => SettingsListener.setUp(enabled ? this : null);
  @override
  Future<SettingsFrame> attach() => host.attach();
  @override
  bool accepts(SettingsFrame old, SettingsFrame next) =>
      old.revision <= next.revision;
  @override
  Future<void> displayed(SettingsFrame frame) => host.displayed(frame.revision);

  @override
  void beforeChange(SettingsFrame next) {
    if (next.page != frame?.page ||
        next.connection?.activeProvider != frame?.connection?.activeProvider) {
      FocusManager.instance.primaryFocus?.unfocus();
      messenger.currentState?.clearSnackBars();
    }
  }

  Future<bool> send(
    SettingsFrame origin,
    Future<bool> Function() action,
  ) async {
    if (sending || !active(origin)) return false;
    setState(() => sending = true);
    try {
      return await dispatch(origin, action, rejected: '未能应用设置，请确认当前选项后重试');
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget content(SettingsFrame frame) {
    Future<bool> submit(SettingsCommand command, [String value = '']) =>
        send(frame, () => host.submit(frame.revision, command, value));
    Future<bool> save(Future<bool> Function(SettingsHost, int) write) =>
        send(frame, () => write(host, frame.revision));
    return _Page(frame: frame, busy: sending, submit: submit, save: save);
  }
}
