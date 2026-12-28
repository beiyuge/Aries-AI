import 'dart:async';
import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/automation/automation_copy.dart';
import 'package:aries_ui/features/home/home.dart';
import 'package:aries_ui/features/home/home_copy.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'task_page_test.dart' show samplePalette;

HomeFrame composer({
  int revision = 1,
  int version = 0,
  int id = 10,
  String draft = '',
  String model = 'Aries',
  bool visible = true,
  bool empty = true,
  bool busy = false,
  bool local = false,
  bool editable = true,
  bool attached = false,
  bool picking = false,
  bool importing = false,
  List<FilePreview>? files,
  bool dark = false,
  String effort = 'default',
  bool effortMenu = false,
  VoicePhase voice = VoicePhase.keyboard,
}) => HomeFrame(
  revision: revision,
  palette: samplePalette(dark: dark),
  activeId: id,
  visible: visible,
  composer: ComposerFrame(
    empty: empty,
    draft: draft,
    version: version,
    model: model,
    files:
        files ??
        [
          if (attached)
            FilePreview(token: 45, name: '说明.txt', bytes: 3456, image: false),
        ],
    picking: picking,
    importing: importing,
    generating: busy,
    voice: voice,
    amplitude: .52,
    local: local,
    editable: editable,
    reasoning: effort,
    choosingEffort: effortMenu,
  ),
);

HomeFrame history({int revision = 1, bool visible = true}) => HomeFrame(
  revision: revision,
  palette: samplePalette(),
  activeId: 10,
  visible: visible,
  history: [
    HistoryPreview(
      id: 10,
      title: '旅行计划',
      preview: '明天出发',
      updatedAt: DateTime.now().millisecondsSinceEpoch,
    ),
    HistoryPreview(id: 20, title: '旅行计划', preview: '读取 README', updatedAt: 5),
  ],
);

class FakeHome extends HomeHost {
  FakeHome(this.frame);
  HomeFrame frame;
  bool offline = false;
  Future<bool>? pending;
  final events = <(int, HomeCommand, int, String)>[];
  final paints = <int>[];
  @override
  Future<HomeFrame> attach() async {
    if (offline) throw StateError('disconnected');
    return frame;
  }

  @override
  Future<void> displayed(int revision) async {
    paints.add(revision);
  }

  @override
  Future<bool> submit(
    int revision,
    HomeCommand command,
    int token,
    String value,
  ) async {
    events.add((revision, command, token, value));
    if (offline) throw StateError('offline');
    return pending ?? Future.value(true);
  }
}

Future<void> show(
  WidgetTester t,
  FakeHome host, {
  double width = 384,
  double height = 680,
  double scale = 1,
}) async {
  t.view.devicePixelRatio = 1;
  t.view.physicalSize = Size(width, height);
  t.platformDispatcher.textScaleFactorTestValue = scale;
  addTearDown(() {
    t.view.resetDevicePixelRatio();
    t.view.resetPhysicalSize();
    t.platformDispatcher.clearTextScaleFactorTestValue();
  });
  await t.pumpWidget(AriesHome(host: host));
  await t.pumpAndSettle();
}

Future<void> update(WidgetTester t, FakeHome host, HomeFrame next) async {
  host.frame = next;
  (t.state(find.byType(AriesHome)) as HomeListener).changed(next);
  await t.pumpAndSettle();
}

Future<void> tap(WidgetTester t, Finder finder) async {
  await t.ensureVisible(finder);
  await t.pumpAndSettle();
  await t.tap(finder);
  await t.pumpAndSettle();
}

Finder get controls => find.byKey(const ValueKey('composer-controls'));
Finder get field => find.byKey(const ValueKey('draft'));
Finder get voice => find.byKey(const ValueKey('voice-capsule'));

HomeFrame alarm({
  int revision = 1,
  int token = 91,
  String input = '10:00',
  bool valid = true,
  bool visible = true,
  bool empty = true,
}) =>
    composer(revision: revision, empty: empty, visible: visible, draft: '原草稿')
      ..alarm = AlarmFrame(
        token: token,
        title: '确认闹钟时间',
        input: input,
        description: valid ? '12月17日 $input 响铃，仅一次。' : '请填写有效时间。',
        invalid: !valid && input.length >= 3,
        valid: valid,
      );

