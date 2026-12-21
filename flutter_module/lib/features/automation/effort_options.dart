import 'package:flutter/material.dart';
import 'automation_copy.dart';

/// The preferences page uses the same effort names as the composer menu.
class EffortOptions extends StatelessWidget {
  const EffortOptions({super.key, required this.value, required this.choose});
  final String? value;
  final ValueChanged<String>? choose;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    const options = AutomationCopy.efforts;
    final current = AutomationCopy.selected(value);
    final chips = <Widget>[
      for (final option in options)
        ChoiceChip(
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
            borderRadius: BorderRadius.circular(option == current ? 28 : 10),
          ),
          onSelected: choose == null
              ? null
              : (selected) {
                  if (selected) choose!(option);
                },
        ),
    ];
    return Wrap(spacing: 4, children: chips);
  }
}
