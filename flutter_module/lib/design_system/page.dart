import 'package:flutter/material.dart';
import '../core/task_api.g.dart';
import 'aries_theme.dart';
import 'control_copy.dart';
import 'expressive.dart';

/// Secondary destinations share one accessible back action.
/// The home tab strip is drawn separately by the Android host.
class AriesPageBar extends StatelessWidget implements PreferredSizeWidget {
  const AriesPageBar({
    super.key,
    required this.title,
    required this.onBack,
    this.actions = const [],
  });
  final String title;
  final VoidCallback? onBack;
  final List<Widget> actions;

  @override
  Size get preferredSize => const Size.fromHeight(64);

  @override
  Widget build(BuildContext context) => AppBar(
    centerTitle: true,
    toolbarHeight: preferredSize.height,
    leadingWidth: 64,
    leading: Center(
      child: IconButton.filledTonal(
        tooltip: ControlCopy.back,
        onPressed: onBack,
        icon: const Icon(Icons.arrow_back_rounded),
      ),
    ),
    title: FittedBox(
      fit: BoxFit.scaleDown,
      child: Text(
        title,
        style: Theme.of(
          context,
        ).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w700),
      ),
    ),
    actionsPadding: const EdgeInsetsDirectional.only(end: 8),
    actions: actions,
  );
}

class AriesSection extends StatelessWidget {
  const AriesSection({
    super.key,
    required this.title,
    required this.icon,
    required this.palette,
    this.featured = false,
    required this.children,
  });
  final String title;
  final IconData icon;
  final TaskPalette palette;
  final bool featured;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final fill = colors.surfaceContainerLow;
    return Material(
      color: fill,
      borderRadius: BorderRadius.circular(Expressive.large),
      clipBehavior: Clip.antiAlias,
      child: Padding(
        padding: EdgeInsets.all(palette.padding),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: palette.gap,
          children: [
            Row(
              children: [
                if (featured)
                  FeatureIcon(icon, size: 40)
                else
                  CircleAvatar(
                    radius: 20,
                    backgroundColor: colors.primaryContainer,
                    foregroundColor: colors.onPrimaryContainer,
                    child: Icon(icon, size: 22),
                  ),
                SizedBox(width: palette.gap),
                Expanded(
                  child: Semantics(
                    header: true,
                    child: Text(
                      title,
                      style: theme.textTheme.titleMedium?.copyWith(
                        color: legible(colors.onSurface, fill),
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                ),
              ],
            ),
            ...children,
          ],
        ),
      ),
    );
  }
}
