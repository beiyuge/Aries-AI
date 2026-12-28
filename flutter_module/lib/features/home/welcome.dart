import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import 'home_copy.dart';

class Welcome extends StatelessWidget {
  const Welcome({
    super.key,
    required this.palette,
    required this.suggest,
    this.topInset = 0,
  });
  final double topInset;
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
    final tones = [
      (colors.primaryContainer, colors.onPrimaryContainer),
      (colors.tertiaryContainer, colors.onTertiaryContainer),
      (colors.secondaryContainer, colors.onSecondaryContainer),
      (colors.primaryContainer, colors.onPrimaryContainer),
    ];
    return ListView(
      padding: EdgeInsets.fromLTRB(
        p.padding,
        topInset + p.padding * 1.25,
        p.padding,
        p.gap,
      ),
      children: [
        Row(
          children: [
            const FeatureIcon(Icons.auto_awesome_rounded),
            SizedBox(width: p.gap),
            Expanded(
              child: Text(
                HomeCopy.title,
                style: theme.textTheme.headlineSmall?.copyWith(
                  fontWeight: FontWeight.w800,
                  letterSpacing: -.45,
                ),
              ),
            ),
          ],
        ),
        SizedBox(height: p.gap),
        Text(
          HomeCopy.description,
          style: theme.textTheme.bodyMedium?.copyWith(
            color: colors.onSurfaceVariant,
          ),
        ),
        SizedBox(height: p.padding * 1.25),
        Text(
          HomeCopy.tryThese,
          style: theme.textTheme.labelLarge?.copyWith(
            color: colors.primary,
            fontWeight: FontWeight.w700,
          ),
        ),
        SizedBox(height: p.gap),
        for (final (i, prompt) in HomeCopy.suggestions.indexed)
          Padding(
            padding: const EdgeInsets.only(bottom: Expressive.gap),
            child: GroupItem(
              index: i,
              count: HomeCopy.suggestions.length,
              color: colors.surfaceContainer,
              onTap: suggest == null ? null : () => suggest!(prompt),
              child: Padding(
                padding: EdgeInsets.symmetric(horizontal: p.gap, vertical: 8),
                child: Row(
                  children: [
                    DecoratedBox(
                      decoration: BoxDecoration(
                        color: tones[i].$1,
                        borderRadius: BorderRadius.circular(i.isEven ? 20 : 12),
                      ),
                      child: SizedBox.square(
                        dimension: 36,
                        child: Icon(icons[i], size: 21, color: tones[i].$2),
                      ),
                    ),
                    SizedBox(width: p.gap),
                    Expanded(
                      child: Text(
                        prompt,
                        style: theme.textTheme.bodyMedium?.copyWith(
                          fontWeight: FontWeight.w500,
                        ),
                      ),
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
      ],
    );
  }
}
