import 'dart:async';
import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../home/home_actions.dart';
import 'chat_actions.dart';
import 'message.dart';

/// The newest message is row zero. Changes to the draft, live text and active
/// task update their own widgets without re-reading conversation history.
class ChatTimeline extends StatefulWidget {
  const ChatTimeline({
    super.key,
    required this.host,
    required this.frame,
    required this.conversationId,
    required this.active,
    required this.palette,
    required this.busy,
    required this.send,
    required this.save,
  });
  final HomeHost host;
  final TranscriptFrame frame;
  final int conversationId;
  final bool active, busy;
  final TaskPalette palette;
  final HomeSend send;
  final SaveFile save;
  @override
  State<ChatTimeline> createState() => _ChatTimelineState();
}

class _ChatTimelineState extends State<ChatTimeline> {
  final scroll = ScrollController();
  final lines = <TranscriptLine>[];
  int generation = 0;
  bool failed = false, reading = false, away = false, pending = false;
  TranscriptFrame get feed => widget.frame;
  int get before => lines.isEmpty ? feed.length : lines.last.index;

  @override
  void initState() {
    super.initState();
    scroll.addListener(_scrolled);
    if (widget.active) unawaited(_read());
  }

  @override
  void didUpdateWidget(ChatTimeline old) {
    super.didUpdateWidget(old);
    if (old.frame.version != feed.version ||
        old.conversationId != widget.conversationId) {
      generation++;
      lines.clear();
      failed = false;
      reading = false;
    }
    if (widget.active && (lines.isEmpty && !failed || !old.active && failed)) {
      unawaited(_read());
    }
    if (old.frame.scroll != feed.scroll) _latest();
  }

  void _scrolled() {
    if (!scroll.hasClients) return;
    final position = scroll.position;
    final show = position.pixels > 100;
    if (away != show) setState(() => away = show);
    if (!failed && position.extentAfter < 320) unawaited(_read());
  }

  void _latest() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || !scroll.hasClients) return;
      if (MediaQuery.disableAnimationsOf(context)) {
        scroll.jumpTo(0);
      } else {
        scroll.animateTo(
          0,
          duration: Expressive.duration,
          curve: Curves.easeOutCubic,
        );
      }
    });
  }

  Future<void> _read() async {
    if (!widget.active || reading || before == 0) return;
    final ticket = generation;
    final end = before;
    reading = true;
    List<TranscriptLine>? page;
    try {
      page = await widget.host.readMessages(
        widget.conversationId,
        feed.version,
        end,
      );
    } catch (_) {
      // Only retry an explicit read. An edit, tap or task start is never replayed.
      page = null;
    }
    if (!mounted || generation != ticket) return;
    reading = false;
    if (!widget.active) return;
    final valid =
        page != null &&
        page.isNotEmpty &&
        page.length <= end &&
        page.indexed.every((pair) => pair.$2.index == end - pair.$1 - 1);
    setState(() {
      failed = !valid;
      if (valid) lines.addAll(page!);
    });
    if (valid && before > 0) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted &&
            generation == ticket &&
            scroll.hasClients &&
            scroll.position.extentAfter < 320) {
          unawaited(_read());
        }
      });
    }
  }

  Future<bool> _send(
    int version,
    int index,
    HomeCommand command, {
    String? value,
  }) async {
    if (!mounted || !widget.active || pending || version != feed.version) {
      return false;
    }
    setState(() => pending = true);
    try {
      final ok = await widget.send(command, token: index, value: value);
      if (!ok && mounted && version == feed.version) {
        feedback(context, '消息状态已变化，请重新查看');
      }
      return ok;
    } finally {
      if (mounted) setState(() => pending = false);
    }
  }

  @override
  void dispose() {
    scroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final version = feed.version;
    final latest = feed.live;
    final liveCount = latest == null ? 0 : 1;
    final cards = {for (final card in feed.cards) card.index: card};
    return Stack(
      fit: StackFit.expand,
      children: [
        ListView.builder(
          controller: scroll,
          reverse: true,
          keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
          padding: EdgeInsets.symmetric(
            horizontal: widget.palette.padding,
            vertical: widget.palette.gap,
          ),
          itemCount: lines.length + liveCount + (before > 0 ? 1 : 0),
          itemBuilder: (context, i) {
            if (latest != null && i == 0) {
              return LiveMessage(
                key: ValueKey(latest.id),
                reply: latest,
                options: feed,
                save: widget.save,
              );
            }
            final position = i - liveCount;
            if (position >= lines.length) {
              if (failed) {
                return Center(
                  child: TextButton.icon(
                    onPressed: _read,
                    icon: const Icon(Icons.refresh_rounded),
                    label: const Text('重新读取消息'),
                  ),
                );
              }
              return const Center(
                child: Padding(
                  padding: EdgeInsets.all(12),
                  child: CircularProgressIndicator(),
                ),
              );
            }
            final line = lines[position];
            return MessageView(
              key: ValueKey((line.index, line.author, line.body)),
              line: line,
              options: feed,
              card: cards[line.index],
              save: widget.save,
              pending: pending,
              busy: widget.busy,
              newer: line.index + 1 < feed.length,
              send: (command, {value}) =>
                  _send(version, line.index, command, value: value),
            );
          },
        ),
        if (away)
          Align(
            alignment: Alignment.bottomCenter,
            child: Padding(
              padding: EdgeInsets.only(bottom: widget.palette.gap),
              child: IconButton.filledTonal(
                tooltip: '回到最新消息',
                onPressed: () => scroll.animateTo(
                  0,
                  duration: Expressive.duration,
                  curve: Curves.easeOutCubic,
                ),
                icon: const Icon(Icons.arrow_downward_rounded),
              ),
            ),
          ),
      ],
    );
  }
}
