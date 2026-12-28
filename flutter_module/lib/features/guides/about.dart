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
    if (controls.frame.page == GuidePage.feedbackDetail) {
      return _FeedbackDetail(controls);
    }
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
                RepaintBoundary(
                  child: FilledButton.icon(
                    key: const ValueKey('check-updates'),
                    // Navigating to a sibling row must not animate this button
                    // through its disabled state. The submission guard still runs.
                    onPressed: info.checking
                        ? null
                        : () => controls
                              .action(GuideCommand.checkUpdates)
                              ?.call(),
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
        GuideGroup([
          GuideRow(
            Icons.receipt_long_outlined,
            GuideCopy.logs,
            detail: GuideCopy.logsDetail,
            tap: controls.action(
              GuideCommand.previewFeedback,
              part: FeedbackPart.logs,
            ),
          ),
          GuideRow(
            Icons.checklist_rounded,
            GuideCopy.lastTask,
            detail: GuideCopy.lastTaskDetail,
            tap: controls.action(
              GuideCommand.previewFeedback,
              part: FeedbackPart.lastTask,
            ),
          ),
          GuideRow(
            Icons.phone_android_rounded,
            GuideCopy.device,
            detail: GuideCopy.deviceDetail,
            tap: controls.action(
              GuideCommand.previewFeedback,
              part: FeedbackPart.environment,
            ),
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

class _FeedbackDetail extends StatelessWidget {
  const _FeedbackDetail(this.controls);
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    final data = controls.frame.feedback!;
    final theme = Theme.of(context);
    final content = data.content;
    final title = switch (data.part) {
      FeedbackPart.logs => GuideCopy.logs,
      FeedbackPart.lastTask => GuideCopy.lastTask,
      FeedbackPart.environment => GuideCopy.device,
    };
    return GuideLayout(
      controls,
      key: ValueKey(data.part),
      title: title,
      sections: [
        if (data.failed) ...[
          const Text(GuideCopy.previewFailed),
          FilledButton.tonalIcon(
            onPressed: controls.action(GuideCommand.retry),
            icon: const Icon(Icons.refresh_rounded),
            label: const Text(GuideCopy.retry),
          ),
        ] else if (content == null) ...[
          const LinearProgressIndicator(),
          const Text(GuideCopy.readingPreview),
        ] else ...[
          Text(
            GuideCopy.previewNote,
            style: theme.textTheme.bodyMedium?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
          // Give the lazy list small selectable text blocks. Never parse log
          // text as markdown, links, images or executable actions.
          for (final block in _blocks(content))
            Material(
              color: theme.colorScheme.surfaceContainerLow,
              borderRadius: BorderRadius.circular(Expressive.radius),
              child: Padding(
                padding: EdgeInsets.all(controls.palette.padding),
                child: SelectionArea(
                  child: Text(
                    block,
                    style: theme.textTheme.bodySmall?.copyWith(
                      fontFamily: 'monospace',
                      height: 1.55,
                    ),
                  ),
                ),
              ),
            ),
        ],
      ],
    );
  }

  static Iterable<String> _blocks(String text) sync* {
    var start = 0;
    while (text.length - start > 2048) {
      var end = text.lastIndexOf('\n', start + 2047) + 1;
      if (end <= start) {
        end = start + 2048;
        if ((text.codeUnitAt(end - 1) & 0xfc00) == 0xd800) end--;
      }
      yield text.substring(start, end);
      start = end;
    }
    yield text.substring(start);
  }
}
