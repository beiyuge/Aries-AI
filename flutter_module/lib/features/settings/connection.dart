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
      if (connection.unlocked) ...[
        ('local', ProviderCopy.local),
        ('aries', ProviderCopy.hosted),
      ],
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
          title: ProviderCopy.providers,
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
                  label: const Text(ProviderCopy.addProvider),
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
                          ? ProviderCopy.addressMissing
                          : service.endpoint,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                  ),
                  if (provider == SettingsProvider.custom) ...[
                    IconButton(
                      tooltip: ProviderCopy.editProvider,
                      onPressed: () => open(_Edit.update),
                      icon: const Icon(Icons.edit_outlined),
                    ),
                    IconButton(
                      tooltip: ProviderCopy.removeProvider,
                      onPressed: () => open(_Edit.remove),
                      icon: const Icon(Icons.delete_outline_rounded),
                    ),
                  ],
                ],
              ),
            _Status(frame),
            if (service != null) ...[
              Divider(color: colors.outlineVariant, height: 1),
              Text(ProviderCopy.keys, style: theme.textTheme.titleMedium),
              if (connection.keys.isEmpty)
                const Text(ProviderCopy.emptyKeys)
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
                  hasKey ? ProviderCopy.activeKey : ProviderCopy.selectKey,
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
                    label: const Text(ProviderCopy.addKey),
                  ),
                  if (provider == SettingsProvider.official)
                    TextButton.icon(
                      onPressed: () => submit(SettingsCommand.keyPortal),
                      icon: const Icon(Icons.open_in_new_rounded),
                      label: const Text(ProviderCopy.getOfficialKey),
                    ),
                ],
              ),
            ],
          ],
        ),
        if (service != null) ...[
          AriesSection(
            title: ProviderCopy.currentModel,
            icon: Icons.auto_awesome_rounded,
            palette: frame.palette,
            children: [
              Text(
                selected.isEmpty ? ProviderCopy.noSelection : selected,
                style: theme.textTheme.titleLarge?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
              if (connection.loadingModels) ...[
                const LinearProgressIndicator(),
                const Text(ProviderCopy.loadingForKey),
              ] else if (connection.discoveryHint case final hint?)
                Text(hint, style: TextStyle(color: colors.onSurfaceVariant))
              else if (connection.enabledModels case final enabled?)
                Text(ProviderCopy.enabledModels(enabled.length))
              else if (connection.modelCount case final count?)
                Text(ProviderCopy.discoveredModels(count)),
              if (service.endpoint.startsWith('http://'))
                Text(
                  ProviderCopy.httpWarning,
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
                      connection.enabledModels == null
                          ? ProviderCopy.selectModel
                          : ProviderCopy.manageModels,
                    ),
                  ),
                  IconButton.filledTonal(
                    tooltip: ProviderCopy.refreshModels,
                    icon: const Icon(Icons.refresh_rounded),
                    onPressed: !hasKey || connection.loadingModels
                        ? null
                        : () => submit(SettingsCommand.refreshModels),
                  ),
                  TextButton(
                    onPressed: () => open(_Edit.model),
                    child: const Text(ProviderCopy.manualEntry),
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
                label: Text(
                  frame.checking
                      ? ProviderCopy.testing
                      : ProviderCopy.testConnection,
                ),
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
                          ProviderCopy.testResult(
                            target,
                            checking: frame.checking,
                            passed: connection.testPassed == true,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              Text(ProviderCopy.testCost, style: theme.textTheme.bodySmall),
            ],
          ),
        ],
        if (provider == SettingsProvider.local)
          AriesSection(
            title: frame.model,
            icon: Icons.memory_rounded,
            palette: frame.palette,
            children: [
              const Text(ProviderCopy.downloadHint),
              FilledButton.icon(
                onPressed: connection.canDownload
                    ? () => submit(SettingsCommand.download)
                    : null,
                icon: const Icon(Icons.download_rounded),
                label: Text(connection.downloadLabel ?? ProviderCopy.download),
              ),
            ],
          ),
        if (provider == SettingsProvider.aries)
          AriesSection(
            title: frame.account.isEmpty ? ProviderCopy.signIn : frame.account,
            icon: Icons.account_circle_outlined,
            palette: frame.palette,
            children: [
              if (connection.signingIn) ...[
                const LinearProgressIndicator(),
                const Text(ProviderCopy.finishSignIn),
              ] else if (frame.positive) ...[
                _Group([
                  _Row(
                    Icons.auto_awesome_rounded,
                    ProviderCopy.selectModel,
                    detail: frame.model,
                    tap: () => submit(SettingsCommand.showModels),
                  ),
                ]),
                OutlinedButton.icon(
                  onPressed: () => submit(SettingsCommand.logout),
                  icon: const Icon(Icons.logout_rounded),
                  label: const Text(ProviderCopy.signOut),
                ),
              ] else ...[
                const Text(ProviderCopy.hostedHint),
                FilledButton.icon(
                  onPressed: () => submit(SettingsCommand.login),
                  icon: const Icon(Icons.open_in_new_rounded),
                  label: const Text(ProviderCopy.sso),
                ),
              ],
            ],
          ),
        if (connection.unlocked)
          _Group([
            _Row(
              Icons.badge_outlined,
              ProviderCopy.account,
              detail: frame.account.isEmpty
                  ? ProviderCopy.accountHint
                  : frame.account,
              tap: () => submit(SettingsCommand.openMembership),
            ),
          ]),
      ],
    );
  }
}
