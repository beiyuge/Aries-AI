import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import 'home.dart';
import 'home_copy.dart';

/// Runs in the composer's Flutter view. There is no second platform window
/// to take focus while the keyboard is closing.
class AlarmEditor extends StatefulWidget {
  const AlarmEditor({
    super.key,
    required this.frame,
    required this.send,
    required this.visible,
  });
  final AlarmFrame frame;
  final HomeSend send;
  final bool visible;

  @override
  State<AlarmEditor> createState() => _AlarmEditorState();
}

class _AlarmEditorState extends State<AlarmEditor> {
  late final input = TextEditingController(text: widget.frame.input);
  bool submitted = false;

  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  Future<void> finish(HomeCommand command) async {
    if (submitted || !widget.visible) return;
    final frame = widget.frame;
    if (command == HomeCommand.confirmAlarm &&
        (!frame.valid || frame.input != input.text)) {
      return;
    }
    setState(() => submitted = true);
    FocusManager.instance.primaryFocus?.unfocus();
    final ok = await widget.send(
      command,
      token: frame.token,
      value: input.text,
    );
    if (!ok && mounted) setState(() => submitted = false);
  }

  @override
  Widget build(BuildContext context) {
    final frame = widget.frame;
    final theme = Theme.of(context);
    final enabled = widget.visible && !submitted;
    // The device owns date arithmetic. A newly typed value cannot submit
    // against the previous preview, even if the user taps immediately.
    final reviewed = input.text == frame.input;
    return Stack(
      fit: StackFit.expand,
      children: [
        ModalBarrier(
          color: theme.colorScheme.scrim.withValues(alpha: .38),
          dismissible: enabled,
          semanticsLabel: HomeCopy.cancel,
          onDismiss: () => finish(HomeCommand.dismissAlarm),
        ),
        AlertDialog(
          scrollable: true,
          insetPadding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          title: Text(frame.title),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              TextField(
                key: const ValueKey('alarm-input'),
                enabled: enabled,
                controller: input,
                autofocus: widget.visible && frame.input.isEmpty,
                keyboardType: TextInputType.number,
                textInputAction: TextInputAction.done,
                textAlign: TextAlign.center,
                style: theme.textTheme.headlineMedium,
                decoration: const InputDecoration(
                  labelText: HomeCopy.alarmLabel,
                  border: OutlineInputBorder(),
                ),
                onChanged: (value) {
                  setState(() {});
                  widget.send(
                    HomeCommand.alarmTime,
                    token: frame.token,
                    value: value,
                  );
                },
              ),
              const SizedBox(height: 12),
              Semantics(
                liveRegion: true,
                child: Text(
                  reviewed ? frame.description : '',
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: reviewed && frame.invalid
                        ? theme.colorScheme.error
                        : theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: enabled
                  ? () => finish(HomeCommand.dismissAlarm)
                  : null,
              child: const Text(HomeCopy.cancel),
            ),
            FilledButton(
              onPressed: enabled && reviewed && frame.valid
                  ? () => finish(HomeCommand.confirmAlarm)
                  : null,
              child: const Text(HomeCopy.alarmConfirm),
            ),
          ],
        ),
      ],
    );
  }
}
