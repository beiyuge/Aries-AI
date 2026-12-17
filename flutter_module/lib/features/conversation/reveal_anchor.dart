import 'package:flutter/rendering.dart';
import 'package:flutter/widgets.dart';

/// A reversed timeline normally grows upwards. Compensate for the changing
/// reveal height in the same layout pass, without jumping after each frame.
class TranscriptController extends ScrollController {
  @override
  ScrollPosition createScrollPosition(
    ScrollPhysics physics,
    ScrollContext context,
    ScrollPosition? oldPosition,
  ) => _Position(physics: physics, context: context, oldPosition: oldPosition);
}

class _Position extends ScrollPositionWithSingleContext {
  _Position({
    required super.physics,
    required super.context,
    super.oldPosition,
  });
  double growth = 0;

  @override
  bool applyContentDimensions(double minScrollExtent, double maxScrollExtent) {
    final delta = growth;
    growth = 0;
    if (delta != 0 && hasPixels && !isScrollingNotifier.value) {
      final adjusted = (pixels + delta).clamp(minScrollExtent, maxScrollExtent);
      if ((adjusted - pixels).abs() > .01) {
        correctPixels(adjusted);
        return false;
      }
    }
    return super.applyContentDimensions(minScrollExtent, maxScrollExtent);
  }
}

/// Attach only to a user-controlled reveal. Automatic live text growth
/// follows the bottom normally and never changes the reading position.
class RevealAnchor extends SingleChildRenderObjectWidget {
  const RevealAnchor({super.key, required super.child, required this.anchored});
  final bool anchored;
  _Position? _position(BuildContext context) {
    final position = Scrollable.maybeOf(context)?.position;
    return anchored && position is _Position ? position : null;
  }

  @override
  RenderObject createRenderObject(BuildContext context) =>
      _Extent(_position(context));
  @override
  void updateRenderObject(
    BuildContext context,
    covariant RenderProxyBox renderObject,
  ) {
    (renderObject as _Extent).position = _position(context);
  }
}

class _Extent extends RenderProxyBox {
  _Extent(this.position);
  _Position? position;
  @override
  void performLayout() {
    final before = hasSize ? size.height : null;
    super.performLayout();
    final target = position;
    if (before != null && target != null) target.growth += size.height - before;
  }
}
