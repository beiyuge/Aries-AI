import 'package:flutter/material.dart';
import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
import 'alarm.dart';
import 'composer.dart';
import 'history.dart';
import 'home_copy.dart';

class AriesHome extends StatefulWidget {
  const AriesHome({super.key, this.host});
  final HomeHost? host;

  @override
  State<AriesHome> createState() => _AriesHomeState();
}

class _AriesHomeState extends AndroidSurface<AriesHome, HomeFrame>
    implements HomeListener {
  late final host = widget.host ?? HomeHost();
  @override
  bool get transparent => true;
  @override
  TaskPalette? get palette => frame?.palette;
  @override
  String get retryLabel => HomeCopy.reconnect;
  @override
  void listen(bool enabled) => HomeListener.setUp(enabled ? this : null);
  @override
  Future<HomeFrame> attach() => host.attach();
  @override
  bool accepts(HomeFrame old, HomeFrame next) => old.revision <= next.revision;

  @override
  void beforeChange(HomeFrame next) {
    if (!next.visible ||
        frame?.activeId != next.activeId ||
        frame?.alarm?.token != next.alarm?.token) {
      FocusManager.instance.primaryFocus?.unfocus();
    }
  }

  @override
  Future<void> displayed(HomeFrame origin) => host.displayed(origin.revision);

  @override
  Widget content(HomeFrame current) => Builder(
    builder: (context) => MediaQuery(
      // The Android fragment has already consumed the system and IME insets.
      data: MediaQuery.of(context).copyWith(
        padding: EdgeInsets.zero,
        viewPadding: EdgeInsets.zero,
        viewInsets: EdgeInsets.zero,
      ),
      child: page(current),
    ),
  );

  Widget page(HomeFrame current) {
    Future<bool> submit(HomeCommand c, {int? token, String? value}) {
      if (!current.visible) return Future.value(false);
      final edit = c == HomeCommand.input || c == HomeCommand.alarmTime;
      return dispatch(
        current,
        () => host.submit(current.revision, c, token ?? 0, value ?? ''),
        tokenBound: edit || c == HomeCommand.release || c == HomeCommand.cancel,
        refresh: !edit,
      );
    }

    final input = current.composer;
    if (current.history != null) {
      return HistoryPage(frame: current, send: submit);
    }
    final alarm = current.alarm;
    if (input == null && alarm == null) return const SizedBox.shrink();
    return Stack(
      fit: StackFit.expand,
      children: [
        if (input != null)
          ExcludeFocus(
            excluding: alarm != null,
            child: ExcludeSemantics(
              excluding: alarm != null,
              child: ComposerPage(frame: current, send: submit, host: host),
            ),
          ),
        if (alarm != null)
          AlarmEditor(
            key: ValueKey(alarm.token),
            frame: alarm,
            send: submit,
            visible: current.visible,
          ),
      ],
    );
  }
}
