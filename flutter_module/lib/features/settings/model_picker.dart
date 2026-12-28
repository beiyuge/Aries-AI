part of 'settings.dart';

class _ModelPicker extends StatefulWidget {
  const _ModelPicker(this.connection, this.models, this.submit, this.save);
  final _Save save;
  final SettingsConnection connection;
  final List<String> models;
  final _Submit submit;

  @override
  State<_ModelPicker> createState() => _ModelPickerState();
}

class _ModelPickerState extends State<_ModelPicker> {
  String query = '';
  late final enabled = {...?widget.connection.enabledModels};

  @override
  void didUpdateWidget(_ModelPicker oldWidget) {
    super.didUpdateWidget(oldWidget);
    // Keep unsaved choices across search and refresh. A removed row must
    // never be submitted as a hidden selection from an older directory.
    if (!widget.connection.loadingModels) {
      enabled.retainAll(widget.models.toSet());
    }
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final connection = widget.connection;
    final testing = connection.testing == true;
    final multiple = !testing && connection.enabledModels != null;
    final items = widget.models
        .where((id) => id.toLowerCase().contains(query))
        .toList();
    return SafeArea(
      child: Dialog(
        insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 20),
        child: Container(
          padding: const EdgeInsets.fromLTRB(16, 20, 16, 12),
          constraints: const BoxConstraints(maxWidth: 480, maxHeight: 620),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            spacing: 12,
            children: [
              if (MediaQuery.viewInsetsOf(context).bottom == 0)
                Text(
                  testing
                      ? ProviderCopy.selectTestModel
                      : multiple
                      ? ProviderCopy.enableModels
                      : ProviderCopy.selectModel,
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
              if (testing && MediaQuery.viewInsetsOf(context).bottom == 0)
                const Text(ProviderCopy.testHint),
              if (widget.models.isNotEmpty)
                TextField(
                  key: const ValueKey('model-search'),
                  autocorrect: false,
                  enableSuggestions: false,
                  onChanged: (text) =>
                      setState(() => query = text.trim().toLowerCase()),
                  decoration: InputDecoration(
                    hintText: ProviderCopy.searchModels(widget.models.length),
                    filled: true,
                    prefixIcon: const Icon(Icons.search_rounded),
                    border: const OutlineInputBorder(
                      borderRadius: BorderRadius.all(Radius.circular(32)),
                      borderSide: BorderSide.none,
                    ),
                  ),
                ),
              if (connection.loadingModels)
                const LinearProgressIndicator(
                  semanticsLabel: ProviderCopy.loadingModels,
                )
              else if (items.isEmpty)
                Flexible(
                  child: SingleChildScrollView(
                    child: Text(
                      query.isNotEmpty
                          ? ProviderCopy.noMatches
                          : connection.discoveryHint ?? ProviderCopy.noModels,
                    ),
                  ),
                )
              else
                Flexible(
                  child: ListView.separated(
                    key: ValueKey(query),
                    shrinkWrap: true,
                    itemCount: items.length,
                    separatorBuilder: (_, _) =>
                        const SizedBox(height: Expressive.gap),
                    itemBuilder: (context, index) {
                      final model = items[index];
                      final selected = multiple
                          ? enabled.contains(model)
                          : model == connection.selectedModel;
                      final foreground = selected
                          ? colors.onPrimaryContainer
                          : colors.onSurface;
                      return Semantics(
                        selected: selected,
                        child: GroupItem(
                          index: index,
                          count: items.length,
                          color: selected
                              ? colors.primaryContainer
                              : colors.surfaceContainerLow,
                          onTap: multiple
                              ? () => setState(() {
                                  if (!enabled.remove(model)) {
                                    enabled.add(model);
                                  }
                                })
                              : () => widget.submit(
                                  testing
                                      ? SettingsCommand.verifyConnection
                                      : SettingsCommand.selectModel,
                                  model,
                                ),
                          child: Padding(
                            padding: const EdgeInsets.all(12),
                            child: Row(
                              spacing: 12,
                              children: [
                                Icon(
                                  multiple
                                      ? (selected
                                            ? Icons.check_box_rounded
                                            : Icons
                                                  .check_box_outline_blank_rounded)
                                      : (selected
                                            ? Icons.check_circle_rounded
                                            : Icons.circle_outlined),
                                  color: foreground,
                                ),
                                Expanded(
                                  child: Text(
                                    model,
                                    style: TextStyle(color: foreground),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      );
                    },
                  ),
                ),
              Wrap(
                alignment: WrapAlignment.end,
                spacing: 8,
                children: [
                  TextButton(
                    onPressed: () =>
                        widget.submit(SettingsCommand.dismissModels),
                    child: const Text(ProviderCopy.cancel),
                  ),
                  if (!connection.loadingModels)
                    FilledButton.tonal(
                      onPressed: () =>
                          widget.submit(SettingsCommand.refreshModels),
                      child: Text(
                        widget.models.isEmpty
                            ? ProviderCopy.retry
                            : ProviderCopy.refresh,
                      ),
                    ),
                  if (multiple && widget.models.isNotEmpty)
                    FilledButton(
                      onPressed: connection.loadingModels
                          ? null
                          : () => widget.save(
                              (host, revision) => host.saveEnabledModels(
                                revision,
                                enabled.toList(),
                              ),
                            ),
                      child: Text(ProviderCopy.saveSelection(enabled.length)),
                    ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
