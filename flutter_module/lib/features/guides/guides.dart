import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/android_surface.dart';
import '../../core/task_api.g.dart';
import '../../design_system/motion.dart';
import 'about.dart';
import 'guide_components.dart';
import 'guide_copy.dart';
import 'licenses.dart';
import 'onboarding.dart';
import 'releases.dart';

class AriesGuides extends StatefulWidget {
  const AriesGuides({super.key, this.host});
  final GuideHost? host;

  @override
  State<AriesGuides> createState() => _AriesGuidesState();
}

class _AriesGuidesState extends AndroidSurface<AriesGuides, GuideFrame>
    implements GuideListener {
  late final host = widget.host ?? GuideHost();
  GuideCommand? pending;

  @override
  void listen(bool enabled) => GuideListener.setUp(enabled ? this : null);
  @override
  Future<GuideFrame> attach() => host.attach();
  @override
  Future<void> displayed(GuideFrame frame) => host.displayed(frame.revision);
  @override
  TaskPalette? get palette => frame?.palette;
  @override
  String get retryLabel => GuideCopy.reconnect;
  @override
  bool accepts(GuideFrame old, GuideFrame next) =>
      next.revision >= old.revision;

  Future<void> submit(GuideFrame origin, GuideAction action) async {
    if (pending != null || !active(origin)) return;
    setState(() => pending = action.command);
    try {
      HapticFeedback.selectionClick();
      await dispatch(
        origin,
        () => host.submit(origin.revision, action),
        rejected: GuideCopy.changed,
      );
    } finally {
      if (mounted) setState(() => pending = null);
    }
  }

  @override
  Widget content(GuideFrame frame) {
    final controls = GuideControls(
      frame,
      pending,
      (action) => submit(frame, action),
    );
    return MotionPages(
      key: ValueKey(frame.firstRun),
      index: frame.page.index,
      child: switch (frame.page) {
        GuidePage.welcome ||
        GuidePage.agreement ||
        GuidePage.terms ||
        GuidePage.permissions => OnboardingPage(controls),
        GuidePage.about || GuidePage.feedback => AboutPage(controls),
        GuidePage.history || GuidePage.release => ReleasesPage(controls),
        GuidePage.licenses => LicensesPage(controls),
      },
    );
  }
}
