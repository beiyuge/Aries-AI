import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import 'guide_components.dart';
import 'guide_copy.dart';

class OnboardingPage extends StatelessWidget {
  const OnboardingPage(this.controls, {super.key});
  final GuideControls controls;

  @override
  Widget build(BuildContext context) => switch (controls.frame.page) {
    GuidePage.welcome => _Welcome(controls),
    GuidePage.agreement => _Consent(
      controls,
      key: ValueKey(controls.frame.revision),
    ),
    GuidePage.permissions => _Permissions(controls),
    GuidePage.terms => GuideLayout(
      controls,
      sections: [_PolicyText(controls.frame.terms!)],
    ),
    _ => throw StateError(controls.frame.page.name),
  };
}

class _Progress extends StatelessWidget {
  const _Progress(this.step);
  final int step;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Row(
      children: [
        Expanded(
          child: Row(
            spacing: 5,
            children: [
              for (var i = 0; i < 3; i++)
                Expanded(
                  child: AnimatedContainer(
                    duration: Expressive.motion(context),
                    height: 7,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(8),
                      color: i < step
                          ? colors.primary
                          : colors.surfaceContainerHighest,
                    ),
                  ),
                ),
            ],
          ),
        ),
        const SizedBox(width: 12),
        Text(GuideCopy.step(step), style: theme.textTheme.labelMedium),
      ],
    );
  }
}

class _Welcome extends StatelessWidget {
  const _Welcome(this.controls);
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return GuideLayout(
      controls,
      sections: [
        const _Progress(1),
        const GuideHeading(GuideCopy.introduction, large: true),
        Material(
          color: colors.primaryContainer,
          borderRadius: BorderRadius.circular(Expressive.large),
          child: Padding(
            padding: EdgeInsets.all(controls.palette.padding),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: controls.palette.gap,
              children: [
                const FeatureIcon(Icons.alarm_rounded),
                Text(
                  GuideCopy.example,
                  style: theme.textTheme.headlineSmall?.copyWith(
                    color: colors.onPrimaryContainer,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                Text(
                  GuideCopy.exampleDetail,
                  style: theme.textTheme.bodyLarge?.copyWith(
                    color: colors.onPrimaryContainer,
                  ),
                ),
              ],
            ),
          ),
        ),
        const GuideHeading(GuideCopy.welcome),
        const GuideGroup([
          GuideRow(
            Icons.chat_bubble_outline_rounded,
            GuideCopy.chat,
            detail: GuideCopy.chatDetail,
          ),
          GuideRow(
            Icons.touch_app_rounded,
            GuideCopy.automate,
            detail: GuideCopy.automateDetail,
          ),
          GuideRow(
            Icons.pause_circle_outline_rounded,
            GuideCopy.control,
            detail: GuideCopy.controlDetail,
          ),
        ]),
      ],
      footer: FilledButton.icon(
        onPressed: controls.action(GuideCommand.next),
        iconAlignment: IconAlignment.end,
        icon: const Icon(Icons.arrow_forward_rounded),
        label: const Text(GuideCopy.next),
      ),
    );
  }
}

class _Consent extends StatefulWidget {
  const _Consent(this.controls, {super.key});
  final GuideControls controls;

  @override
  State<_Consent> createState() => _ConsentState();
}

class _ConsentState extends State<_Consent> {
  // Deliberately scoped to this rendered page. A settings visit, leaving the
  // policy or a new revision must never grant consent.
  bool checked = false;

