import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';
import 'guide_copy.dart';

/// Actions capture the exact frame that created their button.
class GuideControls {
  const GuideControls(this.frame, this.pending, this._send);
  final GuideFrame frame;
  final GuideCommand? pending;
  final ValueChanged<GuideAction> _send;

  TaskPalette get palette => frame.palette;
  bool get busy => pending != null;
  VoidCallback? action(
    GuideCommand command, {
    bool? flag,
    int? item,
    int? source,
    FeedbackPart? part,
  }) => busy
      ? null
      : () => _send(
          GuideAction(
            command: command,
            flag: flag,
            item: item,
            source: source,
            part: part,
          ),
        );
}

class GuideLayout extends StatelessWidget {
  const GuideLayout(
    this.controls, {
    super.key,
    required this.sections,
    this.footer,
    this.title,
  });
  final GuideControls controls;
  final List<Widget> sections;
  final Widget? footer;
  final String? title;

  @override
  Widget build(BuildContext context) {
    final page = controls.frame.page;
    final welcome = page == GuidePage.welcome;
    final p = controls.palette;
    final back = controls.action(GuideCommand.back);
    Widget constrained(Widget child) => Center(
      heightFactor: 1,
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 680),
        child: child,
      ),
    );
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (popped, _) {
        if (!popped && !welcome) back?.call();
      },
      child: Scaffold(
        appBar: welcome
            ? null
            : AriesPageBar(title: title ?? GuideCopy.title(page), onBack: back),
        body: SafeArea(
          top: welcome,
          bottom: footer == null,
          child: constrained(
            ListView.separated(
              key: PageStorageKey(page),
              padding: EdgeInsets.all(p.padding),
              itemCount: sections.length,
              itemBuilder: (_, index) => sections[index],
              separatorBuilder: (_, _) => SizedBox(height: p.gap),
            ),
          ),
        ),
        bottomNavigationBar: footer == null
            ? null
            : SafeArea(
                top: false,
                child: constrained(
                  Padding(
                    padding: EdgeInsets.fromLTRB(
                      p.padding,
                      p.gap / 2,
                      p.padding,
                      p.gap,
                    ),
                    child: SizedBox(width: double.infinity, child: footer),
                  ),
                ),
              ),
      ),
    );
  }
}

class GuideHeading extends StatelessWidget {
  const GuideHeading(this.title, {super.key, this.body, this.large = false});
  final String title;
  final String? body;
  final bool large;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: 6,
      children: [
        Semantics(
          header: true,
          child: Text(
            title,
            style:
                (large
                        ? theme.textTheme.headlineSmall
                        : theme.textTheme.titleMedium)
                    ?.copyWith(fontWeight: FontWeight.w700),
          ),
        ),
        if (body case final detail?)
          Text(
            detail,
            style: theme.textTheme.bodyMedium?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
      ],
    );
  }
}

class GuideRow {
  const GuideRow(
    this.icon,
    this.title, {
    this.detail,
    this.tap,
    this.badge,
    this.ready = false,
  });
  final IconData icon;
  final String title;
  final String? detail, badge;
  final VoidCallback? tap;
  final bool ready;
}

/// A connected group keeps status and action on one accessible row.
class GuideGroup extends StatelessWidget {
  const GuideGroup(this.rows, {super.key});
  final List<GuideRow> rows;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: Expressive.gap,
      children: [
        for (final (index, row) in rows.indexed)
          GroupItem(
            index: index,
            count: rows.length,
            color: colors.surfaceContainer,
            onTap: row.tap,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 13),
              child: Row(
                children: [
                  Icon(row.icon, color: colors.primary),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      spacing: 4,
                      children: [
                        Wrap(
                          crossAxisAlignment: WrapCrossAlignment.center,
                          spacing: 8,
                          runSpacing: 4,
                          children: [
                            Text(
                              row.title,
                              style: theme.textTheme.titleSmall?.copyWith(
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                            if (row.badge case final label?)
                              DecoratedBox(
                                decoration: BoxDecoration(
                                  color: row.ready
                                      ? colors.primaryContainer
                                      : colors.secondaryContainer,
                                  borderRadius: BorderRadius.circular(
                                    Expressive.radius,
                                  ),
                                ),
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 10,
                                    vertical: 4,
                                  ),
                                  child: Text(
                                    label,
                                    style: theme.textTheme.labelMedium
                                        ?.copyWith(
                                          color: row.ready
                                              ? colors.onPrimaryContainer
                                              : colors.onSecondaryContainer,
                                        ),
                                  ),
                                ),
                              ),
                          ],
                        ),
                        if (row.detail case final detail?)
                          Text(
                            detail,
                            style: theme.textTheme.bodyMedium?.copyWith(
                              color: colors.onSurfaceVariant,
                            ),
                          ),
                      ],
                    ),
                  ),
                  if (row.ready || row.tap != null) ...[
                    const SizedBox(width: 8),
                    Icon(
                      row.ready
                          ? Icons.check_circle_rounded
                          : Icons.chevron_right_rounded,
                      color: row.ready
                          ? colors.primary
                          : colors.onSurfaceVariant,
                    ),
                  ],
                ],
              ),
            ),
          ),
      ],
    );
  }
}
