import 'dart:async';

import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/conversation/message.dart';
import 'package:aries_ui/features/home/home.dart';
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
      return i.isEven ? line(i) : line(i, user: false, body: '回复 $i');
    });
  }
}

void main() {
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

  testWidgets('typed card actions update without pulling history again', (
    t,
  ) async {
    HomeFrame task(int revision, CardAction action, bool enabled) => view(
      revision: revision,
      messages: feed(
        cards: [
          TranscriptCard(
            index: 1,
            command: '定个闹钟',
            status: '等待确认',
            enabled: enabled,
            details: true,
            action: action,
            countdown: action == CardAction.confirm ? 3 : null,
          ),
        ],
      ),
    );
    final host = _Host(task(1, CardAction.confirm, true));
    await show(t, host, width: 320, height: 820, scale: 1.3);
    await tap(t, find.text('任务详情'));
    await tap(t, find.text('立即执行 · 3 秒'));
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
}
