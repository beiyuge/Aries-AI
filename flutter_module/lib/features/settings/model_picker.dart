part of 'settings.dart';

class _ModelPicker extends StatefulWidget {
  const _ModelPicker(this.connection, this.models, this.submit);
  final SettingsConnection connection;
  final List<String> models;
  final _Submit submit;

  @override
  State<_ModelPicker> createState() => _ModelPickerState();
}

class _ModelPickerState extends State<_ModelPicker> {
  String query = '';

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final connection = widget.connection;
    final testing = connection.testing == true;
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
                  testing ? '选择要测试的模型' : '选择模型',
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
              if (testing && MediaQuery.viewInsetsOf(context).bottom == 0)
                const Text('只测试所选模型，保留当前聊天模型。'),
              if (widget.models.isNotEmpty)
                TextField(
                  onChanged: (text) =>
                      setState(() => query = text.trim().toLowerCase()),
                  decoration: InputDecoration(
                    hintText: '搜索 ${widget.models.length} 个模型',
                    filled: true,
                    prefixIcon: const Icon(Icons.search_rounded),
                    border: const OutlineInputBorder(
                      borderRadius: BorderRadius.all(Radius.circular(32)),
                      borderSide: BorderSide.none,
                    ),
                  ),
                ),
              if (connection.loadingModels)
                const LinearProgressIndicator(semanticsLabel: '正在获取模型')
              else if (items.isEmpty)
                Flexible(
                  child: SingleChildScrollView(
                    child: Text(
                      query.isNotEmpty
                          ? '没有匹配的模型'
                          : connection.discoveryHint ?? '暂时没有可用模型，请重试。',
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
                      final selected = model == connection.selectedModel;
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
                          onTap: () => widget.submit(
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
                                  selected
                                      ? Icons.check_circle_rounded
                                      : Icons.circle_outlined,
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
                    child: const Text('取消'),
                  ),
                  if (!connection.loadingModels)
                    FilledButton.tonal(
                      onPressed: () =>
                          widget.submit(SettingsCommand.refreshModels),
                      child: Text(widget.models.isEmpty ? '重试' : '刷新'),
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
