import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import '../design_system/aries_theme.dart';
import 'task_api.g.dart';

/// One Pigeon session per Flutter engine. Acknowledgements cover the frame that
/// was actually laid out. A late failure must not disconnect a newer frame.
abstract class AndroidSurface<W extends StatefulWidget, F extends Object>
    extends State<W> {
  final messenger = GlobalKey<ScaffoldMessengerState>();
  F? frame;
  bool _offline = false;
  int _connection = 0;
  bool _attaching = false;
  int? _scheduled;
  final _updates = ValueNotifier<int>(0);

  void listen(bool enabled);
  Future<F> attach();
  TaskPalette? get palette;
  String get retryLabel;
  bool accepts(F old, F next);
  Future<void> displayed(F frame);
  Widget content(F frame);
  void beforeChange(F next) {}
  bool get transparent => false;
  bool active(F origin) => mounted && !_offline && identical(frame, origin);

  @override
  void initState() {
    super.initState();
    listen(true);
    _connect();
  }

  @override
  void dispose() {
    listen(false);
    _updates.dispose();
    super.dispose();
  }

  Future<void> _connect() async {
    if (_attaching || !mounted) return;
    _attaching = true;
    final epoch = _connection;
    try {
      final next = await attach();
      if (mounted && epoch == _connection) changed(next);
    } catch (_) {
      if (mounted && (epoch == _connection || palette == null)) _disconnect();
    } finally {
      _attaching = false;
    }
  }

  void _disconnect() {
    FocusManager.instance.primaryFocus?.unfocus();
    _offline = true;
    _updates.value++;
  }

  void changed(F next) {
    if (!mounted || frame != null && !accepts(frame!, next)) return;
    if (!_offline && next == frame) return;
    final previous = palette;
    beforeChange(next);
    _connection++;
    frame = next;
    _offline = false;
    if (previous != palette) {
      setState(() {});
    } else {
      _updates.value++;
    }
    reportLayout(next);
  }

  void reportLayout(F origin) {
    final epoch = _connection;
    if (_scheduled == epoch) return;
    _scheduled = epoch;
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (_scheduled == epoch) _scheduled = null;
      if (!active(origin) || epoch != _connection || palette == null) return;
      try {
        await displayed(origin);
      } catch (_) {
        if (active(origin) && epoch == _connection) _disconnect();
      }
    });
  }

  /// A rejected command can refresh state, never replay the command. A gesture
  /// completion or IME edit may bind to its original token instead of a frame.
  Future<bool> dispatch(
    F origin,
    Future<bool> Function() submit, {
    bool tokenBound = false,
    bool refresh = true,
    String? rejected,
  }) async {
    if (!mounted || _offline || (!tokenBound && !identical(frame, origin))) {
      return false;
    }
    final epoch = _connection;
    try {
      final ok = await submit();
      if (!ok && active(origin) && epoch == _connection) {
        if (rejected != null) {
          messenger.currentState
            ?..clearSnackBars()
            ..showSnackBar(SnackBar(content: Text(rejected)));
        }
        if (refresh) await _connect();
      }
      return ok;
    } catch (_) {
      if (active(origin) && epoch == _connection) _disconnect();
      return false;
    }
  }

  Widget _body() {
    final current = frame;
    final ready = current != null && palette != null;
    // Do not dispose the editable subtree on a transient bridge failure.
    // The draft, pending answer and scroll position belong to this session.
    return Stack(
      fit: StackFit.expand,
      children: [
        if (ready)
          Offstage(
            offstage: _offline,
            child: TickerMode(
              enabled: !_offline,
              child: ExcludeFocus(excluding: _offline, child: content(current)),
            ),
          ),
        if (_offline)
          Center(
            child: FilledButton.icon(
              onPressed: _connect,
              icon: const Icon(Icons.refresh_rounded),
              label: Text(retryLabel),
            ),
          )
        else if (!ready && !transparent)
          const Center(child: CircularProgressIndicator()),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final body = ValueListenableBuilder<int>(
      valueListenable: _updates,
      builder: (_, _, _) => _body(),
    );
    return MaterialApp(
      // The placeholder has no Android palette. Start the real surface with
      // its final theme, never tween every button from Flutter's defaults.
      key: ValueKey(palette != null),
      scaffoldMessengerKey: messenger,
      debugShowCheckedModeBanner: false,
      supportedLocales: const [Locale('zh', 'CN')],
      localizationsDelegates: GlobalMaterialLocalizations.delegates,
      theme: ariesTheme(palette),
      home: transparent
          ? Scaffold(
              backgroundColor: Colors.transparent,
              resizeToAvoidBottomInset: false,
              body: body,
            )
          : Material(child: body),
    );
  }
}
