import 'package:flutter/material.dart';
import '../core/task_api.g.dart';

double contrast(Color a, Color b) {
  final x = a.computeLuminance();
  final y = b.computeLuminance();
  return x > y ? (x + .05) / (y + .05) : (y + .05) / (x + .05);
}

Color legible(Color candidate, Color background) {
  if (contrast(candidate, background) >= 4.5) return candidate;
  final end =
      contrast(Colors.black, background) > contrast(Colors.white, background)
      ? Colors.black
      : Colors.white;
  for (var step = 1; step <= 20; step++) {
    final adjusted = Color.lerp(candidate, end, step / 20)!;
    if (contrast(adjusted, background) >= 4.5) return adjusted;
  }
  return end;
}

ThemeData ariesTheme(TaskPalette? p) {
  if (p == null) return ThemeData(useMaterial3: true);
  final surface = Color(p.surface);
  final seed = Color(p.primary);
  final primary = legible(seed, surface);
  final base = ColorScheme.fromSeed(
    seedColor: seed,
    brightness: ThemeData.estimateBrightnessForColor(surface),
  );
  final colors = base.copyWith(
    surface: surface,
    surfaceContainer: Color(p.container),
    onSurface: legible(Color(p.onSurface), surface),
    onSurfaceVariant: legible(base.onSurfaceVariant, surface),
    primary: primary,
    onPrimary: legible(base.onPrimary, primary),
    outlineVariant: Color(p.outline),
    error: legible(Color(p.error), surface),
  );
  return ThemeData(
    useMaterial3: true,
    colorScheme: colors,
    scaffoldBackgroundColor: surface,
    appBarTheme: AppBarTheme(
      backgroundColor: surface,
      foregroundColor: colors.onSurface,
      centerTitle: true,
    ),
    filledButtonTheme: const FilledButtonThemeData(
      style: ButtonStyle(minimumSize: WidgetStatePropertyAll(Size(0, 48))),
    ),
    outlinedButtonTheme: const OutlinedButtonThemeData(
      style: ButtonStyle(minimumSize: WidgetStatePropertyAll(Size(0, 48))),
    ),
  );
}
