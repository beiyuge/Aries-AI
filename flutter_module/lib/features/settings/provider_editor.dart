part of 'settings.dart';

class _KeyRow extends StatelessWidget {
  const _KeyRow({
    required this.index,
    required this.count,
    required this.item,
    required this.active,
    required this.select,
    required this.edit,
    required this.remove,
  });
  final int index, count;
  final ProviderKey item;
  final bool active;
  final VoidCallback select, edit, remove;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final ink = active ? colors.onPrimaryContainer : colors.onSurface;
    return Semantics(
      selected: active,
      child: GroupItem(
        index: index,
        count: count,
        color: active ? colors.primaryContainer : colors.surfaceContainerHigh,
        onTap: active ? null : select,
        child: Padding(
          padding: const EdgeInsetsDirectional.only(start: 12, end: 4),
          child: Row(
            children: [
              Icon(
                active ? Icons.check_circle_rounded : Icons.circle_outlined,
                color: ink,
                size: 21,
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                  item.name,
                  style: Theme.of(
                    context,
                  ).textTheme.titleMedium?.copyWith(color: ink),
                ),
              ),
              IconButton(
                tooltip: ProviderCopy.editKeyNamed(item.name),
                onPressed: edit,
                color: ink,
                icon: const Icon(Icons.edit_outlined),
              ),
              IconButton(
                tooltip: ProviderCopy.removeKeyNamed(item.name),
                onPressed: remove,
                color: ink,
                icon: const Icon(Icons.delete_outline_rounded),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ProviderEditor extends StatefulWidget {
  const _ProviderEditor({
    super.key,
    required this.edit,
    required this.service,
    required this.target,
    required this.frame,
    required this.submit,
    required this.save,
    required this.close,
  });
  final _Edit edit;
  final ProviderOption? service;
  final ProviderKey? target;
  final SettingsFrame frame;
  final _Submit submit;
  final _Save save;
  final VoidCallback close;
  @override
  State<_ProviderEditor> createState() => _ProviderEditorState();
}

class _ProviderEditorState extends State<_ProviderEditor> {
  static const presets = {
    ProviderCopy.deepSeek: 'https://api.deepseek.com/v1',
    ProviderCopy.openAI: 'https://api.openai.com/v1',
    ProviderCopy.bailian: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    ProviderCopy.siliconFlow: 'https://api.siliconflow.cn/v1',
  };
  final form = GlobalKey<FormState>();
  bool get create => widget.edit == _Edit.create;
  bool get update => widget.edit == _Edit.update;
  bool get keyEditor =>
      widget.edit == _Edit.addKey || widget.edit == _Edit.editKey;
  bool get remove =>
      widget.edit == _Edit.remove || widget.edit == _Edit.removeKey;
  bool get locked => update && widget.service!.keyCount > 0;
  late final name = TextEditingController(
    text: update ? widget.service?.name : null,
  );
  late final endpoint = TextEditingController(
    text: update ? widget.service?.endpoint : null,
  );
  late final model = TextEditingController(
    text: widget.edit == _Edit.model
        ? widget.frame.connection?.selectedModel
        : null,
  );
  late final label = TextEditingController(
    text:
        widget.target?.name ??
        ProviderCopy.defaultKeyName(
          create ? 1 : (widget.service?.keyCount ?? 0) + 1,
        ),
  );
  final secret = TextEditingController();

  @override
  void dispose() {
    secret.dispose();
    for (final controller in [name, endpoint, model, label]) {
      controller.dispose();
    }
    super.dispose();
  }

  void applyPreset(String title) {
    // Don't let a previously pasted secret follow a template to another server.
    if (endpoint.text != presets[title]) secret.clear();
    setState(() {
      name.text = title;
      endpoint.text = presets[title]!;
    });
  }

  String? validateUrl(String? value) {
    final raw = value?.trim() ?? '';
    final uri = Uri.tryParse(raw);
    if (uri == null ||
        !const {'http', 'https'}.contains(uri.scheme) ||
        uri.host.isEmpty ||
        uri.userInfo.isNotEmpty ||
        uri.hasQuery ||
        uri.hasFragment ||
        raw.contains(RegExp(r'[@\s\\]')) ||
        raw.length > 2048) {
      return ProviderCopy.addressInvalid;
    }
    if (uri.scheme == 'http' &&
        !const {'127.0.0.1', 'localhost', '::1'}.contains(uri.host)) {
      return ProviderCopy.addressInsecure;
    }
    return null;
  }

  String? validateLabel(String? raw) {
    final text = raw?.trim() ?? '';
    if (text.isEmpty) return ProviderCopy.keyLabelRequired;
    if (text.length > 64) return ProviderCopy.keyLabelLength;
    if (!create &&
        widget.frame.connection!.keys.any(
          (k) =>
              k.id != widget.target?.id &&
              k.name.toLowerCase() == text.toLowerCase(),
        )) {
      return ProviderCopy.keyLabelInUse;
    }
    return null;
  }

  Future<void> persist() async {
    if (!remove && !form.currentState!.validate()) return;
    FocusScope.of(context).unfocus();
    final credential = secret.text.trim().isEmpty ? null : secret.text.trim();
    final accepted = await switch (widget.edit) {
      _Edit.create || _Edit.update => widget.save(
        (host, revision) => host.saveProvider(
          revision,
          update ? widget.service!.id : null,
          name.text.trim(),
          endpoint.text.trim(),
          create ? model.text.trim() : '',
          credential == null ? null : label.text.trim(),
          credential,
        ),
      ),
      _Edit.addKey || _Edit.editKey => widget.save(
        (host, revision) => host.saveKey(
          revision,
          widget.target?.id,
          label.text.trim(),
          credential,
        ),
      ),
      _Edit.remove => widget.submit(
        SettingsCommand.removeProvider,
        widget.service!.id,
      ),
      _Edit.removeKey => widget.submit(
        SettingsCommand.removeKey,
        widget.target!.id,
      ),
      _Edit.model => widget.submit(
        SettingsCommand.manualModel,
        model.text.trim(),
      ),
    };
    if (!accepted || !mounted) return;
    secret.clear();
    widget.close();
  }

  InputDecoration field(String title, [String? hint]) => InputDecoration(
    labelText: title,
    hintText: hint,
    border: const OutlineInputBorder(),
    errorMaxLines: 3,
  );

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final server = create || update
        ? endpoint.text.trim()
        : widget.service?.endpoint ?? '';
    final title = switch (widget.edit) {
      _Edit.create => ProviderCopy.addProvider,
      _Edit.update => ProviderCopy.editProvider,
      _Edit.remove => ProviderCopy.removeProvider,
      _Edit.addKey => ProviderCopy.addKey,
      _Edit.editKey => ProviderCopy.editKey,
      _Edit.removeKey => ProviderCopy.removeKey,
      _Edit.model => ProviderCopy.manualModel,
    };
    return Form(
      key: form,
      child: AriesSection(
        title: title,
        icon: remove
            ? Icons.delete_outline_rounded
            : keyEditor
            ? Icons.key_rounded
            : Icons.hub_outlined,
        palette: widget.frame.palette,
        featured: true,
        children: [
          if (remove)
            Text(
              widget.target == null
                  ? ProviderCopy.confirmProviderRemoval(
                      widget.service!.name,
                      widget.service!.keyCount,
                    )
                  : ProviderCopy.confirmKeyRemoval(
                      widget.service!.name,
                      widget.target!.name,
                    ),
            ),
          if (create) ...[
            const Text(ProviderCopy.presetHint),
            Wrap(
              spacing: 8,
              children: [
                for (final title in presets.keys)
                  ChoiceChip(
                    selected: endpoint.text == presets[title],
                    label: Text(title),
                    onSelected: (_) => applyPreset(title),
                  ),
              ],
            ),
          ],
          if (create || update) ...[
            TextFormField(
              key: const ValueKey('provider-name'),
              controller: name,
              autocorrect: false,
              textInputAction: TextInputAction.next,
              decoration: field(ProviderCopy.providerName),
              validator: (value) {
                final text = value?.trim() ?? '';
                if (text.isEmpty || text.length > 64) {
                  return ProviderCopy.nameLength;
                }
                if (widget.frame.connection!.services.any(
                  (s) =>
                      (!update || s.id != widget.service!.id) &&
                      s.name.toLowerCase() == text.toLowerCase(),
                )) {
                  return ProviderCopy.nameInUse;
                }
                return null;
              },
            ),
            TextFormField(
              key: const ValueKey('provider-url'),
              controller: endpoint,
              readOnly: locked,
              autocorrect: false,
              enableSuggestions: false,
              keyboardType: TextInputType.url,
              textInputAction: TextInputAction.next,
              decoration: field(ProviderCopy.address, ProviderCopy.addressHint),
              onChanged: (_) {
                if (secret.text.isNotEmpty) secret.clear();
                setState(() {});
              },
              validator: validateUrl,
            ),
            if (locked) const Text(ProviderCopy.addressLocked),
          ],
          if (keyEditor)
            Text(
              ProviderCopy.keyDestination(widget.frame.providerName, server),
            ),
          if (!remove && server.startsWith('http://'))
            Text(
              ProviderCopy.httpWarning,
              style: TextStyle(color: colors.error),
            ),
          if (keyEditor || create) ...[
            TextFormField(
              key: const ValueKey('key-label'),
              controller: label,
              textInputAction: TextInputAction.next,
              decoration: field(
                ProviderCopy.keyLabel,
                ProviderCopy.keyLabelHint,
              ),
              validator: (value) => create && secret.text.trim().isEmpty
                  ? null
                  : validateLabel(value),
            ),
            TextFormField(
              key: const ValueKey('api-key-input'),
              controller: secret,
              obscureText: true,
              autocorrect: false,
              enableSuggestions: false,
              enableIMEPersonalizedLearning: false,
              autofillHints: null,
              decoration: field(
                ProviderCopy.apiKey,
                create
                    ? ProviderCopy.keyOptional
                    : widget.target == null
                    ? ProviderCopy.keyHint
                    : ProviderCopy.keepKey,
              ),
              validator: (value) {
                final input = value?.trim() ?? '';
                if (input.isEmpty) {
                  return widget.edit == _Edit.addKey
                      ? ProviderCopy.keyRequired
                      : null;
                }
                if (input.length > 8192 || input.contains(RegExp(r'[\r\n]'))) {
                  return ProviderCopy.keyInvalid;
                }
                return null;
              },
            ),
            const Text(ProviderCopy.keyStorage),
          ],
          if (create || widget.edit == _Edit.model)
            TextFormField(
              key: const ValueKey('provider-model'),
              controller: model,
              autocorrect: false,
              enableSuggestions: false,
              decoration: field(
                ProviderCopy.modelId,
                create ? ProviderCopy.modelOptional : ProviderCopy.modelHint,
              ),
              validator: (value) {
                final text = value?.trim() ?? '';
                if (!create && text.isEmpty) return ProviderCopy.modelRequired;
                if (text.length > 256) return ProviderCopy.modelTooLong;
                return null;
              },
            ),
          Wrap(
            alignment: WrapAlignment.end,
            spacing: 8,
            children: [
              TextButton(
                onPressed: widget.close,
                child: const Text(ProviderCopy.cancel),
              ),
              FilledButton(
                style: remove
                    ? FilledButton.styleFrom(
                        backgroundColor: colors.error,
                        foregroundColor: colors.onError,
                      )
                    : null,
                onPressed: persist,
                child: Text(
                  remove
                      ? ProviderCopy.confirmDelete
                      : create || widget.edit == _Edit.addKey
                      ? ProviderCopy.saveAndEnable
                      : ProviderCopy.save,
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
