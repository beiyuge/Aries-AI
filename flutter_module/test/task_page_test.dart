import 'dart:async';
import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/design_system/aries_theme.dart';
import 'package:aries_ui/features/automation/task_page.dart';
import 'package:aries_ui/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

TaskPalette samplePalette({bool dark = false}) => TaskPalette(
  primary: 0xffb2e5ed,
  surface: dark ? 0xff000000 : 0xfffefcff,
  onSurface: dark ? 0xffe8edf1 : 0xff182731,
  container: dark ? 0xff212325 : 0xfff7f9fa,
  outline: 0xff809192,
  error: 0xffb42519,
  radius: 18,
  padding: 20,
  gap: 11,
);
TaskFrame frame(
  String status, {
  int sequence = 1,
  int prompt = 0,
  String level = 'BALANCED',
  String message = '正在检查界面',
}) => TaskFrame(
  runId: 'task-1',
  sequence: sequence,
  goal: '查找一篇文章',
  status: status,
  message: message,
  steps: 3,
  log: '第 3 步  正在检查界面',
  startedAt: 1000,
  promptId: prompt,
  level: level,
);

class FakeHost extends TaskHost {
  FakeHost(this.current);
  TaskFrame current;
  bool available = true;
  bool accepted = true;
  Future<void>? receipt;
  Future<bool>? submission;
  Future<TaskFrame>? attaching;
  Future<TaskPalette>? colors;
  final displayedFrames = <(String, int)>[];
  @override
  Future<void> displayed(String runId, int sequence) async {
    displayedFrames.add((runId, sequence));
    await receipt;
  }

  final events = <(String, int, int, TaskCommand, String)>[];
  @override
  Future<TaskPalette> palette() async =>
      colors ?? Future.value(samplePalette());
  @override
  Future<TaskFrame> attach() async {
    if (!available) throw StateError('offline');
    return attaching ?? Future.value(current);
  }

  @override
  Future<bool> submit(
    String runId,
    int sequence,
    int promptId,
    TaskCommand command,
    String text,
  ) async {
    events.add((runId, sequence, promptId, command, text));
    return submission ?? Future.value(accepted);
  }
}

