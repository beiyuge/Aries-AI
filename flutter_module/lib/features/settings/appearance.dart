part of 'settings.dart';

class _Appearance extends StatelessWidget {
  const _Appearance(this.frame, this.submit);

  final SettingsFrame frame;
  final _Submit submit;

  _Row toggle(
    IconData icon,
    String title,
    bool value,
    SettingsCommand command, {
    String? detail,
    bool enabled = true,
  }) => _Row(
    icon,
    title,
    detail: detail,
    toggle: value,
    tap: enabled ? () => submit(command, (!value).toString()) : null,
  );

  Widget choices(
    SettingsCommand command,
    String selected,
    Map<String, String> options,
  ) => Wrap(
    spacing: 8,
    children: [
      for (final entry in options.entries)
        ChoiceChip(
          selected: entry.key == selected,
          label: Text(entry.value),
          onSelected: (select) {
            if (select) submit(command, entry.key);
          },
        ),
    ],
  );

  @override
  Widget build(BuildContext context) {
    final value = frame.appearance;
    if (value == null) return const Center(child: CircularProgressIndicator());
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final preview = value.plainMessages
        ? colors.surfaceContainer
        : colors.primaryContainer;
    final foreground = value.plainMessages
        ? colors.onSurface
        : colors.onPrimaryContainer;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: frame.palette.gap,
      children: [
        AriesSection(
          title: SettingsCopy.theme,
          icon: Icons.palette_outlined,
          featured: true,
          palette: frame.palette,
          children: [
            choices(SettingsCommand.theme, value.theme, SettingsCopy.themes),
            _Group([
              toggle(
                Icons.dark_mode_outlined,
                SettingsCopy.amoled,
                value.amoled,
                SettingsCommand.amoled,
                detail: SettingsCopy.amoledHint,
                enabled: value.dark,
              ),
            ]),
            const _Heading(SettingsCopy.palette),
            Wrap(
              spacing: 8,
              children: [
                for (final swatch in value.swatches)
                  ChoiceChip(
                    selected: value.palette == swatch.id,
                    label: Row(
                      mainAxisSize: MainAxisSize.min,
                      spacing: 8,
                      children: [
                        if (swatch.colors.isEmpty)
                          const Icon(Icons.wallpaper_rounded, size: 20)
                        else
                          Row(
                            spacing: 2,
                            children: [
                              for (final color in swatch.colors)
                                CircleAvatar(
                                  radius: 5,
                                  backgroundColor: Color(color),
                                ),
                            ],
                          ),
                        Flexible(
                          child: Text(
                            SettingsCopy.palettes[swatch.id] ?? swatch.id,
                          ),
                        ),
                      ],
                    ),
                    onSelected: (select) {
                      if (select) submit(SettingsCommand.palette, swatch.id);
                    },
                  ),
              ],
            ),
          ],
        ),
        AriesSection(
          title: SettingsCopy.preview,
          icon: Icons.text_fields_rounded,
          palette: frame.palette,
          children: [
            AnimatedContainer(
              duration: Expressive.motion(context),
              padding: EdgeInsets.all(frame.palette.padding),
              decoration: BoxDecoration(
                color: preview,
                borderRadius: BorderRadius.circular(
                  value.plainMessages ? 4 : Expressive.radius,
                ),
              ),
              child: Text(
                SettingsCopy.previewMessage,
                style: theme.textTheme.bodyLarge?.copyWith(
                  color: legible(foreground, preview),
                ),
              ),
            ),
            const _Heading(SettingsCopy.fontSize),
            choices(
              SettingsCommand.fontScale,
              value.fontScale.toStringAsFixed(1),
              SettingsCopy.fontSizes,
            ),
            const _Heading(SettingsCopy.fontFamily),
            choices(
              SettingsCommand.fontFamily,
              value.fontFamily,
              SettingsCopy.fonts,
            ),
            const _Heading(SettingsCopy.messageStyle),
            choices(
              SettingsCommand.plainMessages,
              value.plainMessages.toString(),
              SettingsCopy.messageStyles,
            ),
            _Group([
              toggle(
                Icons.psychology_outlined,
                SettingsCopy.expandReasoning,
                value.expandThinking,
                SettingsCommand.expandThinking,
              ),
            ]),
          ],
        ),
        const _Heading(SettingsCopy.codeBlock),
        _Group([
          toggle(
            Icons.wrap_text_rounded,
            ControlCopy.wrapCode,
            value.codeWrap,
            SettingsCommand.codeWrap,
          ),
          toggle(
            Icons.format_list_numbered_rounded,
            ControlCopy.lineNumbers,
            value.codeNumbers,
            SettingsCommand.codeNumbers,
          ),
          toggle(
            Icons.unfold_less_rounded,
            SettingsCopy.autoCollapse,
            value.codeCollapse,
            SettingsCommand.codeCollapse,
          ),
        ]),
      ],
    );
  }
}
