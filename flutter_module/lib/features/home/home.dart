import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import 'alarm.dart';
import 'composer.dart';
import 'history.dart';
import 'home_copy.dart';

typedef HomeSend =
    Future<bool> Function(HomeCommand command, {int? token, String? value});

class AriesHome extends StatefulWidget {
  const AriesHome({super.key, this.host});
  final HomeHost? host;

  @override
  State<AriesHome> createState() => _AriesHomeState();
}

class _AriesHomeState extends State<AriesHome> implements HomeListener {
  late final host = widget.host ?? HomeHost();
  final composer = GlobalKey();
  HomeFrame? frame;
  bool disconnected = false;
  (int, double)? lastPaint;

  @override
  void initState() {
    super.initState();
    HomeListener.setUp(this);
    connect();
  }

  @override
  void dispose() {
    HomeListener.setUp(null);
    super.dispose();
  }

  void disconnect() {
    if (!mounted) return;
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() => disconnected = true);
  }

  Future<void> connect() async {
    try {
      changed(await host.attach());
    } catch (_) {
      disconnect();
    }
  }

  @override
  void changed(HomeFrame next) {
    if (!mounted || next.revision < (frame?.revision ?? 0)) return;
    if (!next.visible ||
        frame?.activeId != next.activeId ||
        frame?.alarm?.token != next.alarm?.token) {
      FocusManager.instance.primaryFocus?.unfocus();
    }
    setState(() {
      disconnected = false;
      frame = next;
    });
    reportLayout(next);
  }

  void reportLayout(HomeFrame origin) {
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (!mounted || disconnected || !identical(frame, origin)) return;
      final height =
          composer.currentContext?.size?.height.ceilToDouble() ?? 0.0;
      if (origin.composer != null && height == 0) return;
      final stamp = (origin.revision, height);
      if (stamp == lastPaint) return;
      lastPaint = stamp;
      try {
        await host.displayed(origin.revision, height);
      } catch (_) {
        lastPaint = null;
        if (identical(frame, origin)) disconnect();
      }
    });
  }

  Future<bool> send(
    HomeFrame origin,
    HomeCommand command,
    int? token,
    String? value,
  ) async {
    if (!origin.visible || disconnected) return false;
    try {
      final ok = await host.submit(
        origin.revision,
        command,
        token ?? 0,
        value ?? '',
      );
      // Never replay an operation if the host already moved on.
      if (!ok &&
          mounted &&
          identical(frame, origin) &&
          command != HomeCommand.input &&
          command != HomeCommand.alarmTime) {
        await connect();
      }
      return ok;
    } catch (_) {
      disconnect();
      return false;
    }
  }

  Widget page(HomeFrame current) {
    Future<bool> submit(HomeCommand c, {int? token, String? value}) =>
        send(current, c, token, value);
    final input = current.composer;
    if (input == null) return HistoryPage(frame: current, send: submit);
    final alarm = current.alarm;
    return Stack(
      fit: StackFit.expand,
      children: [
        ExcludeFocus(
          excluding: alarm != null,
          child: ExcludeSemantics(
            excluding: alarm != null,
            child: NotificationListener<SizeChangedLayoutNotification>(
              onNotification: (_) {
                reportLayout(current);
                return false;
              },
              child: ComposerPage(
                measureKey: composer,
                frame: current,
                send: submit,
              ),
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

  @override
  Widget build(BuildContext context) => MaterialApp(
    debugShowCheckedModeBanner: false,
    supportedLocales: const [Locale('zh', 'CN')],
    localizationsDelegates: GlobalMaterialLocalizations.delegates,
    theme: ariesTheme(frame?.palette),
    // Android has already inset this fragment for the IME and system bars.
    home: Material(
      type: MaterialType.transparency,
      child: Stack(
        fit: StackFit.expand,
        children: [
          // Keep the IME controller and uncommitted input through transient
          // channel failures. Reconnecting never resubmits the failed action.
          if (frame != null)
            Offstage(
              offstage: disconnected,
              child: Builder(
                builder: (context) => MediaQuery(
                  data: MediaQuery.of(context).copyWith(
                    padding: EdgeInsets.zero,
                    viewPadding: EdgeInsets.zero,
                    viewInsets: EdgeInsets.zero,
                  ),
                  child: page(frame!),
                ),
              ),
            ),
          if (disconnected)
            Center(
              child: FilledButton(
                onPressed: connect,
                child: const Text(HomeCopy.reconnect),
              ),
            ),
        ],
      ),
    ),
  );
}
