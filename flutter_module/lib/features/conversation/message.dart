import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import 'chat_actions.dart';
import 'conversation_copy.dart';
import 'rich_message.dart';
import 'reveal_anchor.dart';
import 'task_card.dart';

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
          title: const Text(ConversationCopy.regenerateTitle),
          content: const Text(ConversationCopy.regenerateHint),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text(ConversationCopy.cancel),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text(ConversationCopy.regenerate),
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
            tooltip: ConversationCopy.copyMessage,
            onPressed: () => copyText(context, body),
            icon: const Icon(Icons.content_copy_rounded, size: 19),
          ),
        if (user && body.trim().isNotEmpty)
          IconButton(
            tooltip: ConversationCopy.edit,
            onPressed: busy || pending ? null : () => _edit(context),
            icon: const Icon(Icons.edit_outlined, size: 20),
          ),
        if (line.retryable && task == null)
          IconButton(
            tooltip: ConversationCopy.regenerate,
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
            if (task != null &&
                line.instruction != null &&
                body.trim().isNotEmpty &&
                !body.startsWith('待转交自动化命令：'))
              RichMessage(
                source: body,
                options: options,
                save: save,
                open: (url) => send(HomeCommand.openLink, value: url),
              ),
            if (line.thinking?.trim().isNotEmpty == true)
              _Thinking(
                text: line.thinking!,
                expanded: expanded ?? options.expandThinking,
                onExpand: onExpand,
                elapsed: line.thinkingMs,
              ),
            if (task != null)
              Padding(
                padding: EdgeInsets.only(
                  top: line.thinking?.trim().isNotEmpty == true ? 8 : 0,
                ),
                child: TaskCard(
                  line: line,
                  card: task,
                  send: send,
                  pending: pending,
                ),
              )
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
              label: ConversationCopy.generating,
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
    final label = ConversationCopy.reasoning(
      widget.live ? null : widget.elapsed,
    );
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
    title: const Text(ConversationCopy.edit),
    content: TextField(
      controller: draft,
      minLines: 2,
      maxLines: 8,
      autofocus: true,
      decoration: InputDecoration(
        filled: true,
        helperMaxLines: 3,
        helperText: widget.newer ? ConversationCopy.editHint : null,
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text(ConversationCopy.cancel),
      ),
      ValueListenableBuilder(
        valueListenable: draft,
        builder: (context, value, _) => FilledButton(
          onPressed: value.text.trim().isEmpty
              ? null
              : () => Navigator.pop(context, value.text.trim()),
          child: const Text(ConversationCopy.resend),
        ),
      ),
    ],
  );
}
