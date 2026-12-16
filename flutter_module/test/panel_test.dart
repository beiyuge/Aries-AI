import 'dart:async';

import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/automation/panel.dart';
import 'package:aries_ui/features/automation/panel_copy.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'task_page_test.dart' show samplePalette;

PanelFrame preferences({
  int revision = 1,
  bool editable = true,
  bool? local = false,
  bool dark = false,
}) => PanelFrame(
  revision: revision,
  palette: samplePalette(dark: dark),
  page: PanelPage.preferences,
  summary: '界面操作权限已就绪',
  badge: '已就绪',
  editable: editable,
  level: 'BALANCED',
  reasoning: 'medium',
  countdown: false,
  local: local,
);

class FakePanel extends PanelHost {
  FakePanel(this.frame);
  PanelFrame frame;
  bool offline = false;
  Future<bool>? reply;
  final events = <(int, PanelCommand, String)>[];
  final seen = <int>[];

  @override
  Future<PanelFrame> attach() async {
    if (offline) throw StateError('offline');
    return frame;
  }

  @override
  Future<void> displayed(int revision) async {
    seen.add(revision);
  }

  @override
  Future<bool> submit(int revision, PanelCommand command, String value) async {
    events.add((revision, command, value));
    return reply ?? Future.value(true);
  }
}

Future<void> show(WidgetTester tester, FakePanel host) async {
  await tester.pumpWidget(AutomationPanel(host: host));
  await tester.pumpAndSettle();
}

Future<void> tap(WidgetTester tester, String label) async {
  final target = find.text(label);
  await tester.ensureVisible(target);
  await tester.pumpAndSettle();
  await tester.tap(target);
  await tester.pumpAndSettle();
}

Future<void> update(WidgetTester tester, PanelFrame frame) async {
  (tester.state(find.byType(AutomationPanel)) as PanelListener).changed(frame);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'full needs explicit confirmation and cancel does not change policy',
    (tester) async {
      final host = FakePanel(preferences());
      await show(tester, host);
      expect(host.seen, [1]);
      expect(find.text('执行模式'), findsNothing);
      for (final name in ['自动执行', '自动化思考强度', '谨慎', '均衡', '便捷', '完全']) {
        expect(find.text(name), findsOneWidget);
      }
      await tap(tester, '完全');
      expect(host.events, isEmpty);
      expect(find.text(PanelCopy.warning), findsOneWidget);
      await tap(tester, '取消');
      expect(host.events, isEmpty);
      await tap(tester, '完全');
      await tap(tester, PanelCopy.enable);
      expect(host.events.single, (1, PanelCommand.confirmFull, ''));
      expect(
        tester
            .widget<RadioGroup<String>>(find.byType(RadioGroup<String>))
            .groupValue,
        'BALANCED',
      );
    },
  );

  testWidgets(
    'a task starting invalidates an open warning and freezes all controls',
    (tester) async {
      final host = FakePanel(preferences());
      await show(tester, host);
      await tap(tester, '完全');
      await update(tester, preferences(revision: 2, editable: false));
      await update(tester, preferences());
      expect(host.seen, [1, 2]);
      expect(find.text(PanelCopy.warning), findsNothing);
      expect(find.text(PanelCopy.active), findsOneWidget);
      expect(
        tester.widget<SwitchListTile>(find.byType(SwitchListTile)).onChanged,
        isNull,
      );
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-low')))
            .onSelected,
        isNull,
      );
      expect(host.events, isEmpty);
    },
  );

  testWidgets(
    'level, reasoning and countdown have independent typed commands',
    (tester) async {
      final host = FakePanel(preferences());
      await show(tester, host);
      await tap(tester, '高');
      await tap(tester, '谨慎');
      await tap(tester, '便捷');
      await tap(tester, PanelCopy.countdown);
      expect(host.events, [
        (1, PanelCommand.reasoning, 'high'),
        (1, PanelCommand.level, 'CAUTIOUS'),
        (1, PanelCommand.level, 'CONVENIENT'),
        (1, PanelCommand.countdown, 'true'),
      ]);
      await update(tester, preferences(revision: 2, local: true));
      expect(find.text(PanelCopy.localNote), findsOneWidget);
      expect(find.byType(ChoiceChip), findsNothing);
      await update(tester, preferences(revision: 3, local: null));
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-medium')))
            .onSelected,
        isNull,
      );
    },
  );

  testWidgets(
    'a rejected write refreshes the acknowledged value without saving twice',
    (tester) async {
      final ack = Completer<bool>();
      final host = FakePanel(preferences())..reply = ack.future;
      await show(tester, host);
      await tap(tester, '低');
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-high')))
            .onSelected,
        isNull,
      );
      host.frame = preferences(revision: 2);
      ack.complete(false);
      await tester.pumpAndSettle();
      expect(host.events.length, 1);
      expect(host.seen.last, 2);
      expect(find.text(PanelCopy.changed), findsOneWidget);
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-medium')))
            .selected,
        isTrue,
      );
    },
  );

  testWidgets(
    'permission actions only appear when provided and no permission is requested on arrival',
    (tester) async {
      final frame = PanelFrame(
        revision: 1,
        page: PanelPage.console,
        palette: samplePalette(dark: true),
        summary: '需要权限',
        badge: '待补齐',
        editable: false,
        accessibility: '无障碍未连接',
        shizuku: 'Shizuku 未授权',
        permissionAction: '申请授权',
        runId: 'R',
        log: '第一步',
      );
      final host = FakePanel(frame);
      await show(tester, host);
      expect(find.text('Shizuku 模式'), findsNothing);
      expect(host.events, isEmpty);
      await tap(tester, '申请授权');
      await tap(tester, PanelCopy.accessibility);
      await tap(tester, PanelCopy.viewTask);
      await tap(tester, PanelCopy.copy);
      expect(host.events.map((e) => e.$2), [
        PanelCommand.shizuku,
        PanelCommand.accessibility,
        PanelCommand.openTask,
        PanelCommand.copyLog,
      ]);
      await update(
        tester,
        PanelFrame(
          revision: 2,
          page: PanelPage.console,
          palette: samplePalette(),
          summary: '未连接',
          badge: '未连接',
          editable: false,
        ),
      );
      expect(find.text('申请授权'), findsNothing);
      expect(find.text(PanelCopy.copy), findsNothing);
      expect(find.text(PanelCopy.noLogs), findsOneWidget);
      expect(find.text(PanelCopy.viewTask), findsNothing);
    },
  );

  testWidgets('small displays, large text and disconnect recovery', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(320, 580);
    tester.view.devicePixelRatio = 1;
    tester.platformDispatcher.textScaleFactorTestValue = 1.65;
    addTearDown(tester.view.reset);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    final host = FakePanel(preferences(dark: true))..offline = true;
    await show(tester, host);
    host.offline = false;
    await tap(tester, PanelCopy.reconnect);
    await tap(tester, '完全');
    await tap(tester, PanelCopy.cancel);
    expect(tester.takeException(), isNull);
    expect(host.events, isEmpty);
  });
}
