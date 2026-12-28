import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../home/home_actions.dart';
import 'chat_actions.dart';
import 'conversation_copy.dart';
import 'message.dart';
import 'reveal_anchor.dart';

/// The newest message is row zero. Changes to the draft, live text and active
/// task update their own widgets without re-reading conversation history.
class ChatTimeline extends StatefulWidget {
  const ChatTimeline({
    super.key,
    required this.host,
    required this.frame,
    required this.live,
    required this.conversationId,
    required this.active,
    required this.palette,
    this.topInset = 0,
    required this.busy,
    required this.send,
    required this.save,
  });
  final HomeHost host;
  final TranscriptFrame frame;
  final ValueListenable<LiveReply?> live;
  final int conversationId;
  final bool active, busy;
  final TaskPalette palette;
  final double topInset;
  final HomeSend send;
  final SaveFile save;
  @override
  State<ChatTimeline> createState() => _ChatTimelineState();
}

class _ChatTimelineState extends State<ChatTimeline> {
  final scroll = TranscriptController();
  final lines = <TranscriptLine>[];
  int generation = 0;
  final expanded = <int, bool>{};
  LiveReply? lastLive;
  // While reading older rows, retain the newest visible row and its height.
  // Save completed turns normally, then reveal them on return to the bottom.
  ({int length, LiveReply? reply})? frozen;
  bool get appending => lines.isNotEmpty && lines.first.index + 1 < feed.length;
  bool failed = false, reading = false, away = false, pending = false;
  TranscriptFrame get feed => widget.frame;
  int get before => lines.isEmpty || appending ? feed.length : lines.last.index;

  @override
  void initState() {
    super.initState();
    scroll.addListener(_scrolled);
    if (widget.active) unawaited(_read());
  }

  @override
  void didUpdateWidget(ChatTimeline old) {
    super.didUpdateWidget(old);
    if (old.frame.expandThinking != feed.expandThinking) expanded.clear();
    final replaced =
        old.frame.version != feed.version ||
        old.conversationId != widget.conversationId ||
        feed.length < old.frame.length;
    if (replaced || old.frame.length != feed.length) {
      generation++;
      if (replaced) {
        lines.clear();
        lastLive = null;
        frozen = null;
        away = false;
        expanded.clear();
      }
      failed = false;
      reading = false;
    }
    if (widget.active &&
        ((lines.isEmpty || appending) && !failed || !old.active && failed)) {
      unawaited(_read());
    }
    if (old.frame.scroll != feed.scroll) {
      frozen = null;
      _latest();
    }
  }

  void _scrolled() {
    if (!scroll.hasClients) return;
    final position = scroll.position;
    final show = position.pixels > (away ? 1 : 100);
    if (away != show) {
      setState(() {
        away = show;
        frozen = show
            ? (
                length: appending ? lines.first.index + 1 : feed.length,
                reply: widget.live.value ?? lastLive,
              )
            : null;
      });
    }
    if (!failed && !appending && position.extentAfter < 320) unawaited(_read());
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
      if (valid) {
        if (appending) {
          // Only append the unseen suffix. The old rows and the final stream
          // preview stay painted until the replacement is ready.
          final fresh = page!
              .takeWhile((line) => line.index > lines.first.index)
              .toList();
          if (fresh.last.index > lines.first.index + 1) lines.clear();
          lines.insertAll(0, fresh);
        } else {
          lines.addAll(page!);
        }
      }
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
    if (!mounted ||
        !widget.active ||
        pending ||
        appending ||
        version != feed.version) {
      return false;
    }
    setState(() => pending = true);
    try {
      final ok = await widget.send(command, token: index, value: value);
      if (!ok && mounted && version == feed.version) {
        feedback(context, ConversationCopy.stale);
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
    final pinned = frozen;
    final preview = appending && !failed && feed.live == null;
    final latest = pinned != null
        ? pinned.reply
        : preview
        ? lastLive
        : feed.live;
    final skipped = pinned != null && lines.isNotEmpty
        ? (lines.first.index + 1 - pinned.length).clamp(0, lines.length)
        : 0;
    if (feed.live == null && !appending) lastLive = null;
    final liveCount = latest == null ? 0 : 1;
    final cards = {for (final card in feed.cards) card.index: card};
    return Stack(
      fit: StackFit.expand,
      children: [
        ListView.builder(
          controller: scroll,
          reverse: true,
          keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
          padding: EdgeInsets.fromLTRB(
            widget.palette.padding,
            widget.palette.gap + widget.topInset,
            widget.palette.padding,
            widget.palette.gap,
          ),
          findChildIndexCallback: (key) {
            if (key is! ValueKey<int> || lines.isEmpty) return null;
            final index = lines.first.index - key.value;
            return index >= skipped && index < lines.length
                ? index - skipped + liveCount
                : null;
          },
          itemCount: lines.length - skipped + liveCount + (before > 0 ? 1 : 0),
          itemBuilder: (context, i) {
            if (latest != null && i == 0) {
              final index =
                  pinned?.length ??
                  (preview ? lines.first.index + 1 : feed.length);
              Widget liveMessage(LiveReply reply) => LiveMessage(
                key: ValueKey(reply.id),
                reply: reply,
                options: feed,
                save: widget.save,
                expanded: expanded[index],
                onExpand: (value) => expanded[index] = value,
              );
              return ValueListenableBuilder<LiveReply?>(
                key: ValueKey(latest.id),
                valueListenable: pinned == null
                    ? widget.live
                    : AlwaysStoppedAnimation<LiveReply?>(latest),
                builder: (context, current, _) {
                  if (pinned != null) return liveMessage(latest);
                  final reply = current?.id == latest.id
                      ? current!
                      : (lastLive?.id == latest.id ? lastLive! : latest);
                  lastLive = reply;
                  return liveMessage(reply);
                },
              );
            }
            final position = i - liveCount + skipped;
            if (position >= lines.length) {
              if (failed) {
                return Center(
                  child: TextButton.icon(
                    onPressed: _read,
                    icon: const Icon(Icons.refresh_rounded),
                    label: const Text(ConversationCopy.reload),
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
              key: ValueKey(line.index),
              expanded: expanded[line.index],
              onExpand: (value) => expanded[line.index] = value,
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
                tooltip: ConversationCopy.latest,
                onPressed: _latest,
                icon: const Icon(Icons.arrow_downward_rounded),
              ),
            ),
          ),
      ],
    );
  }
}
