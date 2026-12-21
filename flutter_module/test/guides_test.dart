import 'dart:async';

import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/design_system/aries_theme.dart';
import 'package:aries_ui/features/guides/guide_copy.dart';
import 'package:aries_ui/features/guides/guides.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'task_page_test.dart' show samplePalette;

class _Host extends GuideHost {
  _Host(this.frame);
  GuideFrame frame;
  final receipts = <int>[];
  final commands = <(int, GuideAction)>[];
  Future<bool>? response;
  bool accept = true;

  @override
  Future<GuideFrame> attach() async => frame;
  @override
  Future<void> displayed(int revision) async => receipts.add(revision);
  @override
  Future<bool> submit(int revision, GuideAction action) async {
    commands.add((revision, action));
    return response ?? Future.value(accept);
  }

  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(AriesGuides(host: this));
    await tester.pumpAndSettle();
  }

  Future<void> show(WidgetTester tester, GuideFrame next) async {
    frame = next;
    (tester.state(find.byType(AriesGuides)) as GuideListener).changed(next);
    await tester.pumpAndSettle();
  }
}

GuideFrame _step(int revision, GuidePage page, {bool firstRun = true}) =>
    GuideFrame(
      revision: revision,
      page: page,
      firstRun: firstRun,
      palette: samplePalette(),
    );

GuideRelease _release({
  bool detail = false,
  List<String> sources = const ['direct', 'mirror'],
}) => GuideRelease(
  version: 'v5',
  title: 'Aries',
  date: '2026-10-20',
  prerelease: true,
  sources: sources,
  notes: detail ? 'Line one\nLine two' : null,
);

GuideFrame _history(int revision, List<GuideRelease> items, {String? error}) =>
    GuideFrame(
      revision: revision,
      page: GuidePage.history,
      palette: samplePalette(),
      history: GuideHistory(
        items: items,
        loading: false,
        hasMore: true,
        includePrerelease: items.isNotEmpty,
        error: error,
      ),
    );

