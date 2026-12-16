import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../automation/effort_options.dart';
import '../automation/automation_copy.dart';
import 'home_copy.dart';

class ComposerToolbar extends StatelessWidget {
  const ComposerToolbar({
    super.key,
    required this.model,
    required this.gap,
    required this.options,
    required this.act,
    required this.toggle,
  });
  final ComposerFrame model;
  final double gap;
  final bool options;
  final void Function(HomeCommand command, {String? value})? act;
  final VoidCallback? toggle;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final effort =
        AutomationCopy.efforts[model.reasoning] ??
        AutomationCopy.efforts['default']!;
    final active = act != null;
    final mode = model.agent ? HomeCopy.agent : HomeCopy.chat;
    final name = model.model.isEmpty ? HomeCopy.model : model.model;
    final chooseModel = Expanded(
      child: TextButton(
        onPressed: active ? () => act!(HomeCommand.model) : null,
        style: TextButton.styleFrom(
          alignment: AlignmentDirectional.centerStart,
          padding: EdgeInsets.symmetric(horizontal: gap / 2),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Flexible(
              child: Text(name, overflow: TextOverflow.ellipsis, maxLines: 1),
            ),
            const Icon(Icons.expand_more_rounded, size: 18),
          ],
        ),
      ),
    );
    final chooseMode = Semantics(
      toggled: model.agent,
      label: HomeCopy.mode,
      child: TextButton(
        onPressed: active
            ? () => act!(HomeCommand.agent, value: (!model.agent).toString())
            : null,
        style: TextButton.styleFrom(
          backgroundColor: model.agent
              ? colors.primary
              : colors.surfaceContainerHigh,
          foregroundColor: model.agent ? colors.onPrimary : colors.onSurface,
          padding: EdgeInsets.symmetric(horizontal: gap * .8),
          minimumSize: const Size(48, 40),
        ).copyWith(shape: Expressive.connected(0, 2)),
        child: Text(mode),
      ),
    );
    final chooseEffort = Tooltip(
      message: model.local
          ? AutomationCopy.localNote
          : AutomationCopy.reasoning,
      child: TextButton(
        onPressed: toggle,
        style: TextButton.styleFrom(
          backgroundColor: options
              ? colors.primaryContainer
              : colors.surfaceContainerHigh,
          foregroundColor: options
              ? colors.onPrimaryContainer
              : colors.onSurface,
          minimumSize: const Size(48, 40),
          padding: EdgeInsets.symmetric(horizontal: gap * .8),
        ).copyWith(shape: Expressive.connected(1, 2)),
        child: Text(
          '${HomeCopy.effort} · $effort',
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
      ),
    );
    final newChat = IconButton(
      tooltip: HomeCopy.newChat,
      onPressed: active ? () => act!(HomeCommand.newChat) : null,
      icon: const Icon(Icons.add_comment_outlined, size: 20),
    );
    return LayoutBuilder(
      builder: (context, bounds) {
        final labelSize =
            Theme.of(context).textTheme.labelLarge?.fontSize ?? 14;
        final scale =
            MediaQuery.textScalerOf(context).scale(labelSize) / labelSize;
        if (bounds.maxWidth >= 234 * scale + (model.empty ? 0 : 48)) {
          return Row(
            children: [
              chooseModel,
              chooseMode,
              const SizedBox(width: Expressive.gap),
              chooseEffort,
              if (!model.empty) newChat,
            ],
          );
        }
        return Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(children: [chooseModel, if (!model.empty) newChat]),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                chooseMode,
                const SizedBox(width: Expressive.gap),
                Flexible(child: chooseEffort),
              ],
            ),
          ],
        );
      },
    );
  }
}

class ReasoningPanel extends StatelessWidget {
  const ReasoningPanel({
    super.key,
    required this.value,
    required this.choose,
    required this.gap,
  });
  final String? value;
  final ValueChanged<String>? choose;
  final double gap;
  @override
  Widget build(BuildContext context) => Padding(
    padding: EdgeInsets.symmetric(horizontal: gap, vertical: gap / 2),
    child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          AutomationCopy.reasoning,
          style: Theme.of(context).textTheme.titleSmall,
        ),
        EffortOptions(value: value, choose: choose),
        Text(
          AutomationCopy.reasoningNote,
          style: Theme.of(context).textTheme.bodySmall,
        ),
      ],
    ),
  );
}
