part of 'settings.dart';

class _Page extends StatelessWidget {
  const _Page({
    required this.frame,
    required this.busy,
    required this.submit,
    required this.save,
  });

  final SettingsFrame frame;
  final bool busy;
  final _Submit submit;
  final _Save save;

  @override
  Widget build(BuildContext context) {
    final root = frame.page == SettingsDestination.home;
    final title = switch (frame.page) {
      SettingsDestination.home => SettingsCopy.title,
      SettingsDestination.automation => AutomationCopy.preferences,
      SettingsDestination.model => SettingsCopy.model,
      SettingsDestination.appearance => SettingsCopy.appearance,
      SettingsDestination.membership => ProviderCopy.account,
    };
    final body = switch (frame.page) {
      SettingsDestination.home => _Home(frame, submit),
      SettingsDestination.automation => _Automation(frame, busy, submit),
      SettingsDestination.model => _Connection(
        key: ValueKey(frame.connection?.activeProvider),
        frame: frame,
        submit: submit,
        save: save,
      ),
      SettingsDestination.appearance => _Appearance(frame, submit),
      SettingsDestination.membership => _Membership(frame),
    };
    final models = frame.connection?.models;
    final options = frame.automation;
    final choosingEffort =
        frame.page == SettingsDestination.automation &&
        options?.editable == true &&
        options?.choosingEffort == true &&
        frame.provider != SettingsProvider.local;
    final padding = frame.palette.padding;
    return Stack(
      fit: StackFit.expand,
      children: [
        ExcludeFocus(
          excluding: models != null || choosingEffort,
          child: ExcludeSemantics(
            excluding: models != null || choosingEffort,
            child: Scaffold(
              appBar: root && frame.embedded
                  ? null
                  : AriesPageBar(
                      title: title,
                      onBack: () => submit(SettingsCommand.back),
                    ),
              body: SafeArea(
                top: false,
                child: Align(
                  alignment: Alignment.topCenter,
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 680),
                    child: frame.page == SettingsDestination.model
                        ? body
                        : SingleChildScrollView(
                            key: PageStorageKey(frame.page),
                            keyboardDismissBehavior:
                                ScrollViewKeyboardDismissBehavior.onDrag,
                            padding: EdgeInsets.all(padding),
                            child: SizedBox(
                              width: double.infinity,
                              child: body,
                            ),
                          ),
                  ),
                ),
              ),
            ),
          ),
        ),
        AnimatedSwitcher(
          duration: AriesMotion.time(context, AriesMotion.reveal),
          reverseDuration: AriesMotion.time(context, AriesMotion.effects),
          switchInCurve: AriesMotion.enter,
          switchOutCurve: Curves.easeIn,
          layoutBuilder: (current, old) => Stack(
            fit: StackFit.expand,
            children: [
              for (final page in old)
                IgnorePointer(child: ExcludeSemantics(child: page)),
              ?current,
            ],
          ),
          transitionBuilder: (child, animation) => FadeTransition(
            opacity: animation,
            child: SlideTransition(
              position: Tween(
                begin: const Offset(0, .04),
                end: Offset.zero,
              ).animate(animation),
              child: child,
            ),
          ),
          child: models == null
              ? const SizedBox.shrink()
              : Stack(
                  key: ValueKey(frame.connection?.testing),
                  fit: StackFit.expand,
                  children: [
                    ModalBarrier(
                      color: Theme.of(
                        context,
                      ).colorScheme.scrim.withValues(alpha: .4),
                      semanticsLabel: ControlCopy.dismissModels,
                      onDismiss: () => submit(SettingsCommand.dismissModels),
                    ),
                    _ModelPicker(frame.connection!, models, submit, save),
                  ],
                ),
        ),
        if (frame.page == SettingsDestination.automation)
          _EffortSheet(
            current: choosingEffort
                ? AutomationCopy.selected(options?.reasoning)
                : null,
            submit: submit,
          ),
        if (busy) const ModalBarrier(dismissible: false),
      ],
    );
  }
}

