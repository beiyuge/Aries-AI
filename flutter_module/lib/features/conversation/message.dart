import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import '../automation/task_state.dart';
import 'chat_actions.dart';
import 'rich_message.dart';
import 'reveal_anchor.dart';

typedef MessageAction =
    Future<bool> Function(HomeCommand command, {String? value});

/// A saved turn owns its controls. The identity of the source message is
/// rechecked after an editor closes so an old answer cannot replace a new one.
class MessageView extends StatelessWidget {
  const MessageView({
    super.key,
    required this.line,
    required this.options,
    required this.card,
    required this.pending,
    required this.busy,
    required this.newer,
    required this.send,
    required this.save,
    this.expanded,
    this.onExpand,
  });
  final TranscriptLine line;
  final TranscriptFrame options;
  final TranscriptCard? card;
  final bool pending, busy, newer;
  final MessageAction send;
  final SaveFile save;
  final bool? expanded;
  final ValueChanged<bool>? onExpand;

  Future<void> _edit(BuildContext context) async {
    final value = await showDialog<String>(
      context: context,
      builder: (_) => _Editor(initial: line.body, newer: newer),
    );
    if (value != null && context.mounted) {
      await send(HomeCommand.editMessage, value: value);
    }
  }

  Future<void> _retry(BuildContext context) async {
    if (newer) {
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('从这里重新生成？'),
          content: const Text('该条提问之后的消息会被新回答替换。'),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('重新生成'),
            ),
          ],
        ),
      );
      if (confirmed != true || !context.mounted) return;
    }
    await send(HomeCommand.retryMessage);
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final user = line.isUser;
    final task = card;
    final body = line.body;
    final plain = options.plain;
    final controls = Wrap(
      alignment: user ? WrapAlignment.end : WrapAlignment.start,
      children: [
        if (body.trim().isNotEmpty)
          IconButton(
            tooltip: '复制消息',
            onPressed: () => copyText(context, body),
            icon: const Icon(Icons.content_copy_rounded, size: 19),
          ),
        if (user && body.trim().isNotEmpty)
          IconButton(
            tooltip: '编辑消息',
            onPressed: busy || pending ? null : () => _edit(context),
            icon: const Icon(Icons.edit_outlined, size: 20),
          ),
        if (line.retryable && task == null)
          IconButton(
            tooltip: '重新生成',
            onPressed: busy || pending ? null : () => _retry(context),
            icon: const Icon(Icons.refresh_rounded, size: 21),
          ),
      ],
    );
    return Padding(
      padding: const EdgeInsets.only(top: 12, bottom: 4),
      child: Column(
        crossAxisAlignment: user
            ? CrossAxisAlignment.end
            : CrossAxisAlignment.start,
        children: [
          if (user) ...[
            if (line.files.isNotEmpty)
              Wrap(
                alignment: WrapAlignment.end,
                spacing: 6,
                children: [
                  for (final name in line.files)
                    Chip(
                      avatar: const Icon(Icons.attach_file_rounded, size: 18),
                      label: Text(
                        name,
                        overflow: TextOverflow.ellipsis,
                        maxLines: 1,
                      ),
                    ),
                ],
              ),
            if (body.isNotEmpty)
              Padding(
                padding: const EdgeInsetsDirectional.only(start: 24),
                child: Material(
                  color: plain ? Colors.transparent : colors.primaryContainer,
                  borderRadius: const BorderRadiusDirectional.only(
                    topStart: Radius.circular(24),
                    topEnd: Radius.circular(24),
                    bottomStart: Radius.circular(24),
                    bottomEnd: Radius.circular(8),
                  ),
                  child: Padding(
                    padding: plain
                        ? EdgeInsets.zero
                        : const EdgeInsets.symmetric(
                            horizontal: 18,
                            vertical: 12,
                          ),
                    child: SelectionArea(
                      child: Text(
                        body,
                        style: Theme.of(context).textTheme.bodyLarge?.copyWith(
                          color: plain
                              ? colors.onSurface
                              : colors.onPrimaryContainer,
                          height: 1.55,
                        ),
                      ),
                    ),
                  ),
                ),
              ),
          ] else ...[
            _Author(line.author),
            if (line.thinking?.trim().isNotEmpty == true)
              _Thinking(
                text: line.thinking!,
                expanded: expanded ?? options.expandThinking,
                onExpand: onExpand,
                elapsed: line.thinkingMs,
              ),
            if (task != null)
              _TaskCard(card: task, send: send, pending: pending)
            else if (body.isNotEmpty)
              RichMessage(
                source: body,
                options: options,
                save: save,
                open: (url) => send(HomeCommand.openLink, value: url),
              ),
          ],
          if (task == null || body.trim().isNotEmpty) controls,
        ],
      ),
    );
  }
}

