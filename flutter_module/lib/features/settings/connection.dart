part of 'settings.dart';

enum _Edit { create, update, remove, addKey, editKey, removeKey, model }

class _Connection extends StatefulWidget {
  const _Connection({
    super.key,
    required this.frame,
    required this.submit,
    required this.save,
  });
  final SettingsFrame frame;
  final _Submit submit;
  final _Save save;

  @override
  State<_Connection> createState() => _ConnectionState();
}

class _ConnectionState extends State<_Connection> {
  _Edit? edit;
  ProviderKey? target;

  void open(_Edit? page, [ProviderKey? key]) {
    FocusScope.of(context).unfocus();
    setState(() {
      edit = page;
      target = key;
    });
  }

  @override
  Widget build(BuildContext context) {
    return MotionPages(
      index: edit == null ? 0 : edit!.index + 1,
      keep: const {0},
      child: SingleChildScrollView(
        key: PageStorageKey((widget.frame.connection?.activeProvider, edit)),
        keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
        padding: EdgeInsets.all(widget.frame.palette.padding),
        child: content(context),
      ),
    );
  }

  Widget content(BuildContext context) {
    final frame = widget.frame;
    final submit = widget.submit;
    final provider = frame.provider;
    final connection = frame.connection;
    if (connection == null) {
      return const Center(child: CircularProgressIndicator());
    }
    final service = connection.services
        .where((s) => s.id == connection.activeProvider)
        .firstOrNull;
    if (edit case final page?) {
      return _ProviderEditor(
        key: ValueKey(page),
        edit: page,
        service: service,
        target: target,
        frame: frame,
        submit: submit,
        save: widget.save,
        close: () => open(null),
      );
    }
    final choices = <(String, String)>[
      for (final s in connection.services) (s.id, s.name),
      if (connection.unlocked) ...[('local', '本地模型'), ('aries', 'Aries 托管')],
    ];
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final hasKey = connection.activeKey.isNotEmpty;
    final selected = connection.selectedModel ?? '';
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: frame.palette.gap,
      children: [
        AriesSection(
          title: '模型提供商',
          icon: Icons.hub_outlined,
          palette: frame.palette,
          featured: true,
          children: [
            Wrap(
              spacing: 8,
              runSpacing: 4,
              children: [
                for (final (id, name) in choices)
                  ChoiceChip(
                    key: ValueKey('provider-$id'),
                    label: Text(
                      name,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    selected: connection.activeProvider == id,
                    onSelected: connection.signingIn
                        ? null
                        : (value) {
                            if (value) submit(SettingsCommand.provider, id);
                          },
                  ),
                ActionChip(
                  avatar: const Icon(Icons.add_rounded),
                  label: const Text('添加提供商'),
                  onPressed: connection.signingIn
                      ? null
                      : () => open(_Edit.create),
                ),
              ],
            ),
            if (service != null)
              Row(
                children: [
                  Expanded(
                    child: Text(
                      service.endpoint.isEmpty
                          ? '原服务地址无效，请重新配置'
                          : service.endpoint,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                  ),
                  if (provider == SettingsProvider.custom) ...[
                    IconButton(
                      tooltip: '编辑提供商',
                      onPressed: () => open(_Edit.update),
                      icon: const Icon(Icons.edit_outlined),
                    ),
                    IconButton(
                      tooltip: '删除提供商',
                      onPressed: () => open(_Edit.remove),
                      icon: const Icon(Icons.delete_outline_rounded),
                    ),
                  ],
                ],
              ),
            _Status(frame),
            if (service != null) ...[
              Divider(color: colors.outlineVariant, height: 1),
              Text('API 密钥', style: theme.textTheme.titleMedium),
              if (connection.keys.isEmpty)
                const Text('密钥加密保存在本机，仅用于这个提供商。添加后会自动获取模型列表。')
              else ...[
                Column(
                  spacing: Expressive.gap,
                  children: [
                    for (final (index, key) in connection.keys.indexed)
                      _KeyRow(
                        index: index,
                        count: connection.keys.length,
                        item: key,
                        active: key.id == connection.activeKey,
                        select: () => submit(SettingsCommand.selectKey, key.id),
                        edit: () => open(_Edit.editKey, key),
                        remove: () => open(_Edit.removeKey, key),
                      ),
                  ],
                ),
                Text(
                  hasKey ? '聊天和自动化使用选中的密钥。' : '点按一把密钥来启用它。',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: colors.onSurfaceVariant,
                  ),
                ),
              ],
              Wrap(
                spacing: 8,
                children: [
                  FilledButton.tonalIcon(
                    onPressed: service.endpoint.isEmpty
                        ? null
                        : () => open(_Edit.addKey),
                    icon: const Icon(Icons.add_rounded),
                    label: const Text('添加密钥'),
                  ),
                  if (provider == SettingsProvider.official)
                    TextButton.icon(
                      onPressed: () => submit(SettingsCommand.keyPortal),
                      icon: const Icon(Icons.open_in_new_rounded),
                      label: const Text('获取智谱密钥'),
                    ),
                ],
              ),
            ],
          ],
        ),
        if (service != null) ...[
          AriesSection(
            title: '当前模型',
            icon: Icons.auto_awesome_rounded,
            palette: frame.palette,
            children: [
              Text(
                selected.isEmpty ? '未选择模型' : selected,
                style: theme.textTheme.titleLarge?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
              if (connection.loadingModels) ...[
                const LinearProgressIndicator(),
                const Text('正在获取当前密钥可见的模型…'),
              ] else if (connection.discoveryHint case final hint?)
                Text(hint, style: TextStyle(color: colors.onSurfaceVariant))
              else if (connection.enabledModels case final enabled?)
                Text('已启用 ${enabled.length} 个模型，可在聊天输入框上方切换')
              else if (connection.modelCount case final count?)
                Text('发现 $count 个模型'),
              if (service.endpoint.startsWith('http://'))
                Text(
                  '此服务使用 HTTP，密钥和消息可能被读取。',
                  style: TextStyle(color: colors.error),
                ),
              Wrap(
                spacing: 8,
                runSpacing: 4,
                children: [
                  FilledButton.icon(
                    onPressed: hasKey
                        ? () => submit(SettingsCommand.showModels)
                        : null,
                    icon: const Icon(Icons.manage_search_rounded),
                    label: Text(
                      connection.enabledModels == null ? '选择模型' : '管理启用模型',
                    ),
                  ),
                  IconButton.filledTonal(
                    tooltip: '刷新模型列表',
                    icon: const Icon(Icons.refresh_rounded),
                    onPressed: !hasKey || connection.loadingModels
                        ? null
                        : () => submit(SettingsCommand.refreshModels),
                  ),
                  TextButton(
                    onPressed: () => open(_Edit.model),
                    child: const Text('手动填写'),
                  ),
                ],
              ),
              OutlinedButton.icon(
                onPressed:
                    !hasKey ||
                        (selected.isEmpty &&
                            (connection.modelCount ?? 0) == 0) ||
                        connection.loadingModels ||
                        frame.checking ||
                        service.endpoint.isEmpty
                    ? null
                    : () => submit(SettingsCommand.verifyConnection),
                icon: const Icon(Icons.network_check_rounded),
                label: Text(frame.checking ? '正在测试…' : '测试连接'),
              ),
              if (connection.testModel case final target?)
                Semantics(
                  liveRegion: true,
                  child: Row(
                    children: [
                      Icon(
                        frame.checking
                            ? Icons.sync_rounded
                            : connection.testPassed == true
                            ? Icons.check_circle_rounded
                            : Icons.error_outline,
                        color: connection.testPassed == false
                            ? colors.error
                            : colors.primary,
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          '$target · ${frame.checking
                              ? "正在测试"
                              : connection.testPassed == true
                              ? "连接成功"
                              : "连接失败"}',
                        ),
                      ),
                    ],
                  ),
                ),
              Text(
                '测试连接会发送一次简短的模型请求，可能产生费用。',
                style: theme.textTheme.bodySmall,
              ),
            ],
          ),
        ],
        if (provider == SettingsProvider.local)
          AriesSection(
            title: frame.model,
            icon: Icons.memory_rounded,
            palette: frame.palette,
            children: [
              const Text('模型文件由系统下载管理器保存。请预留足够空间，建议连接 Wi-Fi。'),
              FilledButton.icon(
                onPressed: connection.canDownload
                    ? () => submit(SettingsCommand.download)
                    : null,
                icon: const Icon(Icons.download_rounded),
                label: Text(connection.downloadLabel ?? '下载模型'),
              ),
            ],
          ),
        if (provider == SettingsProvider.aries)
          AriesSection(
            title: frame.account.isEmpty ? '登录 Aries' : frame.account,
            icon: Icons.account_circle_outlined,
            palette: frame.palette,
            children: [
              if (connection.signingIn) ...[
                const LinearProgressIndicator(),
                const Text('请在浏览器中完成登录，结束后将自动返回。'),
              ] else if (frame.positive) ...[
                _Group([
                  _Row(
                    Icons.auto_awesome_rounded,
                    '选择模型',
                    detail: frame.model,
                    tap: () => submit(SettingsCommand.showModels),
                  ),
                ]),
                OutlinedButton.icon(
                  onPressed: () => submit(SettingsCommand.logout),
                  icon: const Icon(Icons.logout_rounded),
                  label: const Text('退出 Aries 账号'),
                ),
              ] else ...[
                const Text('使用 Aries 通行证授权后即可选择托管模型。'),
                FilledButton.icon(
                  onPressed: () => submit(SettingsCommand.login),
                  icon: const Icon(Icons.open_in_new_rounded),
                  label: const Text('使用 Aries SSO 登录'),
                ),
              ],
            ],
          ),
        if (connection.unlocked)
          _Group([
            _Row(
              Icons.badge_outlined,
              '账号与会员',
              detail: frame.account.isEmpty ? '查看账号与服务状态' : frame.account,
              tap: () => submit(SettingsCommand.openMembership),
            ),
          ]),
      ],
    );
  }
}
