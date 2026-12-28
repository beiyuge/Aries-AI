import 'package:flutter/material.dart';

import '../../design_system/control_copy.dart';
import '../../design_system/motion.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';

import '../automation/automation_copy.dart';
import '../automation/effort_options.dart';
import 'provider_copy.dart';
import 'settings_copy.dart';

part 'appearance.dart';
part 'automation.dart';
part 'connection.dart';
part 'pages.dart';
part 'provider_editor.dart';
part 'model_picker.dart';

typedef _Submit =
    Future<bool> Function(SettingsCommand command, [String value]);
typedef _Save =
    Future<bool> Function(Future<bool> Function(SettingsHost, int) write);

/// Settings share the home engine. Only one page can issue commands for the
/// revision the user saw, including during a reversed back animation.
class AriesSettings extends StatefulWidget {
  const AriesSettings({
    super.key,
    required this.frame,
    required this.host,
    required this.topInset,
    required this.send,
  });
  final SettingsFrame frame;
  final SettingsHost host;
  final double topInset;
  final Future<bool> Function(Future<bool> Function()) send;

  @override
  State<AriesSettings> createState() => _AriesSettingsState();
}

class _AriesSettingsState extends State<AriesSettings> {
  bool sending = false;

  Future<bool> _send(
    SettingsFrame origin,
    Future<bool> Function() action,
  ) async {
    if (!mounted || sending || !identical(origin, widget.frame)) return false;
    setState(() => sending = true);
    try {
      return await widget.send(action);
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final frame = widget.frame;
    final host = widget.host;
    Future<bool> submit(SettingsCommand command, [String value = '']) =>
        _send(frame, () => host.submit(frame.revision, command, value));
    Future<bool> save(Future<bool> Function(SettingsHost, int) write) =>
        _send(frame, () => write(host, frame.revision));
    final inset = frame.page == SettingsDestination.home && frame.embedded
        ? widget.topInset
        : 0.0;
    return MotionPages(
      index: frame.loading == null ? frame.page.index : -1,
      keep: const {0},
      child: Padding(
        padding: EdgeInsets.only(top: inset),
        child: switch (frame.loading) {
          SettingsLoading.pending => const Center(
            child: CircularProgressIndicator(),
          ),
          SettingsLoading.failed => Center(
            child: FilledButton.tonalIcon(
              onPressed: sending
                  ? null
                  : () => submit(SettingsCommand.retryLoad),
              icon: const Icon(Icons.refresh_rounded),
              label: const Text(SettingsCopy.reload),
            ),
          ),
          null => _Page(
            frame: frame,
            busy: sending,
            submit: submit,
            save: save,
          ),
        },
      ),
    );
  }
}
