import 'package:aries_ui/design_system/aries_theme.dart';
import 'package:aries_ui/design_system/expressive.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'task_page_test.dart' show samplePalette;

void main() {
  test('connected lists have continuous outside and inset inside corners', () {
    final first = Expressive.join(0, 3);
    final mid = Expressive.join(1, 3);
    final last = Expressive.join(2, 3);
    expect(first.topLeft, last.bottomRight);
    expect(mid.topLeft, first.bottomLeft);
    expect(last.topRight, mid.bottomRight);
    expect(first.topLeft.x, greaterThan(mid.topLeft.x));
    final right = Expressive.connected(1, 2);
    expect(right.resolve({WidgetState.pressed}), isNot(right.resolve({})));
  });

  test('voice levels reuse theme data and new contrast roles refresh it', () {
    final theme = ariesTheme(samplePalette());
    expect(identical(ariesTheme(samplePalette()), theme), isTrue);
    final night = ariesTheme(samplePalette(dark: true));
    expect(identical(night, theme), isFalse);
    for (final scheme in [theme.colorScheme, night.colorScheme]) {
      for (final pair in [
        (scheme.primaryContainer, scheme.onPrimaryContainer),
        (scheme.secondaryContainer, scheme.onSecondaryContainer),
        (scheme.tertiaryContainer, scheme.onTertiaryContainer),
        (scheme.errorContainer, scheme.onErrorContainer),
        (scheme.surfaceContainerLow, scheme.onSurface),
      ]) {
        expect(contrast(pair.$1, pair.$2), greaterThanOrEqualTo(4.5));
      }
    }
  });
  testWidgets(
    'pressed shape keeps the touch target and honors reduced motion',
    (tester) async {
      var taps = 0;
      await tester.pumpWidget(
        MaterialApp(
          home: MediaQuery(
            data: const MediaQueryData(disableAnimations: true),
            child: Center(
              child: GroupItem(
                index: 0,
                count: 3,
                color: Colors.white,
                onTap: () => taps++,
                child: const Text('操作'),
              ),
            ),
          ),
        ),
      );
      final item = find.byType(GroupItem);
      Material surface() => tester.widget<Material>(
        find.descendant(of: item, matching: find.byType(Material)).first,
      );
      expect(surface().animationDuration, Duration.zero);
      final initial = surface().borderRadius;
      final size = tester.getSize(item);
      expect(size.height, greaterThanOrEqualTo(48));
      final finger = await tester.startGesture(tester.getCenter(item));
      await tester.pump(const Duration(milliseconds: 130));
      expect(surface().borderRadius, isNot(initial));
      expect(tester.getSize(item), size);
      await finger.up();
      await tester.pumpAndSettle();
      expect(surface().borderRadius, initial);
      expect(taps, 1);
    },
  );
}