class _Home extends StatelessWidget {
  const _Home(this.frame, this.submit);
  final SettingsFrame frame;
  final _Submit submit;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final gap = frame.palette.gap;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: gap,
      children: [
        AriesSection(
          title: frame.providerName,
          icon: Icons.auto_awesome_rounded,
          featured: true,
          palette: frame.palette,
          children: [
            Text(
              frame.model,
              style: theme.textTheme.headlineSmall?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
            _Status(frame),
            RepaintBoundary(
              child: FilledButton.icon(
                key: const ValueKey('open-model-settings'),
                onPressed: () => submit(SettingsCommand.openModel),
                icon: const Icon(Icons.tune_rounded),
                label: const Text(SettingsCopy.model),
              ),
            ),
          ],
        ),
        _Group([
          _Row(
            Icons.palette_outlined,
            SettingsCopy.appearance,
            detail: SettingsCopy.appearanceHint,
            tap: () => submit(SettingsCommand.openAppearance),
          ),
          _Row(
            Icons.info_outline_rounded,
            SettingsCopy.about,
            detail: SettingsCopy.aboutHint,
            tap: () => submit(SettingsCommand.openAbout),
          ),
        ]),
        _Heading(SettingsCopy.phoneAutomation),
        _Group([
          _Row(
            Icons.tune_rounded,
            SettingsCopy.automation,
            detail: AutomationCopy.summary(
              frame.automation?.level,
              frame.automation?.autoStart,
            ),
            tap: () => submit(SettingsCommand.openAutomation),
          ),
          _Row(
            Icons.accessibility_new_rounded,
            SettingsCopy.permissions,
            detail: frame.accessibility,
            tap: () => submit(SettingsCommand.openPermissions),
          ),
        ]),
      ],
    );
  }
}

class _Membership extends StatelessWidget {
  const _Membership(this.frame);
  final SettingsFrame frame;

  @override
  Widget build(BuildContext context) => AriesSection(
    title: frame.account.isEmpty ? SettingsCopy.signedOut : frame.account,
    icon: Icons.account_circle_outlined,
    palette: frame.palette,
    featured: true,
    children: [
      _Group([
        _Row(
          Icons.memory_rounded,
          ProviderCopy.currentModel,
          detail: frame.model,
        ),
        _Row(Icons.hub_outlined, SettingsCopy.service, detail: frame.status),
      ]),
      const Text(SettingsCopy.membershipHint),
    ],
  );
}

class _Status extends StatelessWidget {
  const _Status(this.frame);
  final SettingsFrame frame;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final fill = frame.positive
        ? colors.secondaryContainer
        : colors.surfaceContainerHigh;
    final foreground = legible(
      frame.positive ? colors.onSecondaryContainer : colors.onSurfaceVariant,
      fill,
    );
    return Material(
      color: fill,
      borderRadius: BorderRadius.circular(Expressive.radius),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
        child: Row(
          spacing: 10,
          children: [
            if (frame.checking)
              const SizedBox.square(
                dimension: 20,
                child: CircularProgressIndicator(strokeWidth: 2),
              )
            else
              Icon(
                frame.positive
                    ? Icons.check_circle_rounded
                    : Icons.info_outline_rounded,
                size: 20,
                color: foreground,
              ),
            Expanded(
              child: Text(frame.status, style: TextStyle(color: foreground)),
            ),
          ],
        ),
      ),
    );
  }
}

class _Heading extends StatelessWidget {
  const _Heading(this.label);
  final String label;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Semantics(
      header: true,
      child: Padding(
        padding: const EdgeInsetsDirectional.only(start: 12, top: 8),
        child: Text(
          label,
          style: theme.textTheme.titleSmall?.copyWith(
            color: theme.colorScheme.primary,
            fontWeight: FontWeight.w700,
          ),
        ),
      ),
    );
  }
}

class _Row {
  const _Row(this.icon, this.title, {this.detail, this.tap, this.toggle});
  final IconData icon;
  final String title;
  final String? detail;
  final VoidCallback? tap;
  final bool? toggle;
}

class _Group extends StatelessWidget {
  const _Group(this.rows);
  final List<_Row> rows;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final fill = colors.surfaceContainer;
    return Column(
      spacing: Expressive.gap,
      children: [
        for (final (index, row) in rows.indexed)
          MergeSemantics(
            child: Semantics(
              toggled: row.toggle,
              enabled: row.toggle == null ? null : row.tap != null,
              child: GroupItem(
                index: index,
                count: rows.length,
                color: fill,
                onTap: row.tap,
                child: ConstrainedBox(
                  constraints: BoxConstraints(
                    minHeight: row.detail == null ? 56 : 72,
                  ),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 8,
                    ),
                    child: Row(
                      spacing: 12,
                      children: [
                        Icon(row.icon, color: legible(colors.primary, fill)),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(
                                row.title,
                                style: theme.textTheme.titleMedium,
                              ),
                              if (row.detail case final detail?)
                                Text(
                                  detail,
                                  style: theme.textTheme.bodyMedium?.copyWith(
                                    color: legible(
                                      colors.onSurfaceVariant,
                                      fill,
                                    ),
                                  ),
                                ),
                            ],
                          ),
                        ),
                        if (row.toggle case final value?)
                          ExcludeSemantics(
                            child: IgnorePointer(
                              child: Switch(
                                value: value,
                                onChanged: row.tap == null
                                    ? null
                                    : (_) => row.tap!(),
                              ),
                            ),
                          )
                        else if (row.tap != null)
                          Icon(
                            Icons.chevron_right_rounded,
                            color: colors.onSurfaceVariant,
                          ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}
