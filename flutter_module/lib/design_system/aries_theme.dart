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

// A panel can receive voice levels or task progress every frame. Reuse the
// palette until a color changes, without retaining any task or conversation.
typedef _Tones = (int, int, int, int, int, int, double?, String?);
(_Tones, ThemeData)? _cached;

ThemeData ariesTheme(TaskPalette? p) {
  if (p == null) return _typography(ThemeData(useMaterial3: true), 1);
  final key = (
    p.primary,
    p.surface,
    p.onSurface,
    p.container,
    p.outline,
    p.error,
    p.fontScale,
    p.fontFamily,
  );
  final previous = _cached;
  if (previous != null && previous.$1 == key) return previous.$2;
  final surface = Color(p.surface);
  final container = Color(p.container);
  final seed = Color(p.primary);
  final brightness = ThemeData.estimateBrightnessForColor(surface);
  final base = ColorScheme.fromSeed(
    seedColor: seed,
    brightness: brightness,
    dynamicSchemeVariant: DynamicSchemeVariant.expressive,
  );
  // Keep Aries' user-selected accent on actions. Expressive complementary
  // tones distinguish selections, information and secondary actions.
  final accent = ColorScheme.fromSeed(seedColor: seed, brightness: brightness);
  Color foreground(Color candidate) =>
      legible(legible(candidate, surface), container);
  final primary = foreground(accent.primary);
  final colors = base.copyWith(
    surface: surface,
    surfaceContainer: container,
    onSurface: foreground(Color(p.onSurface)),
    onSurfaceVariant: foreground(base.onSurfaceVariant),
    primary: primary,
    primaryContainer: accent.primaryContainer,
    onPrimaryContainer: accent.onPrimaryContainer,
    onPrimary: legible(accent.onPrimary, primary),
    outlineVariant: Color(p.outline),
    error: foreground(Color(p.error)),
  );
  final button = ButtonStyle(
    minimumSize: const WidgetStatePropertyAll(Size(0, 48)),
    shape: WidgetStateProperty.resolveWith(
      (states) => RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(
          states.contains(WidgetState.pressed) ? 12 : 28,
        ),
      ),
    ),
    animationDuration: const Duration(milliseconds: 180),
  );
  final theme = ThemeData(
    fontFamily: switch (p.fontFamily) {
      'serif' => 'serif',
      'sans_serif' => 'sans-serif',
      'monospace' => 'monospace',
      _ => null,
    },
    useMaterial3: true,
    colorScheme: colors,
    scaffoldBackgroundColor: surface,
    appBarTheme: AppBarTheme(
      backgroundColor: surface,
      foregroundColor: colors.onSurface,
      centerTitle: true,
    ),
    filledButtonTheme: FilledButtonThemeData(style: button),
    outlinedButtonTheme: OutlinedButtonThemeData(style: button),
    dialogTheme: DialogThemeData(
      elevation: 0,
      backgroundColor: colors.surfaceContainerHigh,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
    ),
    chipTheme: ChipThemeData(
      backgroundColor: colors.surfaceContainerHigh,
      selectedColor: colors.primaryContainer,
      side: BorderSide.none,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
    ),
  );
  final scale = (p.fontScale ?? 1).clamp(.7, 2.0).toDouble();
  final scaled = _typography(theme, scale);
  _cached = (key, scaled);
  return scaled;
}

// Resolve CJK sizes before scaling, including the initial loading frame. All
// frames must share the same TextStyle.inherit while AnimatedTheme interpolates.
ThemeData _typography(ThemeData theme, double scale) {
  TextTheme scaleText(TextTheme text) =>
      theme.typography.dense.merge(text).apply(fontSizeFactor: scale);
  return theme.copyWith(
    textTheme: scaleText(theme.textTheme),
    primaryTextTheme: scaleText(theme.primaryTextTheme),
  );
}
