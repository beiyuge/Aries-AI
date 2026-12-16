part of 'settings.dart';

const _paletteNames = {
  'default': '霓虹渐变',
  'ocean': '晴空',
  'forest': '晨曦',
  'sunset': '薄雾',
  'rose': '玫瑰',
  'dynamic': '壁纸动态取色',
};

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
          title: '主题',
          icon: Icons.palette_outlined,
          featured: true,
          palette: frame.palette,
          children: [
            choices(SettingsCommand.theme, value.theme, const {
              'system': '跟随系统',
              'light': '浅色',
              'dark': '深色',
            }),
            _Group([
              toggle(
                Icons.dark_mode_outlined,
                '纯黑背景',
                value.amoled,
                SettingsCommand.amoled,
                detail: '仅在深色模式下生效',
                enabled: value.dark,
              ),
            ]),
            const _Heading('配色'),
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
                          child: Text(_paletteNames[swatch.id] ?? swatch.id),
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
          title: '阅读预览',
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
                '明早 10:00 的闹钟，只响一次。',
                style: theme.textTheme.bodyLarge?.copyWith(
                  color: legible(foreground, preview),
                ),
              ),
            ),
            const _Heading('字号'),
            choices(
              SettingsCommand.fontScale,
              value.fontScale.toStringAsFixed(1),
              const {'0.8': '80%', '1.0': '100%', '1.2': '120%', '1.4': '140%'},
            ),
            const _Heading('字体'),
            choices(SettingsCommand.fontFamily, value.fontFamily, const {
              'default': '默认',
              'sans_serif': '无衬线',
              'serif': '衬线',
              'monospace': '等宽',
            }),
            const _Heading('消息样式'),
            choices(
              SettingsCommand.plainMessages,
              value.plainMessages.toString(),
              const {'false': '气泡', 'true': '纯文本'},
            ),
            _Group([
              toggle(
                Icons.psychology_outlined,
                '默认展开思考过程',
                value.expandThinking,
                SettingsCommand.expandThinking,
              ),
            ]),
          ],
        ),
        const _Heading('代码块'),
        _Group([
          toggle(
            Icons.wrap_text_rounded,
            '自动换行',
            value.codeWrap,
            SettingsCommand.codeWrap,
          ),
          toggle(
            Icons.format_list_numbered_rounded,
            '显示行号',
            value.codeNumbers,
            SettingsCommand.codeNumbers,
          ),
          toggle(
            Icons.unfold_less_rounded,
            '自动折叠',
            value.codeCollapse,
            SettingsCommand.codeCollapse,
          ),
        ]),
      ],
    );
  }
}
