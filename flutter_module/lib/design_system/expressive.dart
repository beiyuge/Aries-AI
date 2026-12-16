import 'dart:math' as math;
import 'package:flutter/material.dart';

/// Shared corner sizes for connected lists and groups of related controls.
abstract final class Expressive {
  static const gap = 2.0;
  static const radius = 20.0;
  static const large = 28.0;
  static const duration = Duration(milliseconds: 190);

  static BorderRadius join(
    int index,
    int count, {
    bool pressed = false,
    bool horizontal = false,
  }) {
    final outer = Radius.circular(pressed ? 12 : radius);
    final inner = Radius.circular(pressed ? 8 : 4);
    final start = index == 0 ? outer : inner;
    final end = index == count - 1 ? outer : inner;
    return horizontal
        ? BorderRadius.horizontal(left: start, right: end)
        : BorderRadius.vertical(top: start, bottom: end);
  }

  static WidgetStateProperty<OutlinedBorder> connected(int index, int count) =>
      WidgetStateProperty.resolveWith(
        (states) => RoundedRectangleBorder(
          borderRadius: join(
            index,
            count,
            pressed: states.contains(WidgetState.pressed),
            horizontal: true,
          ),
        ),
      );

  static Duration motion(BuildContext context) =>
      MediaQuery.disableAnimationsOf(context) ? Duration.zero : duration;
}

/// One semantic button with a state layer. Holding a row changes its shape
/// without moving neighbouring items or shrinking their touch targets.
class GroupItem extends StatefulWidget {
  const GroupItem({
    super.key,
    required this.index,
    required this.count,
    required this.color,
    required this.child,
    this.onTap,
    this.onLongPress,
  });
  final int index, count;
  final Color color;
  final VoidCallback? onTap, onLongPress;
  final Widget child;

  @override
  State<GroupItem> createState() => _GroupItemState();
}

class _GroupItemState extends State<GroupItem> {
  bool pressed = false;
  @override
  Widget build(BuildContext context) => Material(
    color: widget.color,
    borderRadius: Expressive.join(widget.index, widget.count, pressed: pressed),
    clipBehavior: Clip.antiAlias,
    animationDuration: Expressive.motion(context),
    child: InkWell(
      onHighlightChanged: (value) {
        if (mounted) setState(() => pressed = value);
      },
      onTap: widget.onTap,
      onLongPress: widget.onLongPress,
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: 56),
        child: widget.child,
      ),
    ),
  );
}

/// The twelve-lobed cookie shape is used only for the leading feature icon.
class FeatureIcon extends StatelessWidget {
  const FeatureIcon(this.icon, {super.key, this.size = 52});
  final IconData icon;
  final double size;
  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return ExcludeSemantics(
      child: ClipPath(
        clipper: const _Cookie(),
        child: ColoredBox(
          color: colors.primary,
          child: SizedBox.square(
            dimension: size,
            child: Icon(icon, color: colors.onPrimary, size: size * .55),
          ),
        ),
      ),
    );
  }
}

class _Cookie extends CustomClipper<Path> {
  const _Cookie();

  @override
  Path getClip(Size size) {
    final c = size.center(Offset.zero);
    Offset point(int i) =>
        c +
        Offset.fromDirection(
          math.pi * (i / 12 - .5),
          size.shortestSide * (i.isEven ? .52 : .425),
        );
    final start = Offset.lerp(point(23), point(0), .5)!;
    final path = Path()..moveTo(start.dx, start.dy);
    for (var i = 0; i < 24; i++) {
      final peak = point(i);
      final end = Offset.lerp(peak, point(i + 1), .5)!;
      path.quadraticBezierTo(peak.dx, peak.dy, end.dx, end.dy);
    }
    return path..close();
  }

  @override
  bool shouldReclip(_Cookie oldClipper) => false;
}
