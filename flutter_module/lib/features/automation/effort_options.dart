import 'package:flutter/material.dart';
import 'automation_copy.dart';

/// The same five choices on the home composer and in automation settings.
class EffortOptions extends StatelessWidget {
  const EffortOptions({super.key, required this.value, required this.choose});
  final String? value;
  final ValueChanged<String>? choose;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Wrap(
      spacing: 4,
      children: [
        for (final option in AutomationCopy.efforts.entries)
          ChoiceChip(
            key: ValueKey('effort-${option.key}'),
            label: Text(option.value),
            showCheckmark: false,
            selected: option.key == value,
            selectedColor: colors.primary,
            labelStyle: TextStyle(
              color: choose == null
                  ? colors.onSurfaceVariant
                  : option.key == value
                  ? colors.onPrimary
                  : colors.onSurface,
              fontWeight: FontWeight.w600,
            ),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(
                option.key == value ? 28 : 10,
              ),
            ),
            onSelected: choose == null
                ? null
                : (selected) {
                    if (selected) choose!(option.key);
                  },
          ),
      ],
    );
  }
}
