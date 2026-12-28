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
  bool autoStart = false,
  SettingsDestination page = SettingsDestination.automation,
  String level = 'BALANCED',
  bool local = false,
  bool dark = false,
  bool choosingEffort = false,
  String effort = 'medium',
}) => SettingsFrame(
  revision: revision,
  page: page,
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
    reasoning: effort,
    choosingEffort: choosingEffort,
    autoStart: autoStart,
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

final effortButton = find.byKey(const ValueKey('settings-effort'));
final sheet = find.byKey(const ValueKey('settings-effort-sheet'));
void main() {
  testWidgets(
    'effort slides up, marks one choice and never shifts the preference',
    (tester) async {
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      expect(find.text('low'), findsNothing);
      expect(sheet, findsNothing);
      final launch = tester.getRect(effortButton);
      await tester.tap(effortButton);
      await tester.pumpAndSettle();
      expect(host.events.single, (1, SettingsCommand.reasoningMenu, ''));
      host.current = preferences(revision: 2, choosingEffort: true);
      (tester.state(find.byType(AriesHome)) as HomeListener).changed(host.home);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 45));
      final opening = tester.getTopLeft(sheet).dy;
      await tester.pumpAndSettle();
      expect(tester.getTopLeft(sheet).dy, lessThan(opening));
      expect(tester.getRect(effortButton), launch);
      for (final effort in AutomationCopy.efforts) {
        final item = find.byKey(ValueKey('effort-$effort'));
        expect(tester.widget<ListTile>(item).selected, effort == 'medium');
      }
      await tester.tapAt(const Offset(6, 6));
      await tester.pumpAndSettle();
      expect(host.events.last, (2, SettingsCommand.reasoningMenu, ''));
      await update(tester, preferences(revision: 3));
      expect(sheet, findsNothing);
      expect(tester.getRect(effortButton), launch);
      expect(host.events, hasLength(2));
    },
  );

  testWidgets(
    'short screens reveal ultra and a running task removes the chooser',
    (tester) async {
      tester.view.physicalSize = const Size(320, 360);
      tester.view.devicePixelRatio = 1;
      tester.platformDispatcher.textScaleFactorTestValue = 1.6;
      addTearDown(tester.view.reset);
      addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
      final host = SettingsTestHost(preferences(dark: true));
      await show(tester, host);
      await tap(tester, 'medium');
      await update(
        tester,
        preferences(
          revision: 2,
          dark: true,
          choosingEffort: true,
          effort: 'ultra',
        ),
      );
      expect(
        find.byKey(const ValueKey('effort-ultra')).hitTestable(),
        findsOneWidget,
      );
      await update(tester, preferences(revision: 3, editable: false));
      expect(sheet, findsNothing);
      expect(tester.widget<FilledButton>(effortButton).onPressed, isNull);
      expect(host.events, hasLength(1));
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'overview describes actual startup and changes with the active mode',
    (tester) async {
      SettingsFrame overview(int revision, String level, bool autoStart) =>
          preferences(
            revision: revision,
            level: level,
            autoStart: autoStart,
            editable: false,
            page: SettingsDestination.home,
          );
      final host = SettingsTestHost(overview(1, 'BALANCED', true));
      await show(tester, host);
      expect(find.text('均衡 · 普通任务倒计时启动'), findsOneWidget);
      await update(tester, overview(2, 'SMART', true));
      expect(find.text('智能 · 审批通过后自动启动'), findsOneWidget);
      await update(tester, overview(3, 'SMART', false));
      expect(find.text('智能 · 手动启动任务'), findsOneWidget);
      await update(tester, overview(4, 'FULL', true));
      expect(find.text('完全 · 直接启动任务'), findsOneWidget);
      expect(find.textContaining('倒计时'), findsNothing);
      expect(find.byType(RadioListTile<String>), findsNothing);
      expect(host.events, isEmpty);
    },
  );

  testWidgets(
    'confirmation discloses the selected auto-start behavior before opt-in',
    (tester) async {
      final host = SettingsTestHost(preferences(autoStart: true));
      await show(tester, host);
      await tap(tester, '智能');
      expect(find.text(AutomationCopy.smartStartWarning), findsOneWidget);
      expect(find.text(AutomationCopy.smartBody), findsOneWidget);
      await tap(tester, '取消');
      await tap(tester, '完全');
      expect(find.text(AutomationCopy.fullStartWarning), findsOneWidget);
      expect(find.text(AutomationCopy.warningBody), findsOneWidget);
      await tap(tester, AutomationCopy.enable);
      expect(host.events.single, (1, SettingsCommand.confirmFull, ''));
      await update(
        tester,
        preferences(revision: 2, level: 'FULL', autoStart: true),
      );
      expect(find.text(AutomationCopy.immediate), findsOneWidget);
      expect(find.text(AutomationCopy.countdown), findsNothing);
      await tap(tester, AutomationCopy.immediate);
      expect(host.events.last, (2, SettingsCommand.autoStart, 'false'));
    },
  );

  testWidgets(
    'smart requires separate consent and keeps the manual start preference',
    (tester) async {
      final host = SettingsTestHost(preferences());
      await show(tester, host);
      await tap(tester, '智能');
      expect(find.text(AutomationCopy.smartTitle), findsOneWidget);
      expect(find.text(AutomationCopy.warningBody), findsNothing);
      expect(find.text(AutomationCopy.manualStartWarning), findsOneWidget);
      expect(find.text(AutomationCopy.smartStartWarning), findsNothing);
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
      expect(tester.widget<FilledButton>(effortButton).onPressed, isNull);
      expect(host.events, isEmpty);
    },
  );

  testWidgets(
    'level, reasoning and auto-start have independent typed commands',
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
      await tap(tester, 'medium');
      await update(tester, preferences(revision: 2, choosingEffort: true));
      await tap(tester, 'high');
      await update(tester, preferences(revision: 3, effort: 'high'));
      expect(
        find.descendant(of: effortButton, matching: find.text('high')),
        findsOneWidget,
      );
      expect(sheet, findsNothing);
      await tap(tester, '谨慎');
      await tap(tester, '便捷');
      await tap(tester, AutomationCopy.countdown);
      expect(host.events, [
        (1, SettingsCommand.webTools, 'false'),
        (1, SettingsCommand.reasoningMenu, ''),
        (2, SettingsCommand.reasoning, 'high'),
        (3, SettingsCommand.level, 'CAUTIOUS'),
        (3, SettingsCommand.level, 'CONVENIENT'),
        (3, SettingsCommand.autoStart, 'true'),
      ]);
      await update(tester, preferences(revision: 4, local: true));
      expect(find.text(AutomationCopy.localNote), findsOneWidget);
      expect(effortButton, findsNothing);
      await update(tester, preferences(revision: 5, editable: false));
      expect(tester.widget<FilledButton>(effortButton).onPressed, isNull);
    },
  );

  testWidgets(
    'a rejected write refreshes the acknowledged value without saving twice',
    (tester) async {
      final ack = Completer<bool>();
      final host = SettingsTestHost(preferences(choosingEffort: true))
        ..reply = ack.future;
      await show(tester, host);
      await tap(tester, 'low');
      expect(
        find.byKey(const ValueKey('effort-high')).hitTestable(),
        findsNothing,
      );
      host.current = preferences(revision: 2);
      ack.complete(false);
      await tester.pumpAndSettle();
      expect(host.events.length, 1);
      expect(host.seen.last, 2);
      expect(find.text('未能应用设置，请确认当前选项后重试'), findsOneWidget);
      expect(
        find.descendant(of: effortButton, matching: find.text('medium')),
        findsOneWidget,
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
