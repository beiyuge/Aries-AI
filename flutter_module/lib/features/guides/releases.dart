import 'package:flutter/material.dart';

import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import 'guide_components.dart';
import 'guide_copy.dart';

class ReleasesPage extends StatelessWidget {
  const ReleasesPage(this.controls, {super.key});
  final GuideControls controls;

  @override
  Widget build(BuildContext context) {
    if (controls.frame.release case final entry?) {
      return GuideLayout(controls, sections: [ReleasePanel(controls, entry)]);
    }
    final history = controls.frame.history!;
    final items = history.items;
    final colors = Theme.of(context).colorScheme;
    return GuideLayout(
      controls,
      sections: [
        Material(
          color: colors.secondaryContainer,
          borderRadius: BorderRadius.circular(Expressive.radius),
          clipBehavior: Clip.antiAlias,
          child: SwitchListTile(
            title: Text(
              GuideCopy.filter,
              style: TextStyle(color: colors.onSecondaryContainer),
            ),
            value: history.includePrerelease,
            onChanged: controls.busy
                ? null
                : (value) => controls
                      .action(GuideCommand.prerelease, flag: value)
                      ?.call(),
          ),
        ),
        for (final (index, entry) in items.indexed)
          ReleasePanel(
            controls,
            entry,
            item: index,
            key: ValueKey(entry.version),
          ),
        if (history.loading)
          const LinearProgressIndicator()
        else if (history.error case final error?) ...[
          Semantics(
            liveRegion: true,
            child: Text(error, style: TextStyle(color: colors.error)),
          ),
          FilledButton.tonalIcon(
            onPressed: controls.action(GuideCommand.retry),
            icon: const Icon(Icons.refresh_rounded),
            label: const Text(GuideCopy.retry),
          ),
        ] else ...[
          if (items.isEmpty)
            Text(
              history.hasMore ? GuideCopy.noStable : GuideCopy.noReleases,
              textAlign: TextAlign.center,
            ),
          if (history.hasMore)
            OutlinedButton.icon(
              onPressed: controls.action(GuideCommand.more),
              icon: const Icon(Icons.expand_more_rounded),
              label: const Text(GuideCopy.more),
            )
          else if (items.isNotEmpty)
            const Text(GuideCopy.lastPage, textAlign: TextAlign.center),
        ],
      ],
    );
  }
}

/// The item index is supplied only on the list. Detail and update frames
/// already identify their release, so their actions have no index.
class ReleasePanel extends StatelessWidget {
  const ReleasePanel(this.controls, this.entry, {super.key, this.item});
  final GuideControls controls;
  final GuideRelease entry;
  final int? item;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final notes = entry.notes?.trim() ?? '';
    final title = entry.title.trim();
    return Material(
      color: colors.surfaceContainerLow,
      borderRadius: BorderRadius.circular(Expressive.large),
      child: Padding(
        padding: EdgeInsets.all(controls.palette.padding),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: controls.palette.gap,
          children: [
            Wrap(
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 10,
              runSpacing: 6,
              children: [
                Text(
                  entry.version,
                  style: theme.textTheme.titleLarge?.copyWith(
                    fontWeight: FontWeight.w700,
                    color: colors.primary,
                  ),
                ),
                if (entry.prerelease)
                  DecoratedBox(
                    decoration: BoxDecoration(
                      color: colors.tertiaryContainer,
                      borderRadius: BorderRadius.circular(Expressive.radius),
                    ),
                    child: Padding(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 10,
                        vertical: 4,
                      ),
                      child: Text(
                        GuideCopy.prerelease,
                        style: theme.textTheme.labelMedium?.copyWith(
                          color: colors.onTertiaryContainer,
                        ),
                      ),
                    ),
                  ),
                if (entry.date.isNotEmpty)
                  Text(
                    entry.date,
                    style: theme.textTheme.labelLarge?.copyWith(
                      color: colors.onSurfaceVariant,
                    ),
                  ),
              ],
            ),
            if (title.isNotEmpty && title != entry.version) GuideHeading(title),
            if (item == null)
              SelectableText(
                notes.isEmpty ? GuideCopy.emptyNotes : notes,
                style: theme.textTheme.bodyLarge?.copyWith(height: 1.55),
              )
            else
              GuideGroup([
                GuideRow(
                  Icons.notes_rounded,
                  GuideCopy.notes,
                  tap: controls.action(GuideCommand.notes, item: item),
                ),
              ]),
            _ReleaseActions(
              controls,
              entry,
              item,
              key: ValueKey((controls.frame.revision, entry.version, item)),
            ),
          ],
        ),
      ),
    );
  }
}

/// A changed list revision closes the picker so a visible mirror can never
/// silently become a different URL when new results arrive.
class _ReleaseActions extends StatefulWidget {
  const _ReleaseActions(this.controls, this.entry, this.item, {super.key});
  final GuideControls controls;
  final GuideRelease entry;
  final int? item;

  @override
  State<_ReleaseActions> createState() => _ReleaseActionsState();
}

class _ReleaseActionsState extends State<_ReleaseActions> {
  bool selecting = false;

  @override
  Widget build(BuildContext context) {
    final controls = widget.controls;
    final item = widget.item;
    final sources = widget.entry.sources;
    if (selecting) {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        spacing: controls.palette.gap,
        children: [
          const GuideHeading(GuideCopy.chooseSource),
          GuideGroup([
            for (final (index, source) in sources.indexed)
              GuideRow(
                Icons.download_rounded,
                source,
                tap: controls.action(
                  GuideCommand.download,
                  item: item,
                  source: index,
                ),
              ),
          ]),
          TextButton(
            onPressed: controls.busy
                ? null
                : () => setState(() => selecting = false),
            child: const Text(GuideCopy.cancel),
          ),
        ],
      );
    }
    return Wrap(
      spacing: 8,
      runSpacing: 8,
      children: [
        FilledButton.tonalIcon(
          icon: const Icon(Icons.download_rounded),
          label: const Text(GuideCopy.download),
          onPressed: sources.length > 1
              ? controls.busy
                    ? null
                    : () => setState(() => selecting = true)
              : controls.action(GuideCommand.download, item: item),
        ),
        TextButton.icon(
          onPressed: controls.action(GuideCommand.publication, item: item),
          icon: const Icon(Icons.open_in_new_rounded),
          label: const Text(GuideCopy.viewRelease),
        ),
      ],
    );
  }
}