void main() {
  testWidgets(
    'model picker grows above the unchanged draft and commits one enabled provider option',
    (t) async {
      final host = FakeHome(composer(draft: '写到这里', model: 'deepseek-flash'));
      await show(t, host, width: 360, height: 680);
      final button = find.byKey(const ValueKey('composer-model'));
      final location = t.getTopLeft(button);
      final editor = t.widget<TextField>(field).controller;
      await tap(t, button);
      expect(host.events.single, (1, HomeCommand.model, 0, ''));
      final shown = composer(
        revision: 2,
        draft: 'ignored',
        model: 'deepseek-flash',
      );
      shown.composer!.modelMenu = ComposerModels(
        revision: 9,
        loading: false,
        groups: [
          ModelGroup(
            name: '个人',
            active: true,
            models: ['deepseek-flash', 'reasoning'],
          ),
          ModelGroup(
            name: '工作',
            active: false,
            models: ['deepseek-flash', 'vision'],
          ),
        ],
      );
      await update(t, host, shown);
      final menu = find.byKey(const ValueKey('enabled-models'));
      expect(t.getBottomLeft(menu).dy, lessThanOrEqualTo(location.dy));
      expect(t.getTopLeft(button), location);
      expect(find.text('个人'), findsOneWidget);
      expect(find.text('工作'), findsOneWidget);
      expect(find.text('deepseek-flash'), findsNWidgets(3));
      expect(find.byIcon(Icons.check_rounded), findsOneWidget);
      await tap(t, find.text('vision'));
      expect(host.events.last, (2, HomeCommand.chooseModel, 1, 'vision'));
      await update(t, host, composer(revision: 3, model: 'vision'));
      expect(menu, findsNothing);
      expect(find.text('vision'), findsOneWidget);
      expect(t.widget<TextField>(field).controller, same(editor));
      expect(editor!.text, '写到这里');
    },
  );

  testWidgets(
    'compact model menu has a working empty state and a scrollable list',
    (t) async {
      HomeFrame frame(int rev, List<String> models) {
        final next = composer(revision: rev, model: '模型', empty: false);
        next.composer!.modelMenu = ComposerModels(
          revision: 1,
          loading: false,
          groups: [
            if (models.isNotEmpty)
              ModelGroup(name: '提供商', active: true, models: models),
          ],
        );
        return next;
      }

      final host = FakeHome(frame(1, []));
      await show(t, host, width: 320, height: 464, scale: 1.35);
      expect(find.textContaining('还没有启用模型'), findsOneWidget);
      await tap(t, find.text('管理模型'));
      expect(host.events.last.$2, HomeCommand.manageModels);
      await update(t, host, frame(2, List.generate(250, (i) => 'model-$i')));
      final menu = find.byKey(const ValueKey('enabled-models'));
      final list = find.descendant(of: menu, matching: find.byType(ListView));
      await t.drag(list, const Offset(0, -310));
      await t.pumpAndSettle();
      expect(t.takeException(), isNull);
      expect(find.text('管理模型'), findsOneWidget);
      await t.tapAt(t.getCenter(find.byKey(const ValueKey('composer-model'))));
      await t.pumpAndSettle();
      expect(host.events.last.$2, HomeCommand.model);
    },
  );

  testWidgets(
    'the alarm waits for a matching Android preview and confirms only once',
    (t) async {
      final host = FakeHome(alarm());
      await show(t, host);
      final time = find.byKey(const ValueKey('alarm-input'));
      final submit = find.widgetWithText(FilledButton, HomeCopy.alarmConfirm);
      expect(find.textContaining('12月17日 10:00'), findsOneWidget);
      await t.enterText(time, '2367');
      await t.pump();
      expect(host.events.single, (1, HomeCommand.alarmTime, 91, '2367'));
      expect(t.widget<FilledButton>(submit).onPressed, isNull);
      expect(find.textContaining('12月17日'), findsNothing);
      await t.enterText(time, '0815');
      await update(t, host, alarm(revision: 2, input: '2367', valid: false));
      expect(t.widget<TextField>(time).controller!.text, '0815');
      expect(t.widget<FilledButton>(submit).onPressed, isNull);
      await update(t, host, alarm(revision: 3, input: '0815'));
      expect(t.widget<FilledButton>(submit).onPressed, isNotNull);
      final reply = Completer<bool>();
      host.pending = reply.future;
      await t.tap(submit);
      await t.tap(submit);
      await t.pump();
      expect(
        host.events.where((e) => e.$2 == HomeCommand.confirmAlarm).single,
        (3, HomeCommand.confirmAlarm, 91, '0815'),
      );
      reply.complete(true);
      await update(t, host, composer(revision: 4, draft: '原草稿'));
      expect(find.text('原草稿'), findsOneWidget);
      expect(time, findsNothing);
    },
  );

  testWidgets(
    'empty and replacement alarms never reuse time or interact with the draft',
    (t) async {
      final host = FakeHome(alarm(input: '', valid: false));
      await show(t, host, width: 320, height: 338, scale: 1.35);
      final time = find.byKey(const ValueKey('alarm-input'));
      final submit = find.widgetWithText(FilledButton, HomeCopy.alarmConfirm);
      expect(t.widget<FilledButton>(submit).onPressed, isNull);
      await t.enterText(time, '0915');
      await t.pump();
      await update(
        t,
        host,
        alarm(revision: 2, token: 92, input: '11:00', empty: false),
      );
      expect(t.widget<TextField>(time).controller!.text, '11:00');
      await tap(t, find.widgetWithText(TextButton, HomeCopy.cancel));
      expect(host.events.last, (2, HomeCommand.dismissAlarm, 92, '11:00'));
      expect(host.events.map((e) => e.$2), [
        HomeCommand.alarmTime,
        HomeCommand.dismissAlarm,
      ]);
      expect(t.takeException(), isNull);
    },
  );

  testWidgets(
    'a rejected alarm must be reviewed again and cannot replay in background',
    (t) async {
      final host = FakeHome(alarm());
      await show(t, host);
      host.pending = Future.value(false);
      host.frame = alarm(revision: 2, valid: false);
      final submit = find.widgetWithText(FilledButton, HomeCopy.alarmConfirm);
      await tap(t, submit);
      expect(find.text('请填写有效时间。'), findsOneWidget);
      expect(t.widget<FilledButton>(submit).onPressed, isNull);
      await update(t, host, alarm(revision: 3, visible: false));
      expect(t.widget<FilledButton>(submit).onPressed, isNull);
      expect(host.events.length, 1);
    },
  );

  testWidgets(
    'suggestions fill the draft without sending and preserve Chinese input through a palette change',
    (t) async {
      final host = FakeHome(composer(version: 5));
      await show(t, host);
      expect(host.paints.single, 1);
      expect(t.getSize(controls).height, inInclusiveRange(100, 220));
      await tap(t, find.text(HomeCopy.suggestions[2]));
      expect(host.events.single, (
        1,
        HomeCommand.input,
        5,
        HomeCopy.suggestions[2],
      ));
      await t.enterText(field, '明天上午 10 点');
      await update(t, host, composer(revision: 2, version: 5, dark: true));
      expect(t.widget<TextField>(field).controller!.text, '明天上午 10 点');
      await tap(t, find.byTooltip(HomeCopy.send));
      expect(host.events.last, (2, HomeCommand.send, 5, '明天上午 10 点'));
      await update(
        t,
        host,
        composer(revision: 3, version: 6, empty: false, busy: true),
      );
      expect(t.widget<TextField>(field).controller!.text, isEmpty);
      expect(find.text(HomeCopy.title), findsNothing);
      await tap(t, find.byTooltip(HomeCopy.stop));
      expect(host.events.last.$2, HomeCommand.stop);
    },
  );
  testWidgets(
    'a lost send acknowledgement retains the draft and never replays',
    (t) async {
      final host = FakeHome(composer(empty: false));
      await show(t, host);
      await t.enterText(field, '保留输入');
      host.offline = true;
      await tap(t, find.byTooltip(HomeCopy.send));
      expect(find.text(HomeCopy.reconnect), findsOneWidget);
      host.offline = false;
      await tap(t, find.text(HomeCopy.reconnect));
      expect(t.widget<TextField>(field).controller!.text, '保留输入');
      expect(
        host.events.where((event) => event.$2 == HomeCommand.send),
        hasLength(1),
      );
    },
  );
  testWidgets(
    'old draft and stale revisions cannot replace a new conversation',
    (t) async {
      final host = FakeHome(composer(empty: false, draft: '上一个会话'));
      await show(t, host);
      await update(
        t,
        host,
        composer(revision: 3, id: 30, draft: '新会话', version: 2),
      );
      await update(
        t,
        host,
        composer(revision: 2, id: 10, draft: '迟到的替换', version: 1),
      );
      expect(host.paints.last, 3);
      expect(t.widget<TextField>(field).controller!.text, '新会话');
      await update(
        t,
        host,
        composer(revision: 4, visible: false, id: 30, version: 2, draft: '新会话'),
      );
      await tap(t, find.byTooltip(HomeCopy.send));
      expect(host.events, isEmpty);
    },
  );
  testWidgets(
    'one composer for model, attachments and attachment-only sends remain typed',
    (t) async {
      final host = FakeHome(composer(empty: false));
      await show(t, host);
      await tap(t, find.byTooltip(HomeCopy.send));
      expect(host.events, isEmpty);
      await tap(t, find.text('Aries'));
      expect(find.text('聊天'), findsNothing);
      expect(find.text('任务'), findsNothing);
      await tap(t, find.byTooltip(HomeCopy.attach));
      await update(
        t,
        host,
        composer(revision: 2, attached: true, empty: false),
      );
      await tap(t, find.byTooltip(HomeCopy.send));
      await tap(t, find.byTooltip(HomeCopy.newChat));
      expect(host.events, [
        (1, HomeCommand.model, 0, ''),
        (1, HomeCommand.attach, 0, ''),
        (2, HomeCommand.send, 0, ''),
        (2, HomeCommand.newChat, 0, ''),
      ]);
    },
  );
  testWidgets('all three attachment sources share the measured composer', (
    t,
  ) async {
    final host = FakeHome(composer(picking: true, version: 8, empty: false));
    await show(t, host, width: 320, height: 480, scale: 2);
    expect(t.takeException(), isNull);
    await tap(t, find.text(HomeCopy.camera));
    await tap(t, find.text(HomeCopy.gallery));
    await tap(t, find.text(HomeCopy.document));
    await tap(t, find.byTooltip(HomeCopy.closePicker));
    expect(host.events, [
      (1, HomeCommand.camera, 8, ''),
      (1, HomeCommand.gallery, 8, ''),
      (1, HomeCommand.document, 8, ''),
      (1, HomeCommand.attach, 8, ''),
    ]);
  });
  testWidgets('file actions use distinct tokens for identical long names', (
    t,
  ) async {
    final name = '报告.${'扩展' * 40}';
    final files = [
      FilePreview(token: 90, name: name, bytes: 1536, image: false),
      FilePreview(token: 92, name: name, bytes: 0, image: true),
    ];
    final host = FakeHome(composer(files: files, version: 30, empty: false));
    await show(t, host, width: 320, height: 460, scale: 2);
    expect(t.takeException(), isNull);
    expect(find.text('1.5 KB'), findsOneWidget);
    await tap(t, find.text(name).first);
    await tap(t, find.byTooltip('${HomeCopy.removeFile} · $name').last);
    expect(host.events, [
      (1, HomeCommand.insertAttachment, 90, ''),
      (1, HomeCommand.removeAttachment, 92, ''),
    ]);
    await update(
      t,
      host,
      composer(revision: 2, files: [], version: 30, empty: false),
    );
    await tap(t, find.byTooltip(HomeCopy.send));
    expect(host.events, hasLength(2));
  });
  testWidgets('import blocks incomplete sends without losing the draft', (
    t,
  ) async {
    final host = FakeHome(composer(draft: '总结', version: 2));
    await show(t, host);
    final busy = composer(
      revision: 2,
      draft: '总结',
      version: 2,
      importing: true,
    );
    (t.state(find.byType(AriesHome)) as HomeListener).changed(busy);
    await t.pump();
    expect(find.byType(LinearProgressIndicator), findsOneWidget);
    await t.tap(find.byTooltip(HomeCopy.send));
    await t.pump();
    await update(
      t,
      host,
      composer(revision: 3, draft: '总结', version: 2, attached: true),
    );
    expect(t.widget<TextField>(field).controller!.text, '总结');
    expect(host.events, isEmpty);
  });
  testWidgets(
    'multiline input can grow and the effort popup scrolls above a short composer',
    (t) async {
      final host = FakeHome(
        composer(empty: false, model: 'long-model-name-' * 10),
      );
      await show(t, host, width: 320, height: 220);
      final height = t.getSize(controls).height;
      await t.enterText(field, '1\n2\n3\n4\n5');
      await t.pumpAndSettle();
      expect(t.getSize(controls).height, greaterThan(height));
      await t.enterText(field, '');
      await tap(t, find.byTooltip(AutomationCopy.reasoning));
      expect(host.events.last.$2, HomeCommand.reasoningMenu);
      await update(
        t,
        host,
        composer(empty: false, revision: 2, effortMenu: true),
      );
      expect(find.byKey(const ValueKey('effort-selector')), findsOneWidget);
      expect(
        t
            .widget<ListTile>(find.byKey(const ValueKey('effort-medium')))
            .selected,
        isTrue,
      );
      await tap(t, find.text('high'));
      expect(host.events.last.$2, HomeCommand.reasoning);
      expect(host.events.last.$4, 'high');
      await update(
        t,
        host,
        composer(revision: 3, empty: false, effort: 'high'),
      );
      expect(t.getSize(controls).height, height);
      await tap(t, find.byTooltip(AutomationCopy.reasoning));
      await update(
        t,
        host,
        composer(empty: false, revision: 4, effort: 'high', effortMenu: true),
      );
      expect(
        t.widget<ListTile>(find.byKey(const ValueKey('effort-high'))).selected,
        isTrue,
      );
      await update(
        t,
        host,
        composer(revision: 5, empty: false, editable: false, effort: 'high'),
      );
      expect(find.byKey(const ValueKey('effort-selector')), findsNothing);
      await tap(t, find.byTooltip(AutomationCopy.reasoning));
      expect(find.byKey(const ValueKey('effort-selector')), findsNothing);
      await update(
        t,
        host,
        composer(revision: 6, empty: false, local: true, effort: 'high'),
      );
      await tap(t, find.byTooltip(AutomationCopy.localNote));
      expect(find.byKey(const ValueKey('effort-selector')), findsNothing);
    },
  );
  testWidgets(
    'narrow device and large text do not push the send or reasoning controls offscreen',
    (t) async {
      final host = FakeHome(
        composer(
          model: 'long-model-' * 20,
          empty: false,
          dark: true,
          draft: '检测',
          effort: 'medium',
        ),
      );
      await show(t, host, width: 320, height: 300, scale: 1.65);
      expect(t.takeException(), isNull);
      expect(find.byTooltip(HomeCopy.send).hitTestable(), findsOneWidget);
      expect(
        find.byTooltip(AutomationCopy.reasoning).hitTestable(),
        findsOneWidget,
      );
    },
  );
  testWidgets(
    'outside tap dismisses the effort popup without changing the draft or sending',
    (t) async {
      final host = FakeHome(
        composer(draft: '保留内容', effortMenu: true, effort: 'ultra'),
      );
      await show(t, host);
      expect(
        find.byKey(const ValueKey('effort-ultra')).hitTestable(),
        findsOneWidget,
      );
      await t.tapAt(const Offset(28, 84));
      await t.pumpAndSettle();
      expect(host.events.single.$2, HomeCommand.reasoningMenu);
      await update(
        t,
        host,
        composer(revision: 2, draft: '保留内容', effort: 'ultra'),
      );
      expect(find.byKey(const ValueKey('effort-selector')), findsNothing);
      expect(t.widget<TextField>(field).controller!.text, '保留内容');
    },
  );
  testWidgets('extra large text keeps model and reasoning usable', (t) async {
    final host = FakeHome(
      composer(empty: false, model: 'glm-4.6v-flash', effort: 'default'),
    );
    await show(t, host, width: 320, height: 460, scale: 2.0);
    expect(t.takeException(), isNull);
    expect(find.text('glm-4.6v-flash').hitTestable(), findsOneWidget);
    await tap(t, find.byTooltip(AutomationCopy.reasoning));
    await update(
      t,
      host,
      composer(empty: false, revision: 2, effortMenu: true),
    );
    expect(find.byType(ListTile), findsNWidgets(7));
    await t.drag(
      find.byKey(const ValueKey('effort-medium')),
      const Offset(0, -1200),
    );
    await t.pumpAndSettle();
    await tap(t, find.byKey(const ValueKey('effort-ultra')));
    expect(host.events.last.$4, 'ultra');
    expect(t.takeException(), isNull);
  });
  testWidgets('large text history supports search and delete confirmation', (
    t,
  ) async {
    final host = FakeHome(history());
    await show(t, host, width: 320, height: 680, scale: 2);
    expect(t.takeException(), isNull);
    await tap(t, find.byTooltip(HomeCopy.delete).first);
    expect(find.text(HomeCopy.confirmDelete), findsOneWidget);
    expect(t.takeException(), isNull);
  });
  testWidgets(
    'delete needs confirmation and uses the selected id even for equal titles',
    (t) async {
      final host = FakeHome(history());
      await show(t, host);
      expect(host.paints.single, 1);
      expect(find.text('旅行计划'), findsNWidgets(2));
      await t.enterText(find.byType(TextField), 'readme');
      await t.pumpAndSettle();
      expect(find.text('旅行计划'), findsOneWidget);
      await tap(t, find.byTooltip(HomeCopy.delete));
      expect(host.events, isEmpty);
      await tap(t, find.text(HomeCopy.cancel));
      expect(host.events, isEmpty);
      await t.longPress(find.text('旅行计划'));
      await t.pumpAndSettle();
      await tap(t, find.text(HomeCopy.confirmDelete));
      expect(host.events.single, (1, HomeCommand.delete, 20, ''));
      await tap(t, find.byTooltip(HomeCopy.clear));
      await tap(t, find.text('明天出发'));
      expect(host.events.last, (1, HomeCommand.select, 10, ''));
      await tap(t, find.text(HomeCopy.newChat));
      expect(host.events.last.$2, HomeCommand.newChat);
    },
  );
  testWidgets('search uses the same plain excerpt as the visible history', (
    t,
  ) async {
    final source = history();
    const raw = '## **明天上午 10 点**，仅响一次。\n`alarm_id`';
    source.history!.first.preview = raw;
    source.history!.last.preview = 'file_name **未结束';
    final host = FakeHome(source);
    await show(t, host);
    expect(find.text('明天上午 10 点，仅响一次。 alarm_id'), findsOneWidget);
    expect(find.text('file_name **未结束'), findsOneWidget);
    await t.enterText(find.byType(TextField), '10 点，仅响');
    await t.pumpAndSettle();
    expect(find.text('旅行计划'), findsOneWidget);
    expect(source.history!.first.preview, raw);
    expect(host.events, isEmpty);
  });
  testWidgets('another frame dismisses any pending delete', (t) async {
    final host = FakeHome(history());
    await show(t, host);
    await tap(t, find.byTooltip(HomeCopy.delete).first);
    await update(t, host, history(revision: 2));
    expect(find.text(HomeCopy.confirmDelete), findsNothing);
    expect(host.events, isEmpty);
  });
  testWidgets('reconnect never repeats the last command', (t) async {
    final host = FakeHome(composer(draft: 'hello'))..offline = true;
    await show(t, host);
    host.offline = false;
    await tap(t, find.text(HomeCopy.reconnect));
    final ack = Completer<bool>();
    host.pending = ack.future;
    await t.tap(find.byTooltip(HomeCopy.send));
    await t.pump();
    await t.tap(find.byTooltip(HomeCopy.send));
    ack.complete(false);
    await t.pumpAndSettle();
    expect(host.events.single.$2, HomeCommand.send);
    expect(t.widget<TextField>(field).controller!.text, 'hello');
  });
  testWidgets(
    'microphone click, short tap and keyboard return preserve the existing draft',
    (t) async {
      final host = FakeHome(composer(draft: '草稿'));
      await show(t, host);
      await tap(t, find.byTooltip(HomeCopy.microphone));
      expect(host.events.single.$2, HomeCommand.microphone);
      await update(
        t,
        host,
        composer(revision: 2, voice: VoicePhase.microphone, draft: '草稿'),
      );
      expect(t.getSize(voice).height, 64);
      await tap(t, voice);
      expect(host.events.length, 1);
      await tap(t, find.byTooltip(HomeCopy.keyboard));
      expect(host.events.last.$2, HomeCommand.keyboard);
      await update(t, host, composer(revision: 3, draft: '草稿'));
      expect(t.widget<TextField>(field).controller!.text, '草稿');
    },
  );
  for (final (label, distance, expected) in [
    ('release', 0, HomeCommand.release),
    ('cancel slide', 200, HomeCommand.cancel),
    ('hysteresis', 80, HomeCommand.cancel),
    ('return', 30, HomeCommand.release),
    ('system cancel', -1, HomeCommand.cancel),
  ]) {
    testWidgets(
      'voice $label survives amplitude frames and partial recognition',
      (t) async {
        final host = FakeHome(composer(voice: VoicePhase.microphone));
        await show(t, host);
        final finger = await t.startGesture(t.getCenter(voice));
        await t.pump(const Duration(milliseconds: 700));
        expect(host.events.single.$2, HomeCommand.record);
        await update(
          t,
          host,
          composer(revision: 2, voice: VoicePhase.recording),
        );
        final bounds = t.getRect(voice);
        final wave = t.getRect(find.byKey(const ValueKey('voice-wave')));
        expect(bounds.height, 76);
        expect(bounds.contains(wave.topLeft), isTrue);
        expect(bounds.contains(wave.bottomRight), isTrue);
        if (distance > 0) {
          await finger.moveBy(const Offset(0, -200));
          await t.pump();
          await finger.moveBy(Offset(0, 200.0 - distance));
        }
        await update(
          t,
          host,
          composer(revision: 3, voice: VoicePhase.recognizing),
        );
        expect(
          find.text(
            expected == HomeCommand.cancel && distance > 0
                ? HomeCopy.abort
                : HomeCopy.release,
          ),
          findsOneWidget,
        );
        if (distance < 0) {
          await finger.cancel();
        } else {
          await finger.up();
        }
        await t.pumpAndSettle();
        expect(host.events.length, 2);
        expect(host.events.last.$2, expected);
        expect(host.events.first.$3, host.events.last.$3);
        expect(host.events.last.$1, 3);
      },
    );
  }
  testWidgets('native timeout before release cannot end another hold', (
    t,
  ) async {
    final host = FakeHome(composer(voice: VoicePhase.microphone));
    await show(t, host);
    final finger = await t.startGesture(t.getCenter(voice));
    await t.pump(const Duration(milliseconds: 700));
    await update(t, host, composer(revision: 2, voice: VoicePhase.recognizing));
    await update(t, host, composer(revision: 3, voice: VoicePhase.microphone));
    await finger.up();
    await t.pumpAndSettle();
    expect(host.events.single.$2, HomeCommand.record);
  });
  testWidgets('stale input failure cannot interrupt a new chat', (t) async {
    final host = FakeHome(composer());
    await show(t, host);
    final reply = Completer<bool>();
    host.pending = reply.future;
    await t.enterText(field, '旧草稿');
    await update(t, host, composer(revision: 2, id: 18, draft: '新草稿'));
    reply.completeError(StateError('stale send'));
    await t.pumpAndSettle();
    expect(find.text(HomeCopy.reconnect), findsNothing);
    expect(t.widget<TextField>(field).controller!.text, '新草稿');
    expect(host.events.single.$2, HomeCommand.input);
  });

  testWidgets(
    'history IME preserves search and row anchors on open and close',
    (t) async {
      final data = history()..topInset = 92;
      data.history = List.generate(
        24,
        (i) => HistoryPreview(
          id: i,
          title: '历史 $i',
          preview: '正文 $i',
          updatedAt: i,
        ),
      );
      final host = FakeHome(data);
      await show(t, host, height: 800);
      final search = find.byType(TextField);
      final top = t.getTopLeft(search);
      await t.drag(find.byType(ListView), const Offset(-40, -220));
      await t.pumpAndSettle();
      final row = find.text('历史 4');
      final anchor = t.getTopLeft(row);
      await t.tap(search);
      addTearDown(t.view.resetViewInsets);
      for (final height in <double>[90, 200, 310, 200, 0]) {
        t.view.viewInsets = FakeViewPadding(bottom: height);
        await t.pumpAndSettle();
        expect(t.getTopLeft(search), top);
        expect(t.getTopLeft(row), anchor);
      }
      expect(host.events, isEmpty);
    },
  );

  testWidgets(
    'a page transition preserves the draft and only the active tab accepts input',
    (t) async {
      final host = FakeHome(composer());
      await show(t, host);
      await t.enterText(field, '我的草稿');
      final controller = t.widget<TextField>(field).controller;
      final listener = t.state(find.byType(AriesHome)) as HomeListener;
      listener.changed(history(revision: 2));
      await t.pump();
      await t.pump(const Duration(milliseconds: 110));
      expect(find.byKey(const ValueKey('draft')), findsOneWidget);
      expect(find.text(HomeCopy.history), findsOneWidget);
      expect(find.byTooltip(HomeCopy.send).hitTestable(), findsNothing);
      await t.pumpAndSettle();
      expect(field, findsNothing);
      await update(t, host, composer(revision: 3));
      expect(t.widget<TextField>(field).controller, same(controller));
      expect(controller!.text, '我的草稿');
      expect(host.paints, [1, 2, 3]);
    },
  );

  testWidgets('reversing a page transition preserves both painted positions', (
    t,
  ) async {
    final host = FakeHome(composer());
    await show(t, host);
    final listener = t.state(find.byType(AriesHome)) as HomeListener;
    listener.changed(history(revision: 2));
    await t.pump();
    await t.pump(const Duration(milliseconds: 116));
    final title = find.text(HomeCopy.history);
    final before = t.getCenter(title);
    final input = t.getCenter(field);
    listener.changed(composer(revision: 3));
    await t.pump();
    expect(t.getCenter(title), before);
    expect(t.getCenter(field), input);
    await t.pumpAndSettle();
    expect(title, findsNothing);
    expect(field, findsOneWidget);
  });

  testWidgets(
    'effort selection opens upward without dismissing the IME or shifting send',
    (t) async {
      final host = FakeHome(composer(empty: false));
      await show(t, host, height: 740);
      await t.enterText(field, '保留输入状态');
      final target = find.byTooltip(HomeCopy.send);
      final before = t.getCenter(target);
      await t.tap(find.byTooltip(AutomationCopy.reasoning));
      await t.pump();
      expect(host.events.last.$2, HomeCommand.reasoningMenu);
      (t.state(find.byType(AriesHome)) as HomeListener).changed(
        composer(revision: 2, empty: false, effortMenu: true),
      );
      await t.pump();
      await t.pump(const Duration(milliseconds: 70));
      final popup = find.byKey(const ValueKey('effort-selector'));
      final opening = t.getTopLeft(popup).dy;
      expect(find.byKey(const ValueKey('composer-toolbar')), findsOneWidget);
      await t.pumpAndSettle();
      expect(t.getCenter(target).dy, closeTo(before.dy, 1));
      expect(t.getTopLeft(popup).dy, lessThan(opening));
      expect(
        t.getBottomRight(popup).dy,
        lessThanOrEqualTo(t.getTopLeft(controls).dy),
      );
      expect(t.widget<TextField>(field).focusNode!.hasFocus, isTrue);
      expect(find.byType(Dialog), findsNothing);
      await tap(t, find.text('low'));
      expect(host.events.last.$4, 'low');
      expect(t.widget<TextField>(field).controller!.text, '保留输入状态');
    },
  );
}
