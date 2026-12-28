part of 'settings.dart';

class _Automation extends StatefulWidget {
  const _Automation(this.frame, this.busy, this.submit);
  final SettingsFrame frame;
  final bool busy;
  final _Submit submit;

  @override
  State<_Automation> createState() => _AutomationState();
}

class _AutomationState extends State<_Automation> {
  ColorScheme get colors => Theme.of(context).colorScheme;
  TextTheme get text => Theme.of(context).textTheme;
  bool get editable =>
      !widget.busy && widget.frame.automation?.editable == true;
  DialogRoute<bool>? warning;

  void dismissWarning() {
    final dialog = warning;
    if (dialog == null) return;
    warning = null;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (dialog.isActive) dialog.navigator?.removeRoute(dialog);
    });
  }

  @override
  void didUpdateWidget(_Automation oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.frame.revision != widget.frame.revision) dismissWarning();
  }

  @override
  void dispose() {
    dismissWarning();
    super.dispose();
  }

  Future<void> chooseLevel(String? level) async {
    if (!editable || level == null || level == widget.frame.automation?.level) {
      return;
    }
    final smart = level == 'SMART';
    if (!smart && level != 'FULL') {
      await widget.submit(SettingsCommand.level, level);
      return;
    }
    if (warning != null) return;
    final origin = widget.frame.revision;
    final startup = widget.frame.automation?.autoStart != true
        ? AutomationCopy.manualStartWarning
        : smart
        ? AutomationCopy.smartStartWarning
        : AutomationCopy.fullStartWarning;
    final dialog = DialogRoute<bool>(
      context: context,
      builder: (context) {
        final colors = Theme.of(context).colorScheme;
        return AlertDialog(
          scrollable: true,
          icon: Icon(
            smart ? Icons.fact_check_outlined : Icons.warning_amber_rounded,
            color: smart ? colors.primary : colors.error,
          ),
          title: Text(
            smart ? AutomationCopy.smartTitle : AutomationCopy.warning,
          ),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Expressive.gap * 3,
            children: [
              Text(startup, style: Theme.of(context).textTheme.titleSmall),
              Text(
                smart ? AutomationCopy.smartBody : AutomationCopy.warningBody,
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text(AutomationCopy.cancel),
            ),
            FilledButton(
              style: smart
                  ? null
                  : FilledButton.styleFrom(
                      backgroundColor: colors.error,
                      foregroundColor: legible(colors.onError, colors.error),
                    ),
              onPressed: () => Navigator.pop(context, true),
              child: Text(
                smart ? AutomationCopy.smartEnable : AutomationCopy.enable,
              ),
            ),
          ],
        );
      },
    );
    warning = dialog;
    final confirmed = await Navigator.of(context).push(dialog);
    if (warning == dialog) warning = null;
    if (mounted &&
        confirmed == true &&
        origin == widget.frame.revision &&
        editable) {
      await widget.submit(
        smart ? SettingsCommand.confirmSmart : SettingsCommand.confirmFull,
      );
    }
  }

  Widget note(String value) => Text(
    value,
    style: text.bodyMedium?.copyWith(
      color: legible(colors.onSurfaceVariant, colors.surfaceContainerLow),
    ),
  );

  @override
  Widget build(BuildContext context) {
    final palette = widget.frame.palette;
    final options = widget.frame.automation;
    final local = widget.frame.provider == SettingsProvider.local;
    if (options == null) {
      return const Center(child: CircularProgressIndicator());
    }
    final (startTitle, startNote) = AutomationCopy.startOption(options.level);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: palette.gap,
      children: [
        AriesSection(
          palette: palette,
          title: AutomationCopy.automatic,
          icon: Icons.auto_awesome_rounded,
          featured: true,
          children: [note(AutomationCopy.automaticNote)],
        ),
        if (!options.editable)
          Text(AutomationCopy.active, style: text.titleSmall),
        AriesSection(
          palette: palette,
          title: AutomationCopy.reasoning,
          icon: Icons.psychology_outlined,
          children: [
            note(
              local ? AutomationCopy.localNote : AutomationCopy.reasoningNote,
            ),
            if (!local)
              FilledButton.tonal(
                key: const ValueKey('settings-effort'),
                onPressed: editable
                    ? () => widget.submit(SettingsCommand.reasoningMenu)
                    : null,
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Flexible(
                      child: Text(AutomationCopy.selected(options.reasoning)),
                    ),
                    AnimatedRotation(
                      turns: options.choosingEffort == true ? .5 : 0,
                      duration: AriesMotion.time(context, AriesMotion.effects),
                      child: const Icon(Icons.expand_less_rounded),
                    ),
                  ],
                ),
              ),
          ],
        ),
        if (!local)
          AriesSection(
            palette: palette,
            title: AutomationCopy.chatTools,
            icon: Icons.handyman_outlined,
            children: [
              note(AutomationCopy.chatToolsHint),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text(AutomationCopy.web),
                subtitle: note(AutomationCopy.webHint),
                value: options.webTools,
                onChanged: editable
                    ? (v) =>
                          widget.submit(SettingsCommand.webTools, v.toString())
                    : null,
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text(AutomationCopy.systemQueries),
                subtitle: note(
                  options.level == 'FULL'
                      ? AutomationCopy.systemQueriesHint
                      : AutomationCopy.systemQueriesDisabled,
                ),
                value: options.level == 'FULL' && options.shizukuTools,
                onChanged: editable && options.level == 'FULL'
                    ? (v) => widget.submit(
                        SettingsCommand.shizukuTools,
                        v.toString(),
                      )
                    : null,
              ),
            ],
          ),
        AriesSection(
          palette: palette,
          title: AutomationCopy.policy,
          icon: Icons.verified_user_outlined,
          children: [
            RadioGroup<String>(
              groupValue: options.level,
              onChanged: chooseLevel,
              child: Column(
                spacing: Expressive.gap,
                children: [
                  for (final (index, entry)
                      in AutomationCopy.levels.entries.indexed)
                    Material(
                      borderRadius: Expressive.join(
                        index,
                        AutomationCopy.levels.length,
                      ),
                      color: entry.key == options.level
                          ? colors.primaryContainer
                          : colors.surface,
                      clipBehavior: Clip.antiAlias,
                      animationDuration: Expressive.motion(context),
                      child: RadioListTile<String>(
                        key: ValueKey('level-${entry.key}'),
                        enabled: editable,
                        value: entry.key,
                        contentPadding: EdgeInsetsDirectional.only(
                          end: palette.gap,
                        ),
                        title: Text(
                          entry.value.$1,
                          style: text.titleSmall?.copyWith(
                            fontWeight: FontWeight.w700,
                            color: entry.key == options.level
                                ? colors.onPrimaryContainer
                                : colors.onSurface,
                          ),
                        ),
                        subtitle: Text(
                          entry.value.$2,
                          style: text.bodyMedium?.copyWith(
                            color: legible(
                              entry.key == 'FULL'
                                  ? colors.error
                                  : colors.onSurfaceVariant,
                              entry.key == options.level
                                  ? colors.primaryContainer
                                  : colors.surface,
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: Text(startTitle),
              subtitle: note(startNote),
              value: options.autoStart,
              onChanged: editable
                  ? (value) => widget.submit(
                      SettingsCommand.autoStart,
                      value.toString(),
                    )
                  : null,
            ),
          ],
        ),
      ],
    );
  }
}

/// The host owns back, stale frames and persistence. Keep the sheet outside
/// the settings scroll view so opening it cannot move the selected row.
class _EffortSheet extends StatelessWidget {
  const _EffortSheet({required this.current, required this.submit});
  final String? current;
  final _Submit submit;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    void dismiss() => submit(SettingsCommand.reasoningMenu);
    return AnimatedSwitcher(
      duration: AriesMotion.time(context, AriesMotion.reveal),
      reverseDuration: AriesMotion.time(context, AriesMotion.exit),
      switchInCurve: AriesMotion.enter,
      switchOutCurve: Curves.easeIn,
      transitionBuilder: (child, animation) => Stack(
        fit: StackFit.expand,
        children: [
          FadeTransition(
            opacity: animation,
            child: ModalBarrier(
              color: colors.scrim.withValues(alpha: .38),
              semanticsLabel: ControlCopy.dismissEffort,
              onDismiss: dismiss,
            ),
          ),
          SafeArea(
            bottom: false,
            child: Align(
              alignment: Alignment.bottomCenter,
              child: SlideTransition(
                position: Tween(
                  begin: const Offset(0, 1),
                  end: Offset.zero,
                ).animate(animation),
                child: child,
              ),
            ),
          ),
        ],
      ),
      layoutBuilder: (child, outgoing) => Stack(
        fit: StackFit.expand,
        children: [
          for (final old in outgoing)
            IgnorePointer(child: ExcludeSemantics(child: old)),
          ?child,
        ],
      ),
      child: current == null
          ? null
          : Material(
              key: const ValueKey('settings-effort-sheet'),
              color: colors.surfaceContainerHigh,
              borderRadius: const BorderRadius.vertical(
                top: Radius.circular(Expressive.large),
              ),
              clipBehavior: Clip.antiAlias,
              child: SafeArea(
                top: false,
                child: SizedBox(
                  width: 560,
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(20, 12, 8, 0),
                        child: Row(
                          children: [
                            Expanded(
                              child: Text(
                                AutomationCopy.reasoning,
                                style: Theme.of(context).textTheme.titleLarge,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                            CloseButton(onPressed: dismiss),
                          ],
                        ),
                      ),
                      Flexible(
                        child: EffortOptions(
                          sheet: true,
                          current: current!,
                          choose: (value) => value == current
                              ? dismiss()
                              : submit(SettingsCommand.reasoning, value),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
    );
  }
}
