import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/motion.dart';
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
    required this.choose,
  });
  final ComposerFrame model;
  final double gap;
  final bool options;
  final void Function(HomeCommand command, {String? value})? act;
  final VoidCallback? toggle;
  final ValueChanged<String>? choose;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final effort = AutomationCopy.selected(model.reasoning);
    final active = act != null;
    final name = model.model.isEmpty ? HomeCopy.model : model.model;
    final chooseModel = Expanded(
      child: TextButton(
        key: const ValueKey('composer-model'),
        onPressed: active && model.editable
            ? () => act!(HomeCommand.model)
            : null,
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
            AnimatedRotation(
              turns: model.modelMenu == null ? 0 : .5,
              duration: AriesMotion.time(context, AriesMotion.effects),
              child: const Icon(Icons.expand_less_rounded, size: 18),
            ),
          ],
        ),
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
        ),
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
    return MotionSwap(
      child: options
          ? Row(
              key: const ValueKey('effort-selector'),
              children: [
                IconButton.filledTonal(
                  tooltip: '收起思考选项',
                  icon: const Icon(Icons.chevron_left_rounded),
                  onPressed: toggle,
                ),
                Expanded(
                  child: EffortOptions(
                    value: model.reasoning,
                    choose: choose,
                    inline: true,
                  ),
                ),
              ],
            )
          : LayoutBuilder(
              key: const ValueKey('composer-toolbar'),
              builder: (context, bounds) {
                final scale = MediaQuery.textScalerOf(context).scale(14) / 14;
                if (bounds.maxWidth >= 188 * scale + (model.empty ? 0 : 48)) {
                  return Row(
                    children: [
                      chooseModel,
                      chooseEffort,
                      if (!model.empty) newChat,
                    ],
                  );
                }
                return Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(children: [chooseModel, if (!model.empty) newChat]),
                    chooseEffort,
                  ],
                );
              },
            ),
    );
  }
}
