import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../design_system/expressive.dart';
import 'package:flutter/services.dart';
import '../../core/task_api.g.dart';
import 'home_actions.dart';
import 'home_copy.dart';

/// A hold keeps its pointer token across native amplitude and recognition frames.
/// Android can end the capture independently on permission loss or page exit.
class VoiceButton extends StatefulWidget {
  const VoiceButton({
    super.key,
    required this.phase,
    required this.amplitude,
    required this.send,
  });
  final VoicePhase phase;
  final double amplitude;
  final HomeSend send;

  @override
  State<VoiceButton> createState() => _VoiceButtonState();
}

class _VoiceButtonState extends State<VoiceButton> {
  static const height = 64.0;
  int? token;
  bool cancelling = false;
  bool get recording =>
      widget.phase == VoicePhase.recording ||
      widget.phase == VoicePhase.recognizing;

  @override
  void didUpdateWidget(VoiceButton oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.phase == VoicePhase.microphone &&
        oldWidget.phase != widget.phase) {
      token = null;
      cancelling = false;
    }
  }

  void start(LongPressStartDetails details) async {
    if (token != null || widget.phase != VoicePhase.microphone) return;
    final id = DateTime.now().microsecondsSinceEpoch;
    HapticFeedback.lightImpact();
    setState(() => token = id);
    final ok = await widget.send(HomeCommand.record, token: id);
    if (mounted && !ok && token == id) setState(() => token = null);
  }

  void move(LongPressMoveUpdateDetails details) {
    if (token == null) return;
    final lift = -details.offsetFromOrigin.dy;
    final cancel = lift > height * (cancelling ? .9 : 1.25);
    if (cancel != cancelling) {
      HapticFeedback.selectionClick();
      setState(() => cancelling = cancel);
    }
  }

  void end(bool interrupted) {
    final id = token;
    if (id == null) return;
    final command = cancelling || interrupted
        ? HomeCommand.cancel
        : HomeCommand.release;
    setState(() {
      token = null;
      cancelling = false;
    });
    widget.send(command, token: id);
    HapticFeedback.lightImpact();
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final waiting =
        widget.phase == VoicePhase.preparing ||
        widget.phase == VoicePhase.finalizing;
    final live = (recording || token != null) && !waiting;
    final hint = switch (widget.phase) {
      VoicePhase.preparing => HomeCopy.loading,
      VoicePhase.finalizing => HomeCopy.pending,
      _ when live => cancelling ? HomeCopy.abort : HomeCopy.release,
      _ => HomeCopy.hold,
    };
    final ink = live
        ? (cancelling ? colors.onError : colors.onPrimary)
        : colors.onSecondaryContainer;
    return Semantics(
      button: true,
      label: hint,
      liveRegion: live,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onLongPressStart: start,
        onLongPressMoveUpdate: move,
        onLongPressEnd: (_) => end(false),
        onLongPressCancel: () => end(true),
        child: AnimatedContainer(
          duration: Expressive.motion(context),
          key: const ValueKey('voice-capsule'),
          constraints: BoxConstraints(minHeight: live ? 76 : height),
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
          decoration: BoxDecoration(
            color: live
                ? (cancelling ? colors.error : colors.primary)
                : colors.secondaryContainer,
            borderRadius: BorderRadius.circular(height / 2),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (live)
                SizedBox(
                  width: double.infinity,
                  height: 24,
                  key: const ValueKey('voice-wave'),
                  child: CustomPaint(painter: _Waveform(widget.amplitude, ink)),
                ),
              if (waiting)
                const SizedBox.square(
                  dimension: 18,
                  child: CircularProgressIndicator(strokeWidth: 2),
                ),
              ExcludeSemantics(
                child: Text(
                  hint,
                  textAlign: TextAlign.center,
                  style: Theme.of(context).textTheme.labelLarge?.copyWith(
                    color: ink,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _Waveform extends CustomPainter {
  _Waveform(this.level, this.color);
  final double level;
  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final pen = Paint()
      ..color = color
      ..strokeWidth = 3
      ..strokeCap = StrokeCap.round;
    final mid = size.height / 2;
    for (double x = 4; x < size.width - 3; x += 6) {
      final envelope = math.sin(math.pi * x / size.width);
      final wave = .5 + .5 * math.sin(x * .37 + 4 * level);
      final h =
          1.5 + (mid - 4) * envelope * (.15 + .85 * level.clamp(0, 1)) * wave;
      canvas.drawLine(Offset(x, mid - h), Offset(x, mid + h), pen);
    }
  }

  @override
  bool shouldRepaint(_Waveform oldDelegate) =>
      oldDelegate.level != level || oldDelegate.color != color;
}
