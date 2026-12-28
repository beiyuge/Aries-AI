import 'package:flutter/material.dart';

/// Material motion uses slower spatial changes and faster opacity changes.
/// Don't animate text metrics, keyboard insets, or a new streaming token.
abstract final class AriesMotion {
  static const spatial = Duration(milliseconds: 360);
  static const reveal = Duration(milliseconds: 300);
  static const exit = Duration(milliseconds: 210);
  static const effects = Duration(milliseconds: 160);
  static const move = Curves.easeInOutCubicEmphasized;
  static const enter = Cubic(.18, .86, .24, 1);

  static Duration time(BuildContext context, Duration value) =>
      MediaQuery.disableAnimationsOf(context) ? Duration.zero : value;
}

/// Slide and fade between destinations without replacing the incoming subtree
/// on every data update. A reversed transition reuses the same mounted page.
class MotionPages extends StatefulWidget {
  const MotionPages({
    super.key,
    required this.index,
    required this.child,
    this.keep = const {},
  });

  final int index;
  final Widget child;
  final Set<int> keep;
  @override
  State<MotionPages> createState() => _MotionPagesState();
}

class _MotionPagesState extends State<MotionPages>
    with SingleTickerProviderStateMixin {
  late final controller = AnimationController(
    vsync: this,
    duration: AriesMotion.spatial,
    value: 1,
  )..addStatusListener(_finish);
  final pages = <int, Widget>{};
  // Interruptions start at the exact painted position and opacity of
  // every visible page, including a rapid A → B → A or A → B → C.
  final origins = <int, ({double x, double alpha})>{};
  double direction = 1;
  bool reduced = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    reduced = MediaQuery.disableAnimationsOf(context);
    if (reduced && controller.isAnimating) controller.value = 1;
  }

  @override
  void didUpdateWidget(MotionPages old) {
    super.didUpdateWidget(old);
    if (old.index == widget.index) return;
    final visible = <int, ({double x, double alpha})>{
      if (!reduced)
        for (final i in {...origins.keys, old.index}) i: _pose(i, old.index),
    };
    direction = (widget.index - old.index).sign.toDouble();
    origins
      ..clear()
      ..addAll(visible);
    if (!reduced) {
      origins.putIfAbsent(widget.index, () => (x: 36 * direction, alpha: 0));
      controller.forward(from: 0);
    }
    _prune();
  }

  ({double x, double alpha}) _pose(int index, int active) {
    final start = origins[index];
    final current = index == active;
    if (start == null) return (x: 0, alpha: current ? 1 : 0);
    final t = controller.value;
    final target = current ? 0.0 : -36 * direction;
    final opacity = current
        ? const Interval(.06, .85, curve: Curves.easeOut).transform(t)
        : const Interval(0, .57, curve: Curves.easeIn).transform(t);
    return (
      x: start.x + (target - start.x) * AriesMotion.move.transform(t),
      alpha: start.alpha + ((current ? 1.0 : 0.0) - start.alpha) * opacity,
    );
  }

  void _prune() => pages.removeWhere(
    (index, _) =>
        index != widget.index &&
        !origins.containsKey(index) &&
        !widget.keep.contains(index),
  );

  void _finish(AnimationStatus status) {
    if (status == AnimationStatus.completed && origins.isNotEmpty && mounted) {
      setState(() {
        origins.clear();
        _prune();
      });
    }
  }

  @override
  void dispose() {
    controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    pages[widget.index] = widget.child;
    return ClipRect(
      child: Stack(
        fit: StackFit.expand,
        children: [
          for (final index in pages.keys.where((i) => i != widget.index))
            _page(index),
          _page(widget.index),
        ],
      ),
    );
  }

  Widget _page(int index) {
    final current = widget.index == index;
    final hidden = !current && !origins.containsKey(index);
    return Offstage(
      key: ValueKey(index),
      offstage: hidden,
      child: TickerMode(
        enabled: !hidden,
        child: IgnorePointer(
          ignoring: !current,
          child: ExcludeSemantics(
            excluding: !current,
            child: ExcludeFocus(
              excluding: !current,
              child: AnimatedBuilder(
                animation: hidden ? kAlwaysCompleteAnimation : controller,
                child: RepaintBoundary(child: pages[index]!),
                builder: (context, child) {
                  final pose = _pose(index, widget.index);
                  return Opacity(
                    opacity: pose.alpha,
                    child: Transform.translate(
                      offset: Offset(pose.x, 0),
                      child: child,
                    ),
                  );
                },
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Reveal from the tapped row, measuring the full content once. Keep the same
/// layout during a reversal, and release a collapsed subtree when it is idle.
class MotionReveal extends StatelessWidget {
  const MotionReveal({
    super.key,
    required this.show,
    required this.child,
    this.onEnd,
  });
  final VoidCallback? onEnd;
  final bool show;
  final Widget child;

  @override
  Widget build(BuildContext context) => TweenAnimationBuilder<double>(
    tween: Tween(end: show ? 1 : 0),
    onEnd: onEnd,
    duration: AriesMotion.time(
      context,
      show ? AriesMotion.reveal : AriesMotion.exit,
    ),
    curve: show ? AriesMotion.enter : Curves.easeInOutCubic,
    child: child,
    builder: (context, t, child) {
      if (t == 0) return const SizedBox.shrink();
      return ClipRect(
        child: Align(
          alignment: Alignment.topCenter,
          heightFactor: t,
          child: IgnorePointer(
            ignoring: !show,
            child: ExcludeSemantics(
              excluding: !show,
              child: Opacity(
                opacity: const Interval(.08, .9).transform(t),
                child: Transform.translate(
                  offset: Offset(0, -6 * (1 - t)),
                  child: child,
                ),
              ),
            ),
          ),
        ),
      );
    },
  );
}

/// A small morph for controls with a common anchor, e.g. an effort selector.
class MotionSwap extends StatelessWidget {
  const MotionSwap({super.key, required this.child});
  final Widget child;
  @override
  Widget build(BuildContext context) => AnimatedSize(
    alignment: Alignment.bottomCenter,
    duration: AriesMotion.time(context, AriesMotion.reveal),
    curve: AriesMotion.move,
    child: AnimatedSwitcher(
      duration: AriesMotion.time(context, AriesMotion.reveal),
      reverseDuration: AriesMotion.time(context, AriesMotion.effects),
      switchInCurve: AriesMotion.enter,
      switchOutCurve: Curves.easeInQuad,
      layoutBuilder: (current, outgoing) => Stack(
        alignment: Alignment.center,
        children: [
          for (final old in outgoing)
            IgnorePointer(child: ExcludeSemantics(child: old)),
          ?current,
        ],
      ),
      transitionBuilder: (child, animation) => FadeTransition(
        opacity: animation,
        child: ScaleTransition(
          scale: Tween(begin: .96, end: 1.0).animate(animation),
          child: child,
        ),
      ),
      child: child,
    ),
  );
}
