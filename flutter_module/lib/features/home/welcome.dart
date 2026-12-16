import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import 'home_copy.dart';

class Welcome extends StatelessWidget {
  const Welcome({super.key, required this.palette, required this.suggest});
  final TaskPalette palette;
  final ValueChanged<String>? suggest;

  static const icons = [
    Icons.search_rounded,
    Icons.document_scanner_outlined,
    Icons.alarm_rounded,
    Icons.train_outlined,
  ];

  @override
  Widget build(BuildContext context) {
    final p = palette;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return ListView(
      padding: EdgeInsets.fromLTRB(
        p.padding,
        p.padding * 1.4,
        p.padding,
        p.gap,
      ),
      children: [
        Row(
          children: [
            DecoratedBox(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(p.radius),
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [colors.primary, colors.secondary],
                ),
              ),
              child: Padding(
                padding: EdgeInsets.all(p.gap),
                child: Icon(
                  Icons.auto_awesome_rounded,
                  size: 28,
                  color: colors.onPrimary,
                ),
              ),
            ),
            SizedBox(width: p.gap),
            Expanded(
              child: Text(
                HomeCopy.title,
                style: theme.textTheme.headlineSmall?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
        SizedBox(height: p.gap * 1.4),
        Text(
          HomeCopy.description,
          style: theme.textTheme.bodyMedium?.copyWith(
            color: colors.onSurfaceVariant,
          ),
        ),
        SizedBox(height: p.padding * 1.25),
        Text(
          HomeCopy.tryThese,
          style: theme.textTheme.labelMedium?.copyWith(
            color: colors.onSurfaceVariant,
          ),
        ),
        for (final (i, prompt) in HomeCopy.suggestions.indexed)
          Padding(
            padding: EdgeInsets.only(top: p.gap),
            child: Material(
              color: colors.surfaceContainer,
              borderRadius: BorderRadius.circular(p.radius),
              clipBehavior: Clip.antiAlias,
              child: InkWell(
                onTap: suggest == null ? null : () => suggest!(prompt),
                child: Container(
                  constraints: const BoxConstraints(minHeight: 52),
                  padding: EdgeInsets.symmetric(
                    horizontal: p.gap * 1.35,
                    vertical: p.gap,
                  ),
                  child: Row(
                    children: [
                      Icon(icons[i], size: 21, color: colors.primary),
                      SizedBox(width: p.gap),
                      Expanded(
                        child: Text(prompt, style: theme.textTheme.bodyMedium),
                      ),
                      SizedBox(width: p.gap / 2),
                      Icon(
                        Icons.north_east_rounded,
                        size: 17,
                        color: colors.onSurfaceVariant,
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}
