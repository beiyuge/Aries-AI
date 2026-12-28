import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../../design_system/expressive.dart';
import 'guide_components.dart';
import 'guide_copy.dart';

class LicensesPage extends StatefulWidget {
  const LicensesPage(this.controls, {super.key});
  final GuideControls controls;

  @override
  State<LicensesPage> createState() => _LicensesPageState();
}

class _LicensesPageState extends State<LicensesPage> {
  late final packages = _readLicenses();

  /// Read the notices actually bundled into this APK. Do not reparse them on
  /// each rebuild or create one enormous SelectableText before it is opened.
  Future<Map<String, List<LicenseEntry>>> _readLicenses() async {
    final grouped = <String, List<LicenseEntry>>{};
    await for (final entry in LicenseRegistry.licenses) {
      for (final name in entry.packages) {
        (grouped[name] ??= []).add(entry);
      }
    }
    return grouped;
  }

  @override
  Widget build(BuildContext context) =>
      FutureBuilder<Map<String, List<LicenseEntry>>>(
        future: packages,
        builder: (context, result) {
          final packages = result.data?.entries.toList();
          packages?.sort((a, b) => a.key.compareTo(b.key));
          return GuideLayout(
            widget.controls,
            sections: [
              const GuideHeading(GuideCopy.platform),
              const GuideGroup([
                GuideRow(
                  Icons.auto_awesome_rounded,
                  GuideCopy.product,
                  detail: 'GNU AGPL v3',
                ),
                GuideRow(
                  Icons.android_rounded,
                  'AndroidX · Material Components · Kotlin · Koin',
                  detail: 'Apache-2.0',
                ),
                GuideRow(
                  Icons.cloud_outlined,
                  'OkHttp · Gson',
                  detail: 'Apache-2.0',
                ),
                GuideRow(
                  Icons.memory_rounded,
                  'sherpa-onnx · MNN',
                  detail: 'Apache-2.0',
                ),
                GuideRow(
                  Icons.data_object_rounded,
                  'serde · serde_json',
                  detail: 'MIT / Apache-2.0',
                ),
              ]),
              const GuideHeading(GuideCopy.flutter),
              if (result.hasError)
                const Text(GuideCopy.licensesFailed)
              else if (packages == null)
                const LinearProgressIndicator()
              else if (packages.isEmpty)
                const Text(GuideCopy.noLicenses)
              else
                for (final entry in packages) _Package(entry.key, entry.value),
            ],
          );
        },
      );
}

class _Package extends StatelessWidget {
  const _Package(this.name, this.entries);
  final String name;
  final List<LicenseEntry> entries;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    const shape = RoundedRectangleBorder(side: BorderSide.none);
    return Material(
      color: theme.colorScheme.surfaceContainer,
      borderRadius: BorderRadius.circular(Expressive.radius),
      clipBehavior: Clip.antiAlias,
      child: ExpansionTile(
        key: PageStorageKey(name),
        title: Text(name),
        shape: shape,
        collapsedShape: shape,
        childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
        children: [
          for (final entry in entries)
            Builder(
              builder: (context) => SelectableText(
                entry.paragraphs
                    .map((paragraph) => paragraph.text)
                    .join('\n\n'),
                style: theme.textTheme.bodySmall,
              ),
            ),
        ],
      ),
    );
  }
}
