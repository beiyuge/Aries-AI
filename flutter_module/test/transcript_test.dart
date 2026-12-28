import 'dart:async';

import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/conversation/message.dart';
import 'package:aries_ui/features/conversation/task_card.dart';
import 'package:aries_ui/design_system/motion.dart';
import 'package:aries_ui/features/home/home.dart';
import 'package:clock/clock.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'home_test.dart' show FakeHome, composer, show, update, tap, field;

TranscriptFrame feed({
  int version = 4,
  int length = 2,
  List<TranscriptCard> cards = const [],
  LiveReply? live,
}) => TranscriptFrame(
  version: version,
  length: length,
  scroll: 0,
  plain: false,
  expandThinking: false,
  wrapCode: true,
  lineNumbers: true,
  collapseCode: false,
  cards: cards,
  live: live,
);

HomeFrame view({int revision = 1, int id = 10, TranscriptFrame? messages}) =>
    composer(empty: false, revision: revision, id: id)
      ..transcript = messages ?? feed();

TranscriptLine line(int i, {bool user = true, String? body}) => TranscriptLine(
  index: i,
  author: user ? '我' : 'Aries',
  body: body ?? '提问 $i',
  isUser: user,
  files: const [],
  retryable: true,
);

class _Host extends FakeHome {
  _Host(super.frame);
  final reads = <(int, int, int)>[];
  bool invalid = false;
  Completer<List<TranscriptLine>?>? delay;
  int size = 24;
  TranscriptLine? proposal;
  @override
  Future<List<TranscriptLine>?> readMessages(
    int id,
    int version,
    int before,
  ) async {
    reads.add((id, version, before));
    if (delay != null) return delay!.future;
    if (invalid) return [line(before)];
    return List.generate(before.clamp(0, size), (n) {
      final i = before - 1 - n;
      if (i == proposal?.index) return proposal!;
      return i.isEven ? line(i) : line(i, user: false, body: '回复 $i');
    });
  }
}

