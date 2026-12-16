import 'package:flutter/material.dart';
import '../../design_system/expressive.dart';
import '../../design_system/page.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';
import 'panel_copy.dart';
import 'effort_options.dart';

typedef SendPanelCommand =
    Future<void> Function(
      PanelFrame frame,
      PanelCommand command, [
      String value,
    ]);

class PanelView extends StatefulWidget {
  const PanelView({
    super.key,
    required this.frame,
    required this.pending,
    required this.submit,
  });
  final PanelFrame frame;
  final bool pending;
  final SendPanelCommand submit;

  @override
  State<PanelView> createState() => _PanelViewState();
}

class _PanelViewState extends State<PanelView> {
  PanelFrame get frame => widget.frame;
  TaskPalette get palette => frame.palette;
  ColorScheme get colors => Theme.of(context).colorScheme;
  TextTheme get text => Theme.of(context).textTheme;
  bool get editable => frame.editable && !widget.pending;
  DialogRoute<bool>? warning;

  @override
  void didUpdateWidget(PanelView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.frame.revision != frame.revision && warning != null) {
      final dialog = warning!;
      warning = null;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (dialog.isActive) dialog.navigator?.removeRoute(dialog);
      });
    }
  }

  Future<void> chooseLevel(String? level) async {
    if (!editable || level == null || level == frame.level) return;
    final origin = frame;
    if (level != 'FULL') {
      return widget.submit(origin, PanelCommand.level, level);
    }
    if (warning != null) return;
    final dialog = DialogRoute<bool>(
      context: context,
      builder: (context) => AlertDialog(
        scrollable: true,
        icon: Icon(Icons.warning_amber_rounded, color: colors.error),
        title: const Text(PanelCopy.warning),
        content: const Text(PanelCopy.warningBody),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text(PanelCopy.cancel),
          ),
          FilledButton(
            style: FilledButton.styleFrom(
              backgroundColor: colors.error,
              foregroundColor: legible(colors.onError, colors.error),
            ),
            onPressed: () => Navigator.pop(context, true),
            child: const Text(PanelCopy.enable),
          ),
        ],
      ),
    );
    warning = dialog;
    final confirmed = await Navigator.of(context).push(dialog);
    if (warning == dialog) warning = null;
    if (mounted && confirmed == true && origin == frame && editable) {
      await widget.submit(origin, PanelCommand.confirmFull);
    }
  }

  VoidCallback? action(PanelCommand command) {
    final origin = frame;
    return widget.pending ? null : () => widget.submit(origin, command);
  }

  Widget note(String value) => Text(
    value,
    style: text.bodyMedium?.copyWith(
      color: legible(colors.onSurfaceVariant, colors.surfaceContainerLow),
    ),
  );

  List<Widget> preferences() => [
    AriesSection(
      palette: palette,
      title: PanelCopy.automatic,
      icon: Icons.auto_awesome_rounded,
      featured: true,
      children: [
        note(PanelCopy.automaticNote),
        if (frame.summary.isNotEmpty)
          Text(frame.summary, style: text.bodySmall),
        OutlinedButton.icon(
          onPressed: action(PanelCommand.showConsole),
          icon: const Icon(Icons.tune_rounded),
          label: const Text(PanelCopy.console),
        ),
      ],
    ),
    if (frame.level == null)
      const Center(child: CircularProgressIndicator())
    else ...[
      if (!frame.editable) Text(PanelCopy.active, style: text.titleSmall),
      AriesSection(
        palette: palette,
        title: PanelCopy.reasoning,
        icon: Icons.psychology_outlined,
        children: [
          note(
            frame.local == true ? PanelCopy.localNote : PanelCopy.reasoningNote,
          ),
          if (frame.local != true)
            EffortOptions(
              value: frame.reasoning,
              choose: !editable || frame.local != false
                  ? null
                  : (key) => widget.submit(frame, PanelCommand.reasoning, key),
            ),
        ],
      ),
      AriesSection(
        palette: palette,
        title: PanelCopy.policy,
        icon: Icons.verified_user_outlined,
        children: [
          RadioGroup<String>(
            groupValue: frame.level,
            onChanged: chooseLevel,
            child: Column(
              spacing: Expressive.gap,
              children: [
                for (final (index, entry) in PanelCopy.levels.entries.indexed)
                  Material(
                    borderRadius: Expressive.join(
                      index,
                      PanelCopy.levels.length,
                    ),
                    color: entry.key == frame.level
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
                          color: entry.key == frame.level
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
                            entry.key == frame.level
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
            title: const Text(PanelCopy.countdown),
            subtitle: note(PanelCopy.countdownNote),
            value: frame.countdown == true,
            onChanged: editable
                ? (value) => widget.submit(
                    frame,
                    PanelCommand.countdown,
                    value.toString(),
                  )
                : null,
          ),
        ],
      ),
    ],
  ];

  List<Widget> console() {
    final log = frame.log?.trim() ?? '';
    return [
      if (frame.runId != null)
        FilledButton.icon(
          onPressed: action(PanelCommand.openTask),
          icon: const Icon(Icons.open_in_new_rounded),
          label: const Text(PanelCopy.viewTask),
        ),
      AriesSection(
        palette: palette,
        title: PanelCopy.automatic,
        icon: Icons.auto_awesome_rounded,
        featured: true,
        children: [note(PanelCopy.automaticNote)],
      ),
      AriesSection(
        palette: palette,
        title: PanelCopy.permissions,
        icon: Icons.admin_panel_settings_outlined,
        children: [
          Text(
            [frame.badge, frame.summary].where((s) => s.isNotEmpty).join(' · '),
            style: text.titleSmall,
          ),
          if (frame.accessibility case final value?) note(value),
          if (frame.shizuku case final value?) note(value),
          Wrap(
            spacing: palette.gap,
            runSpacing: palette.gap / 2,
            children: [
              OutlinedButton(
                onPressed: action(PanelCommand.accessibility),
                child: const Text(PanelCopy.accessibility),
              ),
              if (frame.permissionAction case final label?)
                FilledButton(
                  onPressed: action(PanelCommand.shizuku),
                  child: Text(label),
                ),
            ],
          ),
        ],
      ),
      AriesSection(
        palette: palette,
        title: PanelCopy.logs,
        icon: Icons.history_rounded,
        children: [
          if (log.isEmpty)
            note(PanelCopy.noLogs)
          else ...[
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                onPressed: action(PanelCommand.copyLog),
                icon: const Icon(Icons.copy_rounded),
                label: const Text(PanelCopy.copy),
              ),
            ),
            SelectableText(log, style: text.bodySmall),
          ],
        ],
      ),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final showConsole = frame.page == PanelPage.console;
    return Scaffold(
      appBar: AriesPageBar(
        title: showConsole ? PanelCopy.console : PanelCopy.preferences,
        onBack: action(PanelCommand.back),
        actions: [
          if (showConsole)
            IconButton.filledTonal(
              onPressed: action(PanelCommand.refresh),
              tooltip: PanelCopy.refresh,
              icon: const Icon(Icons.refresh_rounded),
            ),
        ],
      ),
      body: SafeArea(
        top: false,
        child: SingleChildScrollView(
          key: PageStorageKey(frame.page),
          padding: EdgeInsets.all(palette.padding),
          child: Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 680),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                spacing: palette.gap,
                children: showConsole ? console() : preferences(),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