Future<void> _tap(WidgetTester tester, String label) async {
  final target = find.text(label);
  if (target.hitTestable().evaluate().isEmpty) {
    await tester.scrollUntilVisible(
      target,
      160,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.ensureVisible(target);
    await tester.pumpAndSettle();
  }
  await tester.tap(target);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'each feedback row previews one plain text part and never invokes sharing',
    (tester) async {
      final host = _Host(_step(1, GuidePage.feedback, firstRun: false));
      await host.open(tester);
      var revision = 1;
      for (final (name, part) in [
        (GuideCopy.logs, FeedbackPart.logs),
        (GuideCopy.lastTask, FeedbackPart.lastTask),
        (GuideCopy.device, FeedbackPart.environment),
      ]) {
        await _tap(tester, name);
        final command = host.commands.last.$2;
        expect(command.command, GuideCommand.previewFeedback);
        expect(command.flag, isNull);
        expect(command.part, part);
        final text = '${part.name} [open](https://example.test/) 令牌已隐藏';
        final detail = _step(
          ++revision,
          GuidePage.feedbackDetail,
          firstRun: false,
        )..feedback = FeedbackPreview(part: part, failed: false, content: text);
        await host.show(tester, detail);
        expect(find.text(name), findsOneWidget);
        expect(find.text(text), findsOneWidget);
        expect(find.text(GuideCopy.export), findsNothing);
        await tester.tap(find.byIcon(Icons.arrow_back_rounded));
        await tester.pumpAndSettle();
        expect(host.commands.last.$2.command, GuideCommand.back);
        await host.show(
          tester,
          _step(++revision, GuidePage.feedback, firstRun: false),
        );
        expect(find.text(text, skipOffstage: false), findsNothing);
      }
      expect(
        host.commands.any((e) => e.$2.command == GuideCommand.exportFeedback),
        isFalse,
      );
    },
  );

  testWidgets('feedback errors allow a retry and an explicit back only', (
    tester,
  ) async {
    final host = _Host(
      _step(1, GuidePage.feedbackDetail, firstRun: false)
        ..feedback = FeedbackPreview(part: FeedbackPart.logs, failed: true),
    );
    await host.open(tester);
    expect(find.text(GuideCopy.previewFailed), findsOneWidget);
    await _tap(tester, GuideCopy.retry);
    expect(host.commands.single.$2.command, GuideCommand.retry);
    await host.show(
      tester,
      _step(2, GuidePage.feedbackDetail, firstRun: false)
        ..feedback = FeedbackPreview(
          part: FeedbackPart.logs,
          failed: false,
          content: '一行日志\n' * 1200 + '末尾',
        ),
    );
    final list = find.byType(Scrollable).first;
    await tester.scrollUntilVisible(
      find.textContaining('末尾'),
      4000,
      scrollable: list,
      maxScrolls: 18,
    );
    expect(find.textContaining('末尾'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'check updates retains its state and color across opening feedback and returning',
    (tester) async {
      GuideFrame about(int revision) => GuideFrame(
        revision: revision,
        page: GuidePage.about,
        palette: samplePalette(),
        about: GuideAbout(
          version: '1',
          promptVersion: '8',
          checking: false,
          current: false,
        ),
      );
      final host = _Host(about(1));
      await tester.pumpWidget(AriesGuides(host: host));
      await tester.pump();
      final button = find.byKey(const ValueKey('check-updates'));
      void expectFinalStyle() {
        final theme = ariesTheme(host.frame.palette);
        final material = tester.widget<Material>(
          find.descendant(of: button, matching: find.byType(Material)).first,
        );
        expect(material.color, theme.colorScheme.primary);
        expect(
          material.shape,
          theme.filledButtonTheme.style!.shape!.resolve({}),
        );
      }

      expectFinalStyle();
      await tester.pump(const Duration(milliseconds: 85));
      expectFinalStyle();
      await tester.pumpAndSettle();
      final State state = tester.state(button);
      final pending = Completer<bool>();
      host.response = pending.future;
      await tester.tap(find.text(GuideCopy.feedback));
      await tester.pump();
      expect(tester.widget<FilledButton>(button).enabled, isTrue);
      pending.complete(true);
      await tester.pumpAndSettle();
      await host.show(tester, _step(2, GuidePage.feedback, firstRun: false));
      expect(state.mounted, isTrue);
      await host.show(tester, about(3));
      expect(tester.state(button), same(state));
      expectFinalStyle();
      await _tap(tester, GuideCopy.check);
      expect(host.commands.last.$1, 3);
      expect(host.commands.last.$2.command, GuideCommand.checkUpdates);
    },
  );

  testWidgets(
    'welcome cannot grant consent, and leaving the agreement clears the check',
    (tester) async {
      final host = _Host(_step(1, GuidePage.welcome));
      await host.open(tester);
      expect(host.receipts, [1]);
      expect(find.byIcon(Icons.arrow_back_rounded), findsNothing);
      await _tap(tester, GuideCopy.next);
      expect(host.commands.single.$2.command, GuideCommand.next);
      await host.show(tester, _step(2, GuidePage.agreement));
      expect(
        tester.widget<FilledButton>(find.byType(FilledButton)).onPressed,
        isNull,
      );
      expect(host.commands, hasLength(1));
      await _tap(tester, GuideCopy.checkbox);
      expect(host.commands, hasLength(1));
      await _tap(tester, GuideCopy.readAll);
      expect(host.commands.last.$2.command, GuideCommand.terms);

      const terms = '一、协议\n第一段。\n\n二、隐私\n最后一段。';
      await host.show(tester, _step(3, GuidePage.terms)..terms = terms);
      expect(
        tester
            .widget<SelectableText>(find.byType(SelectableText))
            .textSpan!
            .toPlainText(),
        terms,
      );
      expect(find.byType(Checkbox), findsNothing);
      await tester.tap(find.byIcon(Icons.arrow_back_rounded));
      await tester.pumpAndSettle();
      expect(host.commands.last.$2.command, GuideCommand.back);

      await host.show(tester, _step(4, GuidePage.agreement));
      expect(
        tester.widget<FilledButton>(find.byType(FilledButton)).onPressed,
        isNull,
      );
      expect(host.commands, hasLength(3));
      await _tap(tester, GuideCopy.checkbox);
      await _tap(tester, GuideCopy.accept);
      final (revision, action) = host.commands.last;
      expect(revision, 4);
      expect(action.command, GuideCommand.accept);
      expect(action.flag, isTrue);
    },
  );

  testWidgets(
    'read-only settings cannot accept, and late frames cannot restore first run',
    (tester) async {
      final host = _Host(_step(6, GuidePage.agreement, firstRun: false));
      await host.open(tester);
      await host.show(tester, _step(4, GuidePage.agreement));
      expect(host.receipts, [6]);
      expect(find.byType(Checkbox), findsNothing);
      expect(find.text(GuideCopy.accept), findsNothing);
      await _tap(tester, GuideCopy.close);
      expect(host.commands.single.$2.command, GuideCommand.finish);
    },
  );

  testWidgets('optional Shizuku permission can be requested alone', (
    tester,
  ) async {
    GuideFrame screen(int revision, bool? granted) =>
        _step(revision, GuidePage.permissions)
          ..permissions = GuidePermissions(
            accessibility: true,
            overlay: true,
            microphone: true,
            shizuku: granted,
          );
    final host = _Host(screen(1, null));
    await host.open(tester);
    expect(find.text('Shizuku'), findsNothing);
    await host.show(tester, screen(2, false));
    expect(find.text(GuideCopy.configure), findsNothing);
    expect(host.commands, isEmpty);
    await _tap(tester, 'Shizuku');
    expect(host.commands.single.$2.command, GuideCommand.shizuku);
    await host.show(tester, screen(3, true));
    expect(find.text(GuideCopy.ready), findsNWidgets(4));
    expect(host.commands.length, 1);
  });

  testWidgets(
    'permission rows use observed grants and never start automatic configuration',
    (tester) async {
      final host = _Host(
        _step(1, GuidePage.permissions)
          ..permissions = GuidePermissions(
            accessibility: true,
            overlay: false,
            microphone: false,
          ),
      );
      await host.open(tester);
      expect(find.text(GuideCopy.ready), findsOneWidget);
      expect(host.commands, isEmpty);
      await _tap(tester, GuideCopy.overlay);
      expect(host.commands.single.$2.command, GuideCommand.overlay);
      await _tap(tester, GuideCopy.microphone);
      expect(host.commands.last.$2.command, GuideCommand.microphone);
      await _tap(tester, GuideCopy.later);
      expect(host.commands.last.$2.command, GuideCommand.finish);
      await host.show(
        tester,
        _step(2, GuidePage.permissions)
          ..permissions = GuidePermissions(
            accessibility: true,
            overlay: true,
            microphone: true,
          ),
      );
      expect(find.text(GuideCopy.configure), findsNothing);
      await _tap(tester, GuideCopy.start);
      expect(host.commands, hasLength(4));
      expect(host.commands.last.$2.command, GuideCommand.finish);
    },
  );

  testWidgets(
    'feedback needs a new confirmation and a busy export cannot run twice',
    (tester) async {
      final host = _Host(
        GuideFrame(
          revision: 1,
          page: GuidePage.about,
          palette: samplePalette(),
          about: GuideAbout(
            version: '1',
            promptVersion: '8',
            checking: false,
            current: false,
          ),
        ),
      );
      await host.open(tester);
      await _tap(tester, GuideCopy.feedback);
      expect(host.commands.single.$2.command, GuideCommand.feedback);
      await host.show(tester, _step(2, GuidePage.feedback));
      expect(host.commands, hasLength(1));
      final request = Completer<bool>();
      host.response = request.future;
      await tester.tap(find.text(GuideCopy.export));
      await tester.pump();
      await tester.tap(find.text(GuideCopy.exporting), warnIfMissed: false);
      await tester.pump();
      expect(host.commands, hasLength(2));
      final (revision, action) = host.commands.last;
      expect(revision, 2);
      expect(action.command, GuideCommand.exportFeedback);
      expect(action.flag, isTrue);
      request.complete(true);
      await tester.pumpAndSettle();
    },
  );

  testWidgets(
    'a preview-only page still offers older releases and retries are explicit',
    (tester) async {
      final host = _Host(_history(1, []));
      await host.open(tester);
      await _tap(tester, GuideCopy.filter);
      expect(host.commands.single.$2.command, GuideCommand.prerelease);
      expect(host.commands.single.$2.flag, isTrue);
      await _tap(tester, GuideCopy.more);
      expect(host.commands.last.$2.command, GuideCommand.more);
      await host.show(tester, _history(2, [], error: 'offline'));
      expect(find.text(GuideCopy.more), findsNothing);
      expect(find.text('offline'), findsOneWidget);
      await _tap(tester, GuideCopy.retry);
      expect(host.commands.last.$2.command, GuideCommand.retry);
    },
  );

  testWidgets(
    'a mirror selection is bound to the displayed revision and release index',
    (tester) async {
      final host = _Host(_history(1, [_release()]));
      await host.open(tester);
      await _tap(tester, GuideCopy.download);
      expect(host.commands, isEmpty);
      expect(find.text(GuideCopy.chooseSource), findsOneWidget);
      await host.show(tester, _history(2, [_release()]));
      expect(find.text(GuideCopy.chooseSource), findsNothing);
      await _tap(tester, GuideCopy.download);
      await _tap(tester, 'mirror');
      final (revision, action) = host.commands.single;
      expect(revision, 2);
      expect(action.command, GuideCommand.download);
      expect((action.item, action.source), (0, 1));
      await _tap(tester, GuideCopy.notes);
      expect(host.commands.last.$2.item, 0);
      expect(host.commands.last.$2.command, GuideCommand.notes);

      await host.show(
        tester,
        GuideFrame(
          revision: 3,
          page: GuidePage.release,
          palette: samplePalette(),
          release: _release(detail: true, sources: ['direct']),
        ),
      );
      expect(
        tester.widget<SelectableText>(find.byType(SelectableText)).data,
        'Line one\nLine two',
      );
      host.accept = false;
      await _tap(tester, GuideCopy.download);
      expect(host.commands, hasLength(3));
      expect(host.commands.last.$2.item, isNull);
      expect(host.commands.last.$2.source, isNull);
      expect(find.text(GuideCopy.changed), findsOneWidget);
    },
  );

  testWidgets('large text on a narrow dark screen keeps actions reachable', (
    tester,
  ) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(320, 568);
    tester.platformDispatcher.textScaleFactorTestValue = 1.6;
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    final host = _Host(
      _step(1, GuidePage.agreement)..palette = samplePalette(dark: true),
    );
    await host.open(tester);
    await _tap(tester, GuideCopy.checkbox);
    await _tap(tester, GuideCopy.accept);
    expect(host.commands.single.$2.command, GuideCommand.accept);
    await host.show(
      tester,
      _step(2, GuidePage.permissions)
        ..palette = samplePalette(dark: true)
        ..permissions = GuidePermissions(
          accessibility: false,
          overlay: false,
          microphone: false,
        ),
    );
    await _tap(tester, GuideCopy.later);
    expect(host.commands.last.$2.command, GuideCommand.finish);
    expect(tester.takeException(), isNull);
  });
}