void main() {
  test('theme preserves surface, readable controls and AMOLED', () {
    for (final dark in [true, false]) {
      final p = samplePalette(dark: dark);
      final colors = ariesTheme(p).colorScheme;
      expect(colors.surface, Color(p.surface));
      expect(colors.brightness, dark ? Brightness.dark : Brightness.light);
      expect(
        contrast(colors.onSurface, colors.surface),
        greaterThanOrEqualTo(4.5),
      );
      expect(
        contrast(colors.onPrimary, colors.primary),
        greaterThanOrEqualTo(4.5),
      );
      expect(
        contrast(colors.primary, colors.surface),
        greaterThanOrEqualTo(4.5),
      );
    }
  });
  testWidgets('editing controls use the host language', (tester) async {
    await tester.pumpWidget(
      AriesTasks(host: FakeHost(frame('WAITING_INPUT', prompt: 1))),
    );
    await tester.pump();
    final context = tester.element(find.byType(TextField));
    expect(Localizations.localeOf(context), const Locale('zh', 'CN'));
    expect(MaterialLocalizations.of(context).copyButtonLabel, '复制');
  });

  testWidgets(
    'initial handshake, pause, cancel and back identify the originating task',
    (tester) async {
      final host = FakeHost(frame('RUNNING', sequence: 8));
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pump();
      expect(find.text('正在执行'), findsOneWidget);
      expect(host.displayedFrames, [('task-1', 8)]);
      await tester.tap(find.text('暂停'));
      await tester.pump();
      await tester.tap(find.text('停止任务'));
      await tester.pump();
      await tester.tap(find.byTooltip('返回'));
      await tester.pump();
      expect(host.events, [
        ('task-1', 8, 0, TaskCommand.pause, ''),
        ('task-1', 8, 0, TaskCommand.cancel, ''),
        ('task-1', 8, 0, TaskCommand.back, ''),
      ]);
    },
  );
  testWidgets(
    'task details show the confirmation policy without device driver settings',
    (tester) async {
      for (final (level, name) in [
        ('CAUTIOUS', '谨慎'),
        ('BALANCED', '均衡'),
        ('CONVENIENT', '便捷'),
        ('SMART', '智能'),
        ('FULL', '完全'),
      ]) {
        await tester.pumpWidget(
          MaterialApp(
            home: TaskPage(
              frame: frame('RUNNING', level: level),
              palette: samplePalette(),
              send: (_, _, _) async => true,
            ),
          ),
        );
        await tester.pump();
        expect(find.textContaining('$name策略'), findsOneWidget);
        expect(find.textContaining(RegExp('无障碍|Shizuku|后台虚拟屏')), findsNothing);
        expect(find.text('暂停'), findsOneWidget);
      }
    },
  );
  testWidgets('answer uses the current prompt and ignores blank submissions', (
    tester,
  ) async {
    final host = FakeHost(frame('WAITING_INPUT', sequence: 7, prompt: 7));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    await tester.tap(find.text('提交回答'));
    await tester.pump();
    expect(host.events, isEmpty);
    await tester.enterText(find.byType(TextField), '  明早  ');
    await tester.pump();
    await tester.tap(find.text('提交回答'));
    await tester.pump();
    expect(host.events.single, ('task-1', 7, 7, TaskCommand.answer, '明早'));
  });
  testWidgets('answers are cleared when the question changes', (tester) async {
    Future<void> draw(int id) async {
      await tester.pumpWidget(
        MaterialApp(
          home: TaskPage(
            frame: frame('WAITING_INPUT', sequence: id, prompt: id),
            palette: samplePalette(),
            send: (_, _, _) async => true,
          ),
        ),
      );
      await tester.pump();
    }

    await draw(4);
    await tester.enterText(find.byType(TextField), 'will not carry over');
    await draw(5);
    expect(find.text('will not carry over'), findsNothing);
    expect(tester.takeException(), isNull);
  });
  for (final pair in {
    'TAKE_OVER': '已处理，继续',
    'WAITING_CONFIRM': '仅允许本次',
    'VERIFY': '已核实，继续',
  }.entries) {
    testWidgets('explicit response and rejection for ${pair.key}', (
      tester,
    ) async {
      final host = FakeHost(frame(pair.key, sequence: 5, prompt: 5));
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pumpAndSettle();
      await tester.tap(find.text(pair.value));
      await tester.pump();
      await tester.tap(find.text('拒绝并停止'));
      await tester.pump();
      expect(host.events.map((e) => e.$4), [
        TaskCommand.answer,
        TaskCommand.reject,
      ]);
    });
  }
  testWidgets(
    'a stale reply refreshes the frame instead of reissuing the action',
    (tester) async {
      final host = FakeHost(frame('PAUSED', sequence: 3))..accepted = false;
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pumpAndSettle();
      host.current = frame('INTERRUPTED', sequence: 4);
      await tester.tap(find.text('继续'));
      await tester.pumpAndSettle();
      expect(host.events.single.$4, TaskCommand.resume);
      expect(find.text('任务已中断'), findsOneWidget);
      expect(host.displayedFrames, [('task-1', 3), ('task-1', 4)]);
      expect(find.text('继续'), findsNothing);
    },
  );
  for (final entry in {'STOP': '已停止', 'TIMEOUT': '已超时'}.entries) {
    testWidgets('displays the distinct terminal reason ${entry.key}', (
      tester,
    ) async {
      final host = FakeHost(frame(entry.key, message: '列表不能继续向指定方向滚动'));
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pumpAndSettle();
      expect(find.text(entry.value), findsOneWidget);
      expect(find.text(host.current.message), findsOneWidget);
      expect(find.text('开始新任务'), findsOneWidget);
      expect(find.text('停止任务'), findsNothing);
      expect(host.events, isEmpty);
    });
  }
  testWidgets('an alarm handoff is final without claiming the alarm was set', (
    tester,
  ) async {
    final host = FakeHost(frame('SUBMITTED', message: '请在系统时钟中核实 07:30 的闹钟。'));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    expect(find.text('已提交给系统时钟'), findsOneWidget);
    expect(find.text(host.current.message), findsOneWidget);
    expect(find.text('任务已完成'), findsNothing);
    expect(find.text('停止任务'), findsNothing);
    expect(find.text('开始新任务'), findsOneWidget);
    expect(host.events, isEmpty);
  });
  testWidgets('a restored reading has one status label', (tester) async {
    final host = FakeHost(frame('OBSERVED', message: '已读取页面文字'));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    expect(find.text('已读取页面文字'), findsOneWidget);
    expect(find.text('开始新任务'), findsOneWidget);
    expect(host.events, isEmpty);
  });

  testWidgets('screen excerpts show a reading, never a verified operation', (
    tester,
  ) async {
    final host = FakeHost(frame('OBSERVED', message: '本次画面可见\n· 美食\n· 城南面包店'));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    expect(find.text('已读取页面文字'), findsOneWidget);
    expect(find.text(host.current.message), findsOneWidget);
    expect(find.text('任务已完成'), findsNothing);
    expect(find.text('模型报告已完成'), findsNothing);
    expect(find.byIcon(Icons.check_circle_outline), findsNothing);
    expect(find.text('开始新任务'), findsOneWidget);
    expect(host.events, isEmpty);
  });
  testWidgets(
    'model completion is unverified, logs are collapsed and next is explicit',
    (tester) async {
      final host = FakeHost(frame('MODEL_REPORTED_COMPLETE', message: '已找到'));
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pumpAndSettle();
      expect(find.text('模型报告已完成'), findsOneWidget);
      expect(find.text('请在目标应用中核实实际结果。'), findsOneWidget);
      expect(find.text('任务已完成'), findsNothing);
      expect(find.text(host.current.log), findsNothing);
      await tester.tap(find.text('展开'));
      await tester.pumpAndSettle();
      expect(find.text(host.current.log), findsOneWidget);
      await tester.tap(find.text('开始新任务'));
      await tester.pump();
      expect(host.events.single.$4, TaskCommand.next);
    },
  );
  testWidgets('reconnecting does not start a new task', (tester) async {
    final host = FakeHost(frame('PAUSED'))..available = false;
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    host.available = true;
    await tester.tap(find.text('重新连接任务'));
    await tester.pumpAndSettle();
    expect(find.text('已暂停'), findsOneWidget);
    expect(host.events, isEmpty);
  });
  testWidgets('an in-flight answer cannot be submitted twice', (tester) async {
    final response = Completer<bool>();
    int count = 0;
    await tester.pumpWidget(
      MaterialApp(
        home: TaskPage(
          frame: frame('WAITING_CONFIRM', prompt: 1),
          palette: samplePalette(),
          send: (_, _, _) {
            count++;
            return response.future;
          },
        ),
      ),
    );
    await tester.tap(find.text('仅允许本次'));
    await tester.tap(find.text('仅允许本次'));
    await tester.pump();
    expect(count, 1);
    response.complete(true);
    await tester.pumpAndSettle();
  });
  testWidgets('long prompt fits a compact dark phone with large text', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(320, 568);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final p = samplePalette(dark: true);
    await tester.pumpWidget(
      MaterialApp(
        theme: ariesTheme(p),
        home: MediaQuery(
          data: const MediaQueryData(textScaler: TextScaler.linear(1.6)),
          child: TaskPage(
            frame: frame('WAITING_CONFIRM', prompt: 2, message: '检查页面。' * 100),
            palette: p,
            send: (_, _, _) async => true,
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.text('拒绝并停止'), findsOneWidget);
  });
  testWidgets('late receipt failure cannot disconnect a newer question', (
    tester,
  ) async {
    final ack = Completer<void>();
    final host = FakeHost(frame('PAUSED'))..receipt = ack.future;
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pump();
    host.receipt = null;
    final listener = tester.state(find.byType(AriesTasks)) as TaskListener;
    listener.changed(frame('WAITING_INPUT', sequence: 2, prompt: 7));
    await tester.pump();
    ack.completeError(StateError('stale'));
    await tester.pumpAndSettle();
    expect(find.text('重新连接任务'), findsNothing);
    expect(find.text('提交回答'), findsOneWidget);
    expect(host.displayedFrames, [('task-1', 1), ('task-1', 2)]);
  });
  testWidgets(
    'reconnect keeps the same draft and never replays an uncertain reply',
    (tester) async {
      final host = FakeHost(frame('WAITING_INPUT', prompt: 5));
      await tester.pumpWidget(AriesTasks(host: host));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), '明天上午十点');
      await tester.pump();
      final reply = Completer<bool>();
      host.submission = reply.future;
      await tester.tap(find.text('提交回答'));
      reply.completeError(StateError('lost'));
      await tester.pumpAndSettle();
      expect(find.text('重新连接任务'), findsOneWidget);
      host.current = frame('WAITING_INPUT', prompt: 5, sequence: 2);
      await tester.tap(find.text('重新连接任务'));
      await tester.pumpAndSettle();
      expect(find.text('明天上午十点'), findsOneWidget);
      expect(host.events.length, 1);
      expect(find.byType(SnackBar), findsNothing);
      final listener = tester.state(find.byType(AriesTasks)) as TaskListener;
      listener.changed(frame('WAITING_INPUT', sequence: 3, prompt: 6));
      await tester.pumpAndSettle();
      expect(find.text('明天上午十点'), findsNothing);
    },
  );
  testWidgets('one layout receipt when a task and palette arrive together', (
    tester,
  ) async {
    final first = Completer<TaskPalette>();
    final host = FakeHost(frame('PAUSED', sequence: 2))..colors = first.future;
    await tester.pumpWidget(AriesTasks(host: host));
    final listener = tester.state(find.byType(AriesTasks)) as TaskListener;
    listener.changed(frame('WAITING_CONFIRM', sequence: 5, prompt: 5));
    listener.appearance(samplePalette(dark: true));
    first.complete(samplePalette());
    await tester.pumpAndSettle();
    expect(host.displayedFrames, [('task-1', 5)]);
    expect(
      Theme.of(tester.element(find.byType(TaskPage))).brightness,
      Brightness.dark,
    );
    expect(find.text('仅允许本次'), findsOneWidget);
    expect(find.text('继续'), findsNothing);
  });
  testWidgets('unknown or incomplete states cannot dispatch a guessed action', (
    tester,
  ) async {
    final host = FakeHost(frame('FUTURE_STATUS'));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    expect(find.text('暂停'), findsNothing);
    final listener = tester.state(find.byType(AriesTasks)) as TaskListener;
    listener.changed(frame('WAITING_CONFIRM', sequence: 2));
    await tester.pumpAndSettle();
    await tester.tap(find.text('仅允许本次'));
    await tester.pump();
    expect(host.events, isEmpty);
  });
  testWidgets('an empty prompt can still be explicitly rejected', (
    tester,
  ) async {
    final host = FakeHost(frame('WAITING_INPUT', prompt: 2));
    await tester.pumpWidget(AriesTasks(host: host));
    await tester.pumpAndSettle();
    await tester.tap(find.text('拒绝并停止'));
    await tester.pump();
    expect(host.events.single.$4, TaskCommand.reject);
  });
}
