import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../design_system/motion.dart';
import '../settings/settings.dart';
import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
import '../settings/settings_copy.dart';
import 'alarm.dart';
import 'composer.dart';
import 'history.dart';
import 'home_copy.dart';

class AriesHome extends StatefulWidget {
  const AriesHome({super.key, this.host, this.settingsHost});
  final SettingsHost? settingsHost;
  final HomeHost? host;

  @override
  State<AriesHome> createState() => _AriesHomeState();
}

class _AriesHomeState extends AndroidSurface<AriesHome, HomeFrame>
    implements HomeListener {
  late final host = widget.host ?? HomeHost();
  late final settingsHost = widget.settingsHost ?? SettingsHost();
  final live = ValueNotifier<LiveReply?>(null);
  final amplitude = ValueNotifier<double>(0);
  bool retainSettingsHome = false;

  @override
  void dispose() {
    live.dispose();
    amplitude.dispose();
    super.dispose();
  }

  @override
  void updateLive(int conversationId, LiveReply reply) {
    final current = frame;
    if (mounted &&
        current?.activeId == conversationId &&
        current?.transcript?.live?.id == reply.id) {
      live.value = reply;
    }
  }

  @override
  void voiceLevel(int conversationId, int version, double level) {
    if (mounted &&
        frame?.activeId == conversationId &&
        frame?.composer?.version == version) {
      amplitude.value = level.clamp(0, 1);
    }
  }

  int section(HomeFrame state) => state.history != null
      ? 0
      : state.settings != null
      ? 2
      : 1;
  @override
  bool get transparent => true;
  @override
  TaskPalette? get palette => frame?.palette;
  @override
  String get retryLabel =>
      widget.settingsHost != null || frame?.settings != null
      ? SettingsCopy.reconnect
      : HomeCopy.reconnect;
  @override
  void listen(bool enabled) => HomeListener.setUp(enabled ? this : null);
  @override
  Future<HomeFrame> attach() => host.attach();
  @override
  bool accepts(HomeFrame old, HomeFrame next) => old.revision <= next.revision;

  @override
  void beforeChange(HomeFrame next) {
    final old = frame;
    if (next.settings case final settings?) {
      // The root has no credential editor. Never park a provider form offstage.
      retainSettingsHome =
          settings.page == SettingsDestination.home &&
          settings.loading == null &&
          settings.connection == null;
    }
    final changedPage = old != null && section(old) != section(next);
    if (changedPage ||
        !next.visible ||
        old?.activeId != next.activeId ||
        old?.alarm?.token != next.alarm?.token ||
        old?.settings?.page != next.settings?.page ||
        old?.settings?.connection?.activeProvider !=
            next.settings?.connection?.activeProvider) {
      FocusManager.instance.primaryFocus?.unfocus();
      messenger.currentState?.clearSnackBars();
    }
    final seed = next.transcript?.live;
    if (old?.transcript?.live?.id != seed?.id ||
        seed != null && seed != old?.transcript?.live) {
      live.value = seed;
    }
    if (old?.composer?.voice != next.composer?.voice ||
        old?.composer?.amplitude != next.composer?.amplitude) {
      amplitude.value = next.composer?.amplitude ?? 0;
    }
  }

  @override
  Future<void> displayed(HomeFrame origin) => host.displayed(origin.revision);

  @override
  Widget content(HomeFrame current) {
    final tab = section(current);
    return MotionPages(
      index: tab,
      keep: retainSettingsHome ? const {0, 1, 2} : const {0, 1},
      child: _Viewport(tab: tab, frame: current, child: page(current)),
    );
  }

  Widget page(HomeFrame current) {
    if (current.settings case final settings?) {
      return AriesSettings(
        frame: settings,
        host: settingsHost,
        topInset: current.topInset ?? 0,
        send: (action) =>
            dispatch(current, action, rejected: SettingsCopy.rejected),
      );
    }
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
              child: ComposerPage(
                frame: current,
                send: submit,
                host: host,
                live: live,
                amplitude: amplitude,
              ),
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

/// A history IME covers only the list's trailing area. Its viewport, header
/// and search field keep their physical origins during all inset animations.
class _Viewport extends StatelessWidget {
  const _Viewport({
    required this.tab,
    required this.frame,
    required this.child,
  });
  final int tab;
  final HomeFrame frame;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    if (tab == 2) return child;
    final media = MediaQuery.of(context);
    final safe = media.viewPadding;
    final standalone =
        frame.topInset == null &&
        frame.composer == null &&
        frame.history == null;
    // Only the transcript and welcome list paint behind the glass tabs.
    // Their leading padding scrolls away. Keep system icons unobstructed.
    final top = tab == 1 ? safe.top : frame.topInset ?? 0;
    final bottom = tab == 0
        ? safe.bottom
        : math.max(media.viewInsets.bottom, safe.bottom);
    return Padding(
      padding: standalone
          ? EdgeInsets.zero
          : EdgeInsets.fromLTRB(safe.left, top, safe.right, bottom),
      child: MediaQuery(
        data: media.copyWith(
          padding: EdgeInsets.zero,
          viewPadding: EdgeInsets.only(top: tab == 1 ? top : 0),
          viewInsets: tab == 0 ? media.viewInsets : EdgeInsets.zero,
        ),
        child: child,
      ),
    );
  }
}
