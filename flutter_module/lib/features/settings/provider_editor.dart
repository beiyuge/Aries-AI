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
                tooltip: '编辑密钥 ${item.name}',
                onPressed: edit,
                color: ink,
                icon: const Icon(Icons.edit_outlined),
              ),
              IconButton(
                tooltip: '删除密钥 ${item.name}',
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
    'DeepSeek': 'https://api.deepseek.com/v1',
    'OpenAI': 'https://api.openai.com/v1',
    '阿里云百炼': 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    '硅基流动': 'https://api.siliconflow.cn/v1',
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
        '密钥 ${create ? 1 : (widget.service?.keyCount ?? 0) + 1}',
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
      return '请输入 HTTP 或 HTTPS 服务地址，不含账号、密钥或查询参数';
    }
    if (uri.scheme == 'http' &&
        !const {'127.0.0.1', 'localhost', '::1'}.contains(uri.host)) {
      return '请使用 HTTPS，只有本机回环地址可以使用 HTTP';
    }
    return null;
  }

  String? validateLabel(String? raw) {
    final text = raw?.trim() ?? '';
    if (text.isEmpty) return '请填写密钥备注';
    if (text.length > 64) return '备注最多 64 个字符';
    if (!create &&
        widget.frame.connection!.keys.any(
          (k) =>
              k.id != widget.target?.id &&
              k.name.toLowerCase() == text.toLowerCase(),
        )) {
      return '此备注已使用';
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
      _Edit.create => '添加提供商',
      _Edit.update => '编辑提供商',
      _Edit.remove => '删除提供商',
      _Edit.addKey => '添加密钥',
      _Edit.editKey => '编辑密钥',
      _Edit.removeKey => '删除密钥',
      _Edit.model => '手动填写模型',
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
                  ? '将从本机删除“${widget.service!.name}”和它的 ${widget.service!.keyCount} 把密钥。删除后切回智谱官方。'
                  : '将从“${widget.service!.name}”移除“${widget.target!.name}”。这不会撤销服务商处的密钥。',
            ),
          if (create) ...[
            const Text('选择模板或填写任意兼容 OpenAI Chat Completions 的服务地址。'),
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
              decoration: field('提供商名称'),
              validator: (value) {
                final text = value?.trim() ?? '';
                if (text.isEmpty || text.length > 64) {
                  return '请输入 1 至 64 个字符的名称';
                }
                if (widget.frame.connection!.services.any(
                  (s) =>
                      (!update || s.id != widget.service!.id) &&
                      s.name.toLowerCase() == text.toLowerCase(),
                )) {
                  return '提供商名称已使用';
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
              decoration: field('服务地址', 'https://example.com/v1'),
              onChanged: (_) {
                if (secret.text.isNotEmpty) secret.clear();
                setState(() {});
              },
              validator: validateUrl,
            ),
            if (locked) const Text('已绑定密钥，服务地址已锁定。更换地址请添加新提供商，或先移除该服务的所有密钥。'),
          ],
          if (keyEditor) Text('${widget.frame.providerName}\n$server'),
          if (!remove && server.startsWith('http://'))
            Text(
              '此服务使用 HTTP，密钥和消息可能被读取。',
              style: TextStyle(color: colors.error),
            ),
          if (keyEditor || create) ...[
            TextFormField(
              key: const ValueKey('key-label'),
              controller: label,
              textInputAction: TextInputAction.next,
              decoration: field('密钥备注', '例如工作账号'),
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
                'API Key',
                create
                    ? '可稍后添加'
                    : widget.target == null
                    ? '输入或粘贴密钥'
                    : '留空保留原密钥',
              ),
              validator: (value) {
                final input = value?.trim() ?? '';
                if (input.isEmpty) {
                  return widget.edit == _Edit.addKey ? '请输入 API Key' : null;
                }
                if (input.length > 8192 || input.contains(RegExp(r'[\r\n]'))) {
                  return '请检查密钥格式';
                }
                return null;
              },
            ),
            const Text('密钥加密保存在设备上。保存后会自动获取模型列表，你可以搜索并勾选要启用的模型。'),
          ],
          if (create || widget.edit == _Edit.model)
            TextFormField(
              key: const ValueKey('provider-model'),
              controller: model,
              autocorrect: false,
              enableSuggestions: false,
              decoration: field(
                '模型 ID',
                create ? '可留空，保存后搜索并启用模型' : '填写服务商提供的模型 ID',
              ),
              validator: (value) {
                final text = value?.trim() ?? '';
                if (!create && text.isEmpty) return '请输入模型 ID';
                if (text.length > 256) return '模型 ID 过长';
                return null;
              },
            ),
          Wrap(
            alignment: WrapAlignment.end,
            spacing: 8,
            children: [
              TextButton(onPressed: widget.close, child: const Text('取消')),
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
                      ? '确认删除'
                      : create || widget.edit == _Edit.addKey
                      ? '保存并启用'
                      : '保存',
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
