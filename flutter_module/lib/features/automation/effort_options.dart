import 'package:flutter/material.dart';
import '../../design_system/expressive.dart';
import 'automation_copy.dart';

/// Both entry points use the same rows, selection and initial scroll position.
class EffortOptions extends StatefulWidget {
  const EffortOptions({
    super.key,
    required this.current,
    required this.choose,
    this.sheet = false,
  });
  final bool sheet;
  final String current;
  final ValueChanged<String> choose;
  @override
  State<EffortOptions> createState() => _EffortOptionsState();
}

class _EffortOptionsState extends State<EffortOptions> {
  final selected = GlobalKey();
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final context = selected.currentContext;
      if (mounted && context != null) {
        Scrollable.ensureVisible(context, alignment: .5);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Material(
      key: const ValueKey('effort-selector'),
      color: colors.surfaceContainerHigh,
      elevation: widget.sheet ? 0 : 4,
      shadowColor: colors.shadow.withValues(alpha: .35),
      borderRadius: widget.sheet
          ? BorderRadius.zero
          : BorderRadius.circular(Expressive.large),
      clipBehavior: Clip.antiAlias,
      child: SingleChildScrollView(
        primary: false,
        padding: const EdgeInsets.all(8),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final option in AutomationCopy.efforts) item(colors, option),
          ],
        ),
      ),
    );
  }

  Widget item(ColorScheme colors, String option) {
    final active = option == widget.current;
    return Material(
      key: active ? selected : null,
      shape: const StadiumBorder(),
      clipBehavior: Clip.antiAlias,
      color: active ? colors.primaryContainer : Colors.transparent,
      child: ListTile(
        key: ValueKey('effort-$option'),
        minTileHeight: 48,
        shape: const StadiumBorder(),
        selected: active,
        selectedColor: colors.onPrimaryContainer,
        title: Text(option),
        trailing: active ? const Icon(Icons.check_rounded) : null,
        onTap: () => widget.choose(option),
      ),
    );
  }
}
