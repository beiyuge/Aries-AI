import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';
import 'guide_components.dart';
import 'guide_copy.dart';
import 'releases.dart';

class AboutPage extends StatelessWidget {
  const AboutPage(this.controls, {super.key});
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    if (controls.frame.page == GuidePage.feedback) return _Feedback(controls);
    final info = controls.frame.about!;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final gap = controls.palette.gap;
    return GuideLayout(
      controls,
      sections: [
        Material(
          color: colors.surfaceContainerLow,
          borderRadius: BorderRadius.circular(Expressive.large),
          child: Padding(
            padding: EdgeInsets.all(controls.palette.padding),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              spacing: gap,
              children: [
                const Center(
                  child: FeatureIcon(Icons.auto_awesome_rounded, size: 64),
                ),
                Text(
                  GuideCopy.product,
                  textAlign: TextAlign.center,
                  style: theme.textTheme.headlineMedium?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
                Column(
                  spacing: 4,
                  children: [
                    Text(
                      GuideCopy.version(info.version),
                      style: theme.textTheme.titleMedium,
                    ),
                    if (info.promptVersion.isNotEmpty)
                      Text(
                        GuideCopy.prompt(info.promptVersion),
                        style: theme.textTheme.bodyMedium?.copyWith(
                          color: colors.onSurfaceVariant,
                        ),
                      ),
                  ],
                ),
                FilledButton.icon(
                  onPressed: info.checking
                      ? null
                      : controls.action(GuideCommand.checkUpdates),
                  icon: info.checking
                      ? const SizedBox.square(
                          dimension: 20,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.system_update_rounded),
                  label: Text(
                    info.checking ? GuideCopy.checking : GuideCopy.check,
                  ),
                ),
                if (info.current)
                  Semantics(
                    liveRegion: true,
                    child: const Text(
                      GuideCopy.upToDate,
                      textAlign: TextAlign.center,
                    ),
                  ),
                if (info.error case final error?)
                  Semantics(
                    liveRegion: true,
                    child: Text(
                      error.isEmpty ? GuideCopy.checkFailed : error,
                      textAlign: TextAlign.center,
                      style: TextStyle(color: colors.error),
                    ),
                  ),
              ],
            ),
          ),
        ),
        if (info.update case final update?) ...[
          const GuideHeading(GuideCopy.newVersion),
          ReleasePanel(controls, update),
        ],
        GuideGroup([
          GuideRow(
            Icons.history_rounded,
            GuideCopy.history,
            tap: controls.action(GuideCommand.history),
          ),
        ]),
        const GuideHeading(GuideCopy.support),
        GuideGroup([
          GuideRow(
            Icons.feedback_outlined,
            GuideCopy.feedback,
            detail: GuideCopy.feedbackIntro,
            tap: controls.action(GuideCommand.feedback),
          ),
          GuideRow(
            Icons.email_outlined,
            GuideCopy.copyContact,
            tap: controls.action(GuideCommand.contact),
          ),
          GuideRow(
            Icons.public_rounded,
            GuideCopy.website,
            tap: controls.action(GuideCommand.website),
          ),
          GuideRow(
            Icons.code_rounded,
            GuideCopy.source,
            tap: controls.action(GuideCommand.repository),
          ),
        ]),
        const GuideHeading(GuideCopy.legal),
        GuideGroup([
          GuideRow(
            Icons.policy_outlined,
            GuideCopy.agreement,
            tap: controls.action(GuideCommand.agreement),
          ),
          GuideRow(
            Icons.article_outlined,
            GuideCopy.licenses,
            tap: controls.action(GuideCommand.licenses),
          ),
        ]),
        Column(
          children: [
            Wrap(
              alignment: WrapAlignment.center,
              children: [
                TextButton(
                  onPressed: controls.action(GuideCommand.developer),
                  child: const Text(GuideCopy.author),
                ),
                TextButton(
                  onPressed: controls.action(GuideCommand.alias),
                  child: const Text(GuideCopy.alias),
                ),
              ],
            ),
            Text(
              GuideCopy.copyright,
              textAlign: TextAlign.center,
              style: theme.textTheme.bodySmall?.copyWith(
                color: colors.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ],
    );
  }
}

/// Sharing is a separate destination. Opening this page never starts an export.
class _Feedback extends StatelessWidget {
  const _Feedback(this.controls);
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    final exporting = controls.pending == GuideCommand.exportFeedback;
    return GuideLayout(
      controls,
      sections: [
        const GuideHeading(GuideCopy.exportTitle, large: true),
        const GuideGroup([
          GuideRow(
            Icons.receipt_long_outlined,
            GuideCopy.logs,
            detail: GuideCopy.logsDetail,
          ),
          GuideRow(
            Icons.checklist_rounded,
            GuideCopy.lastTask,
            detail: GuideCopy.lastTaskDetail,
          ),
          GuideRow(
            Icons.phone_android_rounded,
            GuideCopy.device,
            detail: GuideCopy.deviceDetail,
          ),
        ]),
        AriesSection(
          title: GuideCopy.privacyNotice,
          icon: Icons.shield_outlined,
          palette: controls.palette,
          featured: true,
          children: const [Text(GuideCopy.redaction)],
        ),
        if (exporting) const LinearProgressIndicator(),
      ],
      footer: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          FilledButton.icon(
            onPressed: controls.action(GuideCommand.exportFeedback, flag: true),
            icon: const Icon(Icons.share_outlined),
            label: Text(exporting ? GuideCopy.exporting : GuideCopy.export),
          ),
          TextButton(
            onPressed: controls.action(GuideCommand.back),
            child: const Text(GuideCopy.cancel),
          ),
        ],
      ),
    );
  }
}