class LiveMessage extends StatelessWidget {
  const LiveMessage({
    super.key,
    required this.reply,
    required this.options,
    required this.save,
    this.expanded,
    this.onExpand,
  });
  final LiveReply reply;
  final TranscriptFrame options;
  final SaveFile save;
  final bool? expanded;
  final ValueChanged<bool>? onExpand;
  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      _Author(reply.author, live: true),
      if (reply.thinking?.trim().isNotEmpty == true)
        _Thinking(
          text: reply.thinking!,
          expanded: expanded ?? options.expandThinking,
          onExpand: onExpand,
          live: true,
        ),
      if (reply.body.isNotEmpty)
        RichMessage(
          source: reply.body,
          options: options,
          streaming: true,
          save: save,
        ),
    ],
  );
}

class _Author extends StatelessWidget {
  const _Author(this.name, {this.live = false});
  final String name;
  final bool live;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: Row(
        children: [
          const FeatureIcon(Icons.auto_awesome_rounded, size: 32),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              name,
              style: theme.textTheme.titleSmall?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
          ),
          if (live)
            Semantics(
              label: '正在生成',
              liveRegion: true,
              child: SizedBox.square(
                dimension: 20,
                child: CircularProgressIndicator(
                  strokeWidth: 3,
                  value: MediaQuery.disableAnimationsOf(context) ? 0.7 : null,
                ),
              ),
            ),
        ],
      ),
    );
  }
}

class _Thinking extends StatefulWidget {
  const _Thinking({
    required this.text,
    required this.expanded,
    this.onExpand,
    this.elapsed,
    this.live = false,
  });
  final String text;
  final bool expanded, live;
  final ValueChanged<bool>? onExpand;
  final int? elapsed;

  @override
  State<_Thinking> createState() => _ThinkingState();
}

