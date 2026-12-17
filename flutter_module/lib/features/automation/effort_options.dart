import 'package:flutter/material.dart';
import 'automation_copy.dart';
import '../../design_system/expressive.dart';

/// The same choices on the home composer and in automation settings.
class EffortOptions extends StatelessWidget {
  const EffortOptions({
    super.key,
    required this.value,
    required this.choose,
    this.inline = false,
  });
  final bool inline;
  final String? value;
  final ValueChanged<String>? choose;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    const options = AutomationCopy.efforts;
    final current = AutomationCopy.selected(value);
    final chips = <Widget>[
      for (final (index, option) in options.indexed)
        ChoiceChip(
          labelPadding: inline
              ? const EdgeInsets.symmetric(horizontal: 3)
              : null,
          padding: inline ? const EdgeInsets.symmetric(horizontal: 6) : null,
          backgroundColor: inline ? colors.surfaceContainerHigh : null,
          side: inline ? BorderSide.none : null,
          key: ValueKey('effort-$option'),
          label: Text(option),
          showCheckmark: false,
          selected: option == current,
          selectedColor: colors.primary,
          labelStyle: TextStyle(
            color: choose == null
                ? colors.onSurfaceVariant
                : option == current
                ? colors.onPrimary
                : colors.onSurface,
            fontWeight: FontWeight.w600,
          ),
          shape: RoundedRectangleBorder(
            borderRadius: inline && option != current
                ? Expressive.join(index, options.length, horizontal: true)
                : BorderRadius.circular(option == current ? 28 : 10),
          ),
          onSelected: choose == null
              ? null
              : (selected) {
                  if (selected) choose!(option);
                },
        ),
    ];
    if (!inline) return Wrap(spacing: 4, children: chips);
    // Keep the composer anchored when space or the text scale changes.
    return _EffortStrip(index: options.indexOf(current), chips: chips);
  }
}

class _EffortStrip extends StatefulWidget {
  const _EffortStrip({required this.index, required this.chips});
  final int index;
  final List<Widget> chips;
  @override
  State<_EffortStrip> createState() => _EffortStripState();
}

class _EffortStripState extends State<_EffortStrip> {
  final selected = GlobalKey();
  final controller = ScrollController();

  @override
  void initState() {
    super.initState();
    // Target only the horizontal strip. The timeline and keyboard stay put.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || !controller.hasClients) return;
      final render = selected.currentContext?.findRenderObject();
      if (render != null && render.attached) {
        controller.position.ensureVisible(render, alignment: .5);
      }
    });
  }

  @override
  void dispose() {
    controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => SingleChildScrollView(
    controller: controller,
    scrollDirection: Axis.horizontal,
    child: Row(
      spacing: Expressive.gap,
      children: [
        for (final (index, chip) in widget.chips.indexed)
          if (index == widget.index)
            KeyedSubtree(key: selected, child: chip)
          else
            chip,
      ],
    ),
  );
}
