import 'dart:async';

import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/home/home.dart';
import 'package:aries_ui/features/automation/automation_copy.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'support/settings_test_host.dart';
import 'task_page_test.dart' show samplePalette;

SettingsFrame preferences({
  int revision = 1,
  bool editable = true,
  String level = 'BALANCED',
  bool local = false,
  bool dark = false,
}) => SettingsFrame(
  revision: revision,
  page: SettingsDestination.automation,
  palette: samplePalette(dark: dark),
  embedded: true,
  provider: local ? SettingsProvider.local : SettingsProvider.official,
  providerName: '测试服务',
  account: '',
  model: '',
  status: '',
  positive: false,
  checking: false,
  automation: SettingsAutomation(
    editable: editable,
    level: level,
    reasoning: 'medium',
    countdown: false,
    webTools: true,
    shizukuTools: true,
  ),
);

Future<void> show(WidgetTester tester, SettingsTestHost host) async {
  await tester.pumpWidget(
    AriesHome(host: SettingsHomeHost(host), settingsHost: host),
  );
  await tester.pumpAndSettle();
}

Future<void> tap(WidgetTester tester, String label) async {
  final target = find.text(label);
  await tester.ensureVisible(target);
  await tester.pumpAndSettle();
  await tester.tap(target);
  await tester.pumpAndSettle();
}

Future<void> update(WidgetTester tester, SettingsFrame frame) async {
  final host =
      tester.widget<AriesHome>(find.byType(AriesHome)).settingsHost!
          as SettingsTestHost;
  host.current = frame;
  (tester.state(find.byType(AriesHome)) as HomeListener).changed(host.home);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'smart requires separate consent and keeps the manual start preference',
    (tester) async {
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      await tap(tester, '智能');
      expect(find.text(AutomationCopy.smartTitle), findsOneWidget);
      expect(find.text(AutomationCopy.warningBody), findsNothing);
      await tap(tester, '取消');
      expect(host.events, isEmpty);
      await tap(tester, '智能');
      await tap(tester, AutomationCopy.smartEnable);
      expect(host.events.single, (1, SettingsCommand.confirmSmart, ''));
      await update(tester, preferences(revision: 2, level: 'SMART'));
      await tester.ensureVisible(find.text(AutomationCopy.smartStart));
      await tester.pumpAndSettle();
      expect(
        tester
            .widget<SwitchListTile>(
              find.widgetWithText(SwitchListTile, AutomationCopy.smartStart),
            )
            .value,
        isFalse,
      );
      expect(find.text(AutomationCopy.countdownNote), findsNothing);
    },
  );

  testWidgets(
    'full needs explicit confirmation and cancel does not change policy',
    (tester) async {
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      expect(host.seen, [1]);
      expect(find.text('执行模式'), findsNothing);
      for (final name in ['自动执行', '模型思考强度', '谨慎', '均衡', '便捷', '智能', '完全']) {
        expect(find.text(name), findsOneWidget);
      }
      await tap(tester, '完全');
      expect(host.events, isEmpty);
      expect(find.text(AutomationCopy.warning), findsOneWidget);
      await tap(tester, '取消');
      expect(host.events, isEmpty);
      await tap(tester, '完全');
      await tap(tester, AutomationCopy.enable);
      expect(host.events.single, (1, SettingsCommand.confirmFull, ''));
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
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      await tap(tester, '完全');
      await update(tester, preferences(revision: 2, editable: false));
      await update(tester, preferences());
      expect(host.seen, [1, 2]);
      expect(find.text(AutomationCopy.warning), findsNothing);
      expect(find.text(AutomationCopy.active), findsOneWidget);
      expect(
        tester
            .widget<SwitchListTile>(
              find.widgetWithText(SwitchListTile, AutomationCopy.countdown),
            )
            .onChanged,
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
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      await tap(tester, '网页读取与搜索');
      expect(
        tester
            .widget<SwitchListTile>(
              find.widgetWithText(SwitchListTile, 'Shizuku 系统查询'),
            )
            .onChanged,
        isNull,
      );
      await tap(tester, 'high');
      await tap(tester, '谨慎');
      await tap(tester, '便捷');
      await tap(tester, AutomationCopy.countdown);
      expect(host.events, [
        (1, SettingsCommand.webTools, 'false'),
        (1, SettingsCommand.reasoning, 'high'),
        (1, SettingsCommand.level, 'CAUTIOUS'),
        (1, SettingsCommand.level, 'CONVENIENT'),
        (1, SettingsCommand.countdown, 'true'),
      ]);
      await update(tester, preferences(revision: 2, local: true));
      expect(find.text(AutomationCopy.localNote), findsOneWidget);
      expect(find.byType(ChoiceChip), findsNothing);
      await update(tester, preferences(revision: 3, editable: false));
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
      final host = SettingsTestHost(preferences())..reply = ack.future;
      await show(tester, host);
      await tap(tester, 'low');
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-high')))
            .onSelected,
        isNull,
      );
      host.current = preferences(revision: 2);
      ack.complete(false);
      await tester.pumpAndSettle();
      expect(host.events.length, 1);
      expect(host.seen.last, 2);
      expect(find.text('未能应用设置，请确认当前选项后重试'), findsOneWidget);
      expect(
        tester
            .widget<ChoiceChip>(find.byKey(const ValueKey('effort-medium')))
            .selected,
        isTrue,
      );
    },
  );

  testWidgets(
    'the settings page owns preferences and closes a stale full dialog on back',
    (tester) async {
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      expect(find.text('自动化控制中心'), findsNothing);
      expect(find.text('执行记录'), findsNothing);
      await tap(tester, '完全');
      expect(find.text(AutomationCopy.warning), findsOneWidget);
      final root = preferences(revision: 2)
        ..page = SettingsDestination.home
        ..automation = null;
      await update(tester, root);
      expect(find.text(AutomationCopy.warning), findsNothing);
      expect(find.text('自动化偏好'), findsOneWidget);
      expect(host.events, isEmpty);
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
    final host = SettingsTestHost(preferences(dark: true))..offline = true;
    await show(tester, host);
    host.offline = false;
    await tap(tester, '重新连接设置');
    await tap(tester, '完全');
    await tap(tester, AutomationCopy.cancel);
    expect(tester.takeException(), isNull);
    expect(host.events, isEmpty);
  });
}