void main() {
  testWidgets(
    'one assistant heading and no retry action between reasoning and the task',
    (t) async {
      final task = TranscriptCard(
        index: 1,
        rejected: false,
        enabled: true,
        details: true,
        action: CardAction.confirm,
      );
      final host = _Host(view(messages: feed(cards: [task])))
        ..proposal = (line(1, user: false, body: '打开相册，点开第一张照片')
          ..thinking = '先查看相册'
          ..thinkingMs = 900
          ..background = false);
      await show(t, host, height: 850);
      expect(
        find.descendant(
          of: find.byType(MessageView),
          matching: find.text('Aries'),
        ),
        findsOneWidget,
      );
      final thought = find.textContaining('思考过程');
      expect(thought, findsOneWidget);
      final gap =
          t.getTopLeft(find.byType(TaskCard)).dy - t.getBottomLeft(thought).dy;
      expect(gap, inInclusiveRange(0, 45));
      expect(
        find.descendant(
          of: find.ancestor(
            of: find.byType(TaskCard),
            matching: find.byType(MessageView),
          ),
          matching: find.byTooltip('重新生成'),
        ),
        findsNothing,
      );
      await tap(t, thought);
      expect(find.text('先查看相册'), findsOneWidget);
      await tap(t, find.text('立即执行'));
      expect(host.events.single, (1, HomeCommand.taskAction, 1, ''));
    },
  );

  testWidgets(
    'messages scroll through the glass tab region but the first row rests below it',
    (t) async {
      final host = _Host(view(messages: feed(length: 12))..topInset = 112);
      await show(t, host, height: 740);
      final list = find.byType(ListView).first;
      expect(t.getTopLeft(list).dy, 0);
      final controller = t.widget<ListView>(list).controller!;
      controller.jumpTo(controller.position.maxScrollExtent);
      await t.pumpAndSettle();
      final first = find.text('提问 0');
      expect(t.getTopLeft(first).dy, greaterThanOrEqualTo(112));
      final before = t.getTopLeft(first).dy;
      controller.jumpTo(controller.offset - (before - 55));
      await t.pump();
      expect(t.getTopLeft(first).dy, closeTo(55, 1));
      expect(first.hitTestable(), findsOneWidget);
    },
  );

  testWidgets(
    'newest-first pages and drafts are independent of streaming and new frames',
    (t) async {
      final host = _Host(view())..size = 1;
      await show(t, host);
      expect(host.reads, [(10, 4, 2), (10, 4, 1)]);
      expect(find.text('提问 0'), findsOneWidget);
      await t.enterText(field, '保留我的草稿');
      final listener = t.state(find.byType(AriesHome)) as HomeListener;
      listener.changed(
        view(
          revision: 2,
          messages: feed(
            live: LiveReply(id: 'r1', author: 'Aries', body: ''),
          ),
        ),
      );
      await t.pump();
      expect(find.byType(LiveMessage), findsOneWidget);
      expect(find.byType(CircularProgressIndicator), findsOneWidget);
      listener.changed(
        view(
          revision: 3,
          messages: feed(
            live: LiveReply(id: 'r1', author: 'Aries', body: '新的内容。'),
          ),
        ),
      );
      await t.pump();
      expect(host.reads, hasLength(2));
      expect(find.text('保留我的草稿'), findsOneWidget);
      await update(t, host, view(revision: 4));
      expect(find.byType(LiveMessage), findsNothing);
      expect(host.reads, hasLength(2));
    },
  );

  testWidgets(
    'bad page metadata requires explicit retry and no mutation is replayed',
    (t) async {
      final host = _Host(view())..invalid = true;
      await show(t, host);
      expect(host.reads, hasLength(1));
      host.invalid = false;
      await tap(t, find.text('重新读取消息'));
      expect(find.text('提问 0'), findsOneWidget);
      expect(host.reads, hasLength(2));
      expect(host.events, isEmpty);
    },
  );

  testWidgets('late history cannot enter a different conversation', (t) async {
    final pending = Completer<List<TranscriptLine>?>();
    final host = _Host(view())..delay = pending;
    await t.pumpWidget(AriesHome(host: host));
    await t.pump();
    await t.pump();
    expect(host.reads, [(10, 4, 2)]);
    host.delay = null;
    await update(
      t,
      host,
      view(revision: 2, id: 99, messages: feed(version: 7, length: 1)),
    );
    pending.complete([line(1, body: '已切走的对话'), line(0)]);
    await t.pumpAndSettle();
    expect(host.reads.last, (99, 7, 1));
    expect(find.text('已切走的对话'), findsNothing);
    expect(find.text('提问 0'), findsOneWidget);
  });

  testWidgets(
    'a rejected retry keeps the conversation and explains the stale action',
    (t) async {
      final host = _Host(view())..pending = Future.value(false);
      await show(t, host, height: 860);
      await tap(t, find.byTooltip('重新生成').first);
      expect(host.events.single, (1, HomeCommand.retryMessage, 1, ''));
      expect(find.text('消息状态已变化，请重新查看'), findsOneWidget);
      expect(find.text('回复 1'), findsOneWidget);
      expect(find.text('提问 0'), findsOneWidget);
    },
  );

  testWidgets(
    'edits and retries stay bound to their line even when prompts repeat',
    (t) async {
      final host = _Host(view());
      await show(t, host, height: 860);
      await tap(t, find.byTooltip('编辑消息'));
      expect(find.text('发送后会替换这条消息之后的对话。'), findsOneWidget);
      await t.enterText(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.byType(TextField),
        ),
        ' 编辑后的问题 ',
      );
      await tap(t, find.text('重新发送'));
      expect(host.events.last, (1, HomeCommand.editMessage, 0, '编辑后的问题'));
      await tap(t, find.byTooltip('重新生成').last);
      expect(find.text('从这里重新生成？'), findsOneWidget);
      await tap(t, find.text('取消'));
      expect(host.events, hasLength(1));
      await tap(t, find.byTooltip('重新生成').first);
      expect(host.events.last, (1, HomeCommand.retryMessage, 1, ''));
    },
  );

  testWidgets(
    'smart review has a manual override but no auto-dispatching timer',
    (t) async {
      final host = _Host(
        view(
          revision: 1,
          messages: feed(
            cards: [
              TranscriptCard(
                index: 1,
                rejected: false,
                enabled: true,
                details: false,
                action: CardAction.stopReview,
              ),
            ],
          ),
        ),
      )..proposal = (line(1, user: false, body: '查看时钟')..inspectApp = '时钟');
      await show(t, host, width: 320, height: 820, scale: 1.3);
      expect(find.text('正在核对你的要求'), findsOneWidget);
      expect(find.textContaining('仅查看 时钟'), findsOneWidget);
      expect(find.textContaining('立即执行'), findsNothing);
      await t.pump(const Duration(seconds: 35));
      expect(host.events, isEmpty);
      await tap(t, find.text('改为手动确认'));
      expect(host.events.single, (1, HomeCommand.taskAction, 1, ''));
      expect(t.takeException(), isNull);
    },
  );

  testWidgets('typed card actions update without pulling history again', (
    t,
  ) async {
    HomeFrame task(int revision, CardAction action, bool enabled) => view(
      revision: revision,
      messages: feed(
        cards: [
          TranscriptCard(
            index: 1,
            rejected: false,
            status: action == CardAction.cancel ? 'RUNNING' : null,
            enabled: enabled,
            details: true,
            action: action,
            countdownEndsAtMs: action == CardAction.confirm
                ? clock.now().millisecondsSinceEpoch + 3000
                : null,
          ),
        ],
      ),
    );
    final host = _Host(task(1, CardAction.confirm, true))
      ..proposal = (line(1, user: false, body: '定个闹钟')..background = false);
    await show(t, host, width: 320, height: 820, scale: 1.3);
    expect(find.byIcon(Icons.pan_tool_alt_outlined), findsOneWidget);
    expect(find.byIcon(Icons.check_circle_outline), findsNothing);
    expect(find.text('定个闹钟'), findsOneWidget);
    expect(find.text('在主屏幕执行'), findsOneWidget);
    expect(find.text('立即执行 · 3 秒'), findsOneWidget);
    await tap(t, find.text('任务详情'));
    // Scrolling the button into view may tick the clock.
    await tap(t, find.textContaining('立即执行'));
    expect(host.events, [
      (1, HomeCommand.taskDetails, 1, ''),
      (1, HomeCommand.taskAction, 1, ''),
    ]);
    await update(t, host, task(2, CardAction.cancel, false));
    expect(
      t
          .widget<FilledButton>(find.widgetWithText(FilledButton, '正在停止'))
          .onPressed,
      isNull,
    );
    expect(host.reads, hasLength(1));
    expect(t.takeException(), isNull);
  });

  testWidgets('only the clock label ticks and expiry never sends a command', (
    t,
  ) async {
    final end = clock.now().millisecondsSinceEpoch + 5000;
    HomeFrame proposal(int revision, {String? blocker}) => view(
      revision: revision,
      messages: feed(
        cards: [
          TranscriptCard(
            index: 1,
            rejected: false,
            details: false,
            enabled: blocker == null,
            action: blocker == null ? CardAction.confirm : null,
            blocker: blocker,
            countdownEndsAtMs: blocker == null ? end : null,
          ),
        ],
      ),
    );
    final host = _Host(proposal(1))
      ..proposal = (line(1, user: false, body: '旧版消息')
        ..instruction = '打开时钟看首页'
        ..background = true
        ..inspectApp = '时钟');
    await show(t, host);
    expect(find.text('打开时钟看首页'), findsOneWidget);
    expect(find.text('在隔离屏幕中执行'), findsOneWidget);
    expect(find.textContaining('仅查看 时钟'), findsOneWidget);
    expect(find.text('立即执行 · 5 秒'), findsOneWidget);
    await t.pump(const Duration(seconds: 2));
    expect(find.text('立即执行 · 3 秒'), findsOneWidget);
    await update(t, host, proposal(2));
    expect(find.text('立即执行 · 5 秒'), findsNothing);
    await t.pump(const Duration(seconds: 4));
    expect(find.text('立即执行'), findsOneWidget);
    expect(host.events, isEmpty);
    await update(t, host, proposal(3, blocker: '日期不可用'));
    expect(find.text('暂时无法执行'), findsOneWidget);
    expect(find.text('日期不可用'), findsOneWidget);
    expect(find.text('立即执行'), findsNothing);
    expect(host.reads, hasLength(1));
    expect(t.takeException(), isNull);
  });

  testWidgets(
    'restored cards omit duplicate status but keep distinct excerpts',
    (t) async {
      HomeFrame reading(int revision, String summary) => view(
        revision: revision,
        messages: feed(
          cards: [
            TranscriptCard(
              index: 1,
              rejected: false,
              status: 'OBSERVED',
              summary: summary,
              enabled: true,
              details: true,
              action: CardAction.retry,
            ),
          ],
        ),
      );
      final host = _Host(reading(1, '已读取页面文字'));
      await show(t, host);
      expect(find.text('已读取页面文字'), findsOneWidget);
      await update(t, host, reading(2, '本次画面可见\n· 城南面包店'));
      expect(find.text('已读取页面文字'), findsOneWidget);
      expect(find.textContaining('城南面包店'), findsOneWidget);
    },
  );

  testWidgets(
    'only verified success shows a check on a conversation task card',
    (t) async {
      HomeFrame task(int revision, String status) => view(
        revision: revision,
        messages: feed(
          cards: [
            TranscriptCard(
              index: 1,
              rejected: false,
              status: status,
              enabled: true,
              details: true,
              action: CardAction.retry,
            ),
          ],
        ),
      );
      final host = _Host(task(1, 'SUBMITTED'));
      await show(t, host, width: 320, height: 820, scale: 1.3);
      expect(find.text('已提交闹钟，请在时钟里核实'), findsOneWidget);
      expect(find.byIcon(Icons.alarm_rounded), findsOneWidget);
      expect(find.byIcon(Icons.check_circle_outline), findsNothing);
      expect(find.widgetWithText(OutlinedButton, '重新执行'), findsOneWidget);
      await update(t, host, task(2, 'MODEL_REPORTED_COMPLETE'));
      expect(find.text('模型报告已完成 · 待核验'), findsOneWidget);
      expect(find.byIcon(Icons.info_outline), findsOneWidget);
      expect(find.byIcon(Icons.check_circle_outline), findsNothing);
      await update(t, host, task(3, 'FAILED'));
      expect(find.byIcon(Icons.error_outline), findsOneWidget);
      expect(find.byIcon(Icons.check_circle_outline), findsNothing);
      await update(t, host, task(4, 'OBSERVED'));
      expect(find.text('已读取页面文字'), findsOneWidget);
      expect(find.byIcon(Icons.text_snippet_outlined), findsOneWidget);
      expect(find.byIcon(Icons.check_circle_outline), findsNothing);
      await update(t, host, task(5, 'SUCCEEDED'));
      expect(find.byIcon(Icons.check_circle_outline), findsOneWidget);
      expect(find.text('任务已完成'), findsOneWidget);
      expect(host.reads, hasLength(1));
      expect(t.takeException(), isNull);
    },
  );

  testWidgets(
    'live tokens repaint only their row and stale stream IDs cannot update it',
    (t) async {
      final host = _Host(view());
      await show(t, host, height: 890);
      final listener = t.state(find.byType(AriesHome)) as HomeListener;
      listener.changed(
        view(
          revision: 2,
          messages: feed(
            live: LiveReply(id: 'live', author: 'Aries', body: ''),
          ),
        ),
      );
      await t.pump();
      final editor = t.widget<TextField>(field);
      final saved = t.widgetList<MessageView>(find.byType(MessageView)).first;
      for (var n = 0; n < 12; n++) {
        listener.updateLive(
          10,
          LiveReply(id: 'live', author: 'Aries', body: '正文 $n'),
        );
        await t.pump(const Duration(milliseconds: 80));
      }
      listener.updateLive(
        99,
        LiveReply(id: 'live', author: 'Aries', body: '错误对话'),
      );
      listener.updateLive(
        10,
        LiveReply(id: 'old', author: 'Aries', body: '过时内容'),
      );
      await t.pump();
      expect(
        t.widget<LiveMessage>(find.byType(LiveMessage)).reply.body,
        '正文 11',
      );
      expect(t.widget<TextField>(field), same(editor));
      expect(
        t.widgetList<MessageView>(find.byType(MessageView)).first,
        same(saved),
      );
      expect(host.reads, hasLength(1));
      expect(host.paints, [1, 2]);
      await update(t, host, view(revision: 3));
    },
  );

  testWidgets(
    'thinking opens progressively and stays open across the live to saved transition',
    (t) async {
      final host = _Host(view(messages: feed(length: 1)));
      await show(t, host, height: 930);
      final listener = t.state(find.byType(AriesHome)) as HomeListener;
      listener.changed(
        view(
          revision: 2,
          messages: feed(
            length: 1,
            live: LiveReply(
              id: 'answer',
              author: 'Aries',
              body: '回复 1',
              thinking: '思考内容\n第二行\n第三行',
            ),
          ),
        ),
      );
      await t.pump();
      await t.tap(find.text('思考过程'));
      await t.pump();
      await t.pump(const Duration(milliseconds: 60));
      final during = t.getSize(find.byType(MotionReveal)).height;
      await t.pump(const Duration(milliseconds: 350));
      expect(during, greaterThan(0));
      expect(t.getSize(find.byType(MotionReveal)).height, greaterThan(during));
      host.delay = Completer<List<TranscriptLine>?>();
      listener.changed(view(revision: 3, messages: feed(length: 2)));
      await t.pump();
      expect(find.text('提问 0'), findsOneWidget);
      expect(find.byType(LiveMessage), findsOneWidget);
      host.delay!.complete([
        line(1, user: false, body: '回复 1')..thinking = '思考内容\n第二行\n第三行',
      ]);
      await t.pumpAndSettle();
      expect(find.byType(LiveMessage), findsNothing);
      expect(find.textContaining('第二行'), findsOneWidget);
      expect(find.text('提问 0'), findsOneWidget);
    },
  );

  testWidgets('finishing a long stream never moves the older rows being read', (
    t,
  ) async {
    final host = _Host(view(messages: feed(length: 19)));
    await show(t, host, height: 760);
    final listener = t.state(find.byType(AriesHome)) as HomeListener;
    listener.changed(
      view(
        revision: 2,
        messages: feed(
          length: 19,
          live: LiveReply(id: 'active', author: 'Aries', body: '一小段'),
        ),
      ),
    );
    await t.pump();
    await t.drag(find.byType(ListView), const Offset(28, 270));
    await t.pump(const Duration(milliseconds: 450));
    final row = find.text('提问 16');
    final anchor = t.getTopLeft(row);
    final long = List.filled(60, '增长的回答').join('\n');
    listener.updateLive(
      10,
      LiveReply(id: 'active', author: 'Aries', body: long),
    );
    await t.pump();
    expect(t.getTopLeft(row), anchor);
    host.delay = Completer<List<TranscriptLine>?>()
      ..complete([line(19, user: false, body: long)]);
    listener.changed(view(revision: 3, messages: feed(length: 20)));
    await t.pump();
    await t.pump();
    expect(t.getTopLeft(row), anchor);
    expect(host.reads, hasLength(2));
    await t.tap(find.byTooltip('回到最新消息'));
    await t.pumpAndSettle();
    expect(find.byTooltip('回到最新消息'), findsNothing);
    expect(find.byType(LiveMessage), findsNothing);
    expect(
      t.widgetList<MessageView>(find.byType(MessageView)).first.line.index,
      19,
    );
  });

  testWidgets(
    'a tall reveal keeps its tapped heading anchored through layout and collapse',
    (t) async {
      final host = _Host(view(messages: feed(length: 18)));
      host.delay = Completer<List<TranscriptLine>?>();
      host.delay!.complete(
        List.generate(18, (i) {
          final current = line(17 - i, user: false, body: '回复 $i');
          if (i == 1) {
            current.thinking = List.generate(70, (i) => '思考内容 $i').join('\n');
          }
          return current;
        }),
      );
      await show(t, host, height: 760);
      final heading = find.text('思考过程');
      final before = t.getCenter(heading).dy;
      await t.tap(heading);
      await t.pump();
      for (int i = 0; i < 8; i++) {
        await t.pump(const Duration(milliseconds: 45));
        expect(t.getCenter(heading).dy, closeTo(before, 2));
      }
      await t.tap(heading);
      await t.pumpAndSettle();
      expect(t.getCenter(heading).dy, closeTo(before, 2));
    },
  );
}
