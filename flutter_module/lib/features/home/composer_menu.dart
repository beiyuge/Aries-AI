import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/control_copy.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import '../automation/automation_copy.dart';
import '../automation/effort_options.dart';
import 'home_copy.dart';

/// Paint above the composer, without inserting rows in the transcript or
/// changing its scroll extent. The native host owns back and selection.
class ComposerMenu extends StatelessWidget {
  const ComposerMenu({
    super.key,
    required this.frame,
    required this.inset,
    required this.top,
    required this.effort,
    required this.chooseEffort,
    required this.choose,
    required this.manage,
    required this.dismiss,
  });

  final ComposerFrame frame;
  final double inset, top;
  final bool effort;
  final ValueChanged<String> chooseEffort;
  final void Function(int group, String id) choose;
  final VoidCallback manage;
  final VoidCallback dismiss;

  @override
  Widget build(BuildContext context) {
    final menu = frame.modelMenu;
    return LayoutBuilder(
      builder: (context, box) {
        // Keep the barrier stationary. Slide just the popup out from behind
        // the composer; movement is relative to the menu, not screen height.
        final reserve = (box.maxHeight - 112).clamp(0.0, top);
        return Stack(
          fit: StackFit.expand,
          children: [
            if (menu != null || effort)
              ModalBarrier(
                color: Colors.transparent,
                onDismiss: dismiss,
                semanticsLabel: effort
                    ? ControlCopy.dismissEffort
                    : ControlCopy.dismissModels,
              ),
            Padding(
              padding: EdgeInsets.fromLTRB(inset, reserve, inset, 0),
              child: ClipRect(
                child: AnimatedSwitcher(
                  duration: AriesMotion.time(context, AriesMotion.reveal),
                  reverseDuration: AriesMotion.time(
                    context,
                    AriesMotion.effects,
                  ),
                  switchInCurve: AriesMotion.enter,
                  switchOutCurve: Curves.easeIn,
                  layoutBuilder: (current, outgoing) => Stack(
                    fit: StackFit.expand,
                    children: [
                      for (final child in outgoing)
                        IgnorePointer(child: ExcludeSemantics(child: child)),
                      ?current,
                    ],
                  ),
                  transitionBuilder: (child, animation) {
                    final right = child.key == const ValueKey('effort-menu');
                    return Align(
                      alignment: right
                          ? AlignmentDirectional.bottomEnd
                          : AlignmentDirectional.bottomStart,
                      child: FadeTransition(
                        opacity: animation,
                        child: SlideTransition(
                          position: Tween(
                            begin: const Offset(0, 1),
                            end: Offset.zero,
                          ).animate(animation),
                          child: child,
                        ),
                      ),
                    );
                  },
                  child: menu == null && !effort
                      ? null
                      : ConstrainedBox(
                          key: ValueKey(effort ? 'effort-menu' : 'model-menu'),
                          constraints: BoxConstraints(
                            maxWidth: effort ? 224 : 380,
                            maxHeight: 400,
                          ),
                          child: effort
                              ? EffortOptions(
                                  current: AutomationCopy.selected(
                                    frame.reasoning,
                                  ),
                                  choose: chooseEffort,
                                )
                              : _choices(context, menu!),
                        ),
                ),
              ),
            ),
          ],
        );
      },
    );
  }

  Widget _choices(BuildContext context, ComposerModels menu) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final rows = [
      for (final (index, group) in menu.groups.indexed) ...[
        (index, group, null),
        for (final id in group.models) (index, group, id),
      ],
    ];
    return Material(
      key: const ValueKey('enabled-models'),
      color: colors.surfaceContainerHigh,
      elevation: 4,
      shadowColor: colors.shadow.withValues(alpha: .35),
      borderRadius: BorderRadius.circular(Expressive.large),
      clipBehavior: Clip.antiAlias,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Flexible(
            child: ListView.builder(
              padding: const EdgeInsets.fromLTRB(8, 8, 8, 4),
              primary: false,
              shrinkWrap: true,
              itemCount: rows.isEmpty ? 1 : rows.length,
              itemBuilder: (context, i) {
                if (rows.isEmpty) {
                  return Padding(
                    padding: const EdgeInsets.all(16),
                    child: menu.loading
                        ? const LinearProgressIndicator(
                            semanticsLabel: HomeCopy.loadingModels,
                          )
                        : const Text(HomeCopy.noEnabledModels),
                  );
                }
                final (index, group, id) = rows[i];
                if (id == null) {
                  return Padding(
                    padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
                    child: Text(
                      group.name,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.labelLarge?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                  );
                }
                final selected = group.active && frame.model == id;
                return Material(
                  color: selected
                      ? colors.primaryContainer
                      : Colors.transparent,
                  shape: const StadiumBorder(),
                  clipBehavior: Clip.antiAlias,
                  child: ListTile(
                    shape: const StadiumBorder(),
                    minTileHeight: 48,
                    selected: selected,
                    selectedColor: colors.onPrimaryContainer,
                    title: Text(
                      id,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    trailing: selected ? const Icon(Icons.check_rounded) : null,
                    onTap: () => choose(index, id),
                  ),
                );
              },
            ),
          ),
          const Divider(height: 1),
          Align(
            alignment: AlignmentDirectional.centerStart,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
              child: TextButton.icon(
                icon: const Icon(Icons.tune_rounded),
                label: const Text(HomeCopy.manageModels),
                onPressed: manage,
              ),
            ),
          ),
        ],
      ),
    );
  }
}