class _ThinkingState extends State<_Thinking> {
  late bool expanded = widget.expanded;
  bool anchored = false;
  @override
  void didUpdateWidget(_Thinking old) {
    super.didUpdateWidget(old);
    if (old.expanded != widget.expanded) expanded = widget.expanded;
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final ms = widget.elapsed;
    final label = widget.live
        ? '思考过程'
        : ms != null && ms > 0
        ? '思考过程 · ${(ms / 1000).toStringAsFixed(ms < 10000 ? 1 : 0)} 秒'
        : '思考过程';
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Material(
        clipBehavior: Clip.antiAlias,
        color: colors.surfaceContainer,
        animationDuration: AriesMotion.time(context, AriesMotion.reveal),
        borderRadius: BorderRadius.circular(
          expanded ? Expressive.radius : Expressive.large,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Semantics(
              expanded: expanded,
              button: true,
              child: InkWell(
                onTap: () {
                  anchored = true;
                  setState(() => expanded = !expanded);
                  widget.onExpand?.call(expanded);
                },
                child: ConstrainedBox(
                  constraints: const BoxConstraints(minHeight: 48),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 14),
                    child: Row(
                      children: [
                        Icon(
                          Icons.psychology_outlined,
                          size: 20,
                          color: colors.onSurfaceVariant,
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(label, style: theme.textTheme.labelLarge),
                        ),
                        AnimatedRotation(
                          curve: AriesMotion.move,
                          duration: AriesMotion.time(
                            context,
                            AriesMotion.reveal,
                          ),
                          turns: expanded ? 0.5 : 0,
                          child: const Icon(Icons.expand_more_rounded),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
            RevealAnchor(
              anchored: anchored,
              child: MotionReveal(
                show: expanded,
                onEnd: () {
                  if (mounted && anchored) setState(() => anchored = false);
                },
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
                  child: SelectionArea(
                    child: Text(
                      widget.text,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        height: 1.6,
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _TaskCard extends StatelessWidget {
  const _TaskCard({
    required this.card,
    required this.send,
    required this.pending,
  });
  final TranscriptCard card;
  final MessageAction send;
  final bool pending;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final state = TaskState.fromWire(card.status);
    final (icon, label) = switch (card.status) {
      'REJECTED' => (Icons.block_rounded, '已拒绝执行'),
      'PROPOSED' => (Icons.pan_tool_alt_outlined, '等待确认'),
      'BLOCKED' => (Icons.lock_outline_rounded, '暂时无法执行'),
      'STARTING' => (Icons.hourglass_top_rounded, '正在启动'),
      'STOPPING' => (Icons.stop_circle_outlined, '正在停止任务'),
      _ => (
        state.icon,
        switch (state) {
          TaskState.submitted => '已提交闹钟，请在时钟里核实',
          TaskState.reported => '模型报告已完成 · 待核验',
          TaskState.stopped => '任务已自动终止',
          TaskState.cancelled => '任务已取消',
          _ => state.title,
        },
      ),
    };
    final tone = state.error
        ? colors.error
        : state.done && state != TaskState.success
        ? colors.onSurfaceVariant
        : colors.primary;
    final stop = card.action == CardAction.cancel;
    final perform = card.enabled && !pending
        ? () => send(HomeCommand.taskAction)
        : null;
    final action = switch (card.action) {
      CardAction.retry => '重新执行',
      CardAction.setup => '检查权限',
      CardAction.authorize => '开启无障碍',
      CardAction.confirm =>
        card.countdown == null ? '立即执行' : '立即执行 · ${card.countdown} 秒',
      CardAction.cancel => card.enabled ? '停止任务' : '正在停止',
      null => null,
    };
    return Material(
      color: colors.surfaceContainerLow,
      borderRadius: BorderRadius.circular(Expressive.large),
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                MotionSwap(
                  child: Icon(icon, key: ValueKey(card.status), color: tone),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Semantics(
                    liveRegion: true,
                    child: Text(
                      label,
                      style: theme.textTheme.labelLarge?.copyWith(color: tone),
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            SelectionArea(
              child: Text(
                card.command,
                style: theme.textTheme.titleMedium?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
            if (card.background case final background?)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  background ? '在隔离屏幕中执行' : '在主屏幕执行',
                  style: theme.textTheme.labelLarge,
                ),
              ),
            if (card.summary?.isNotEmpty == true && card.summary != label)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  card.summary!,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: colors.onSurfaceVariant,
                  ),
                ),
              ),
            if (card.details || action != null)
              Padding(
                padding: const EdgeInsets.only(top: 14),
                child: Wrap(
                  alignment: WrapAlignment.end,
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    if (card.details)
                      FilledButton.tonal(
                        onPressed: pending
                            ? null
                            : () => send(HomeCommand.taskDetails),
                        child: const Text('任务详情'),
                      ),
                    if (action != null && card.action == CardAction.retry)
                      OutlinedButton(onPressed: perform, child: Text(action))
                    else if (action != null)
                      FilledButton(
                        style: stop
                            ? FilledButton.styleFrom(
                                backgroundColor: colors.errorContainer,
                                foregroundColor: colors.onErrorContainer,
                              )
                            : null,
                        onPressed: perform,
                        child: Text(action),
                      ),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _Editor extends StatefulWidget {
  const _Editor({required this.initial, required this.newer});
  final String initial;
  final bool newer;
  @override
  State<_Editor> createState() => _EditorState();
}

class _EditorState extends State<_Editor> {
  late final draft = TextEditingController(text: widget.initial);
  @override
  void dispose() {
    draft.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    scrollable: true,
    title: const Text('编辑消息'),
    content: TextField(
      controller: draft,
      minLines: 2,
      maxLines: 8,
      autofocus: true,
      decoration: InputDecoration(
        filled: true,
        helperMaxLines: 3,
        helperText: widget.newer ? '发送后会替换这条消息之后的对话。' : null,
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('取消'),
      ),
      ValueListenableBuilder(
        valueListenable: draft,
        builder: (context, value, _) => FilledButton(
          onPressed: value.text.trim().isEmpty
              ? null
              : () => Navigator.pop(context, value.text.trim()),
          child: const Text('重新发送'),
        ),
      ),
    ],
  );
}