  @override
  Widget build(BuildContext context) {
    final controls = widget.controls;
    final firstRun = controls.frame.firstRun == true;
    return GuideLayout(
      controls,
      sections: [
        if (firstRun) const _Progress(2),
        const GuideHeading(GuideCopy.understand, large: true),
        const GuideGroup([
          GuideRow(
            Icons.ads_click_rounded,
            GuideCopy.boundaries,
            detail: GuideCopy.boundariesDetail,
          ),
          GuideRow(
            Icons.privacy_tip_outlined,
            GuideCopy.privacy,
            detail: GuideCopy.privacyDetail,
          ),
          GuideRow(
            Icons.fact_check_outlined,
            GuideCopy.accuracy,
            detail: GuideCopy.accuracyDetail,
          ),
        ]),
        OutlinedButton.icon(
          onPressed: controls.action(GuideCommand.terms),
          icon: const Icon(Icons.article_outlined),
          label: const Text(GuideCopy.readAll),
        ),
        if (firstRun)
          CheckboxListTile(
            controlAffinity: ListTileControlAffinity.leading,
            contentPadding: EdgeInsets.zero,
            title: const Text(GuideCopy.checkbox),
            value: checked,
            onChanged: controls.busy
                ? null
                : (value) => setState(() => checked = value == true),
          ),
      ],
      footer: firstRun
          ? FilledButton(
              onPressed: checked
                  ? controls.action(GuideCommand.accept, flag: true)
                  : null,
              child: const Text(GuideCopy.accept),
            )
          : FilledButton.tonal(
              onPressed: controls.action(GuideCommand.finish),
              child: const Text(GuideCopy.close),
            ),
    );
  }
}

class _PolicyText extends StatelessWidget {
  const _PolicyText(this.body);
  final String body;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme;
    final heading = RegExp(r'^[一二三四五六七八九十]+、');
    final lines = body.split('\n');
    return SelectableText.rich(
      TextSpan(
        style: style.bodyLarge?.copyWith(height: 1.65),
        children: [
          for (final (index, line) in lines.indexed)
            TextSpan(
              text: index == 0 ? line : '\n$line',
              style: heading.hasMatch(line.trimLeft())
                  ? style.titleMedium?.copyWith(
                      fontWeight: FontWeight.w700,
                      height: 2.2,
                    )
                  : null,
            ),
        ],
      ),
    );
  }
}

class _Permissions extends StatelessWidget {
  const _Permissions(this.controls);
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    final grants = controls.frame.permissions!;
    final ready = grants.accessibility && grants.overlay && grants.microphone;
    final firstRun = controls.frame.firstRun == true;
    GuideRow row(
      IconData icon,
      String title,
      String body,
      bool enabled,
      String action,
      GuideCommand command,
    ) => GuideRow(
      icon,
      title,
      detail: body,
      badge: enabled ? GuideCopy.ready : action,
      ready: enabled,
      tap: enabled ? null : controls.action(command),
    );
    return GuideLayout(
      controls,
      sections: [
        if (firstRun) const _Progress(3),
        const GuideHeading(
          GuideCopy.permissionHeading,
          large: true,
          body: GuideCopy.optional,
        ),
        GuideGroup([
          row(
            Icons.accessibility_new_rounded,
            GuideCopy.accessibility,
            GuideCopy.accessibilityDetail,
            grants.accessibility,
            GuideCopy.enable,
            GuideCommand.accessibility,
          ),
          row(
            Icons.picture_in_picture_alt_rounded,
            GuideCopy.overlay,
            GuideCopy.overlayDetail,
            grants.overlay,
            GuideCopy.settings,
            GuideCommand.overlay,
          ),
          row(
            Icons.mic_none_rounded,
            GuideCopy.microphone,
            GuideCopy.microphoneDetail,
            grants.microphone,
            GuideCopy.grant,
            GuideCommand.microphone,
          ),
          if (grants.shizuku case final granted?)
            row(
              Icons.layers_outlined,
              GuideCopy.shizukuName,
              GuideCopy.shizukuHint,
              granted,
              GuideCopy.grant,
              GuideCommand.shizuku,
            ),
        ]),
        if (!ready)
          Text(
            GuideCopy.shizuku,
            style: Theme.of(context).textTheme.bodyMedium,
          ),
      ],
      footer: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (!ready)
            FilledButton(
              onPressed: controls.action(GuideCommand.configure),
              child: Text(
                controls.pending == GuideCommand.configure
                    ? GuideCopy.configuring
                    : GuideCopy.configure,
              ),
            ),
          if (ready)
            FilledButton(
              onPressed: controls.action(GuideCommand.finish),
              child: Text(firstRun ? GuideCopy.start : GuideCopy.close),
            )
          else
            TextButton(
              onPressed: controls.action(GuideCommand.finish),
              child: Text(firstRun ? GuideCopy.later : GuideCopy.close),
            ),
        ],
      ),
    );
  }
}
