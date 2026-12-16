import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../../core/task_api.g.dart';
import '../automation/panel_copy.dart';
import 'attachments.dart';
import 'home.dart';
import 'home_copy.dart';
import 'voice.dart';
import 'welcome.dart';

class ComposerPage extends StatefulWidget {
  const ComposerPage({
    super.key,
    required this.frame,
    required this.send,
    required this.measureKey,
  });
  final HomeFrame frame;
  final HomeSend send;
  final GlobalKey measureKey;

  @override
  State<ComposerPage> createState() => _ComposerPageState();
}

class _ComposerPageState extends State<ComposerPage> {
  ComposerFrame get model => widget.frame.composer!;
  TaskPalette get p => widget.frame.palette;
  late final text = TextEditingController(text: model.draft);
  final focus = FocusNode();
  bool options = false;
  bool submitting = false;
  bool get keyboard => model.voice == VoicePhase.keyboard;
  bool get idle => keyboard || model.voice == VoicePhase.microphone;
  bool get editable =>
      model.editable && !model.local && model.reasoning != null && idle;

  @override
  void didUpdateWidget(ComposerPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    final previous = oldWidget.frame.composer!;
    if (previous.version != model.version ||
        oldWidget.frame.activeId != widget.frame.activeId) {
      text.value = TextEditingValue(
        text: model.draft,
        selection: TextSelection.collapsed(offset: model.draft.length),
      );
    }
    if (!editable ||
        model.picking ||
        !widget.frame.visible ||
        model.reasoning != previous.reasoning) {
      options = false;
    }
  }

  @override
  void dispose() {
    text.dispose();
    focus.dispose();
    super.dispose();
  }

  void edited(String value) {
    widget.send(HomeCommand.input, token: model.version, value: value);
  }

  void suggest(String prompt) {
    text.value = TextEditingValue(
      text: prompt,
      selection: TextSelection.collapsed(offset: prompt.length),
    );
    edited(prompt);
    HapticFeedback.selectionClick();
  }

  Future<void> act(HomeCommand command, {String? value, int? token}) async {
    if (submitting || !widget.frame.visible) return;
    final send = command == HomeCommand.send;
    final version = model.version;
    focus.unfocus();
    HapticFeedback.selectionClick();
    setState(() {
      options = false;
      submitting = true;
    });
    try {
      final ok = await widget.send(
        command,
        token: token ?? version,
        value: send ? text.text : value,
      );
      if (!ok && command == HomeCommand.reasoning && mounted) {
        setState(() => options = editable);
      }
    } finally {
      if (mounted) setState(() => submitting = false);
    }
  }

  Widget toolbar(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final effort =
        PanelCopy.efforts[model.reasoning] ?? PanelCopy.efforts['default']!;
    final active = idle && !submitting && !model.generating;
    final mode = model.agent ? HomeCopy.agent : HomeCopy.chat;
    final name = model.model.isEmpty ? HomeCopy.model : model.model;
    final chooseModel = Expanded(
      child: TextButton(
        onPressed: active ? () => act(HomeCommand.model) : null,
        style: TextButton.styleFrom(
          alignment: AlignmentDirectional.centerStart,
          padding: EdgeInsets.symmetric(horizontal: p.gap / 2),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Flexible(
              child: Text(name, overflow: TextOverflow.ellipsis, maxLines: 1),
            ),
            const Icon(Icons.expand_more_rounded, size: 18),
          ],
        ),
      ),
    );
    final chooseMode = Semantics(
      toggled: model.agent,
      label: HomeCopy.mode,
      child: TextButton(
        onPressed: active
            ? () => act(HomeCommand.agent, value: (!model.agent).toString())
            : null,
        style: TextButton.styleFrom(
          backgroundColor: model.agent ? colors.primaryContainer : null,
          foregroundColor: model.agent
              ? colors.onPrimaryContainer
              : colors.primary,
          padding: EdgeInsets.symmetric(horizontal: p.gap * .8),
          minimumSize: const Size(48, 36),
        ),
        child: Text(mode),
      ),
    );
    final chooseEffort = Tooltip(
      message: model.local ? PanelCopy.localNote : PanelCopy.reasoning,
      child: TextButton(
        onPressed: editable && !submitting
            ? () {
                focus.unfocus();
                setState(() => options = !options);
              }
            : null,
        style: TextButton.styleFrom(
          padding: EdgeInsets.symmetric(horizontal: p.gap * .7),
        ),
        child: Text(
          '${HomeCopy.effort} · $effort',
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
      ),
    );
    final newChat = IconButton(
      tooltip: HomeCopy.newChat,
      onPressed: active ? () => act(HomeCommand.newChat) : null,
      icon: const Icon(Icons.add_comment_outlined, size: 20),
    );
    return LayoutBuilder(
      builder: (context, bounds) {
        final labelSize =
            Theme.of(context).textTheme.labelLarge?.fontSize ?? 14;
        final scale =
            MediaQuery.textScalerOf(context).scale(labelSize) / labelSize;
        if (bounds.maxWidth >= 234 * scale + (model.empty ? 0 : 48)) {
          return Row(
            children: [
              chooseModel,
              chooseMode,
              chooseEffort,
              if (!model.empty) newChat,
            ],
          );
        }
        return Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(children: [chooseModel, if (!model.empty) newChat]),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                chooseMode,
                Flexible(child: chooseEffort),
              ],
            ),
          ],
        );
      },
    );
  }

  Widget efforts(BuildContext context) => Padding(
    padding: EdgeInsets.symmetric(horizontal: p.gap, vertical: p.gap / 2),
    child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          PanelCopy.reasoning,
          style: Theme.of(context).textTheme.titleSmall,
        ),
        Wrap(
          spacing: p.gap / 2,
          children: [
            for (final option in PanelCopy.efforts.entries)
              ChoiceChip(
                showCheckmark: false,
                label: Text(option.value),
                selected: model.reasoning == option.key,
                onSelected: submitting
                    ? null
                    : (_) => act(HomeCommand.reasoning, value: option.key),
              ),
          ],
        ),
        Text(
          PanelCopy.reasoningNote,
          style: Theme.of(context).textTheme.bodySmall,
        ),
      ],
    ),
  );

  Widget input(BuildContext context) {
    final recording =
        model.voice == VoicePhase.recording ||
        model.voice == VoicePhase.recognizing;
    final canSubmit = !submitting && !model.generating && !model.importing;
    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        if (keyboard)
          IconButton(
            onPressed: canSubmit ? () => act(HomeCommand.attach) : null,
            icon: Icon(
              model.picking ? Icons.close : Icons.add_circle_outline_rounded,
            ),
            tooltip: model.picking ? HomeCopy.closePicker : HomeCopy.attach,
          ),
        Expanded(
          child: keyboard
              ? TextField(
                  key: const ValueKey('draft'),
                  controller: text,
                  focusNode: focus,
                  minLines: 1,
                  maxLines: 5,
                  textInputAction: TextInputAction.newline,
                  keyboardType: TextInputType.multiline,
                  onChanged: edited,
                  onTap: () {
                    if (options) setState(() => options = false);
                    if (model.picking) widget.send(HomeCommand.attach);
                  },
                  decoration: InputDecoration(
                    hintText: model.agent ? HomeCopy.task : HomeCopy.input,
                    hintMaxLines: 1,
                    border: InputBorder.none,
                    isDense: true,
                    contentPadding: EdgeInsets.symmetric(vertical: p.gap),
                  ),
                )
              : VoiceButton(
                  phase: model.voice,
                  amplitude: model.amplitude,
                  send: widget.send,
                ),
        ),
        if (!recording &&
            model.voice != VoicePhase.finalizing &&
            !model.importing &&
            !model.generating)
          IconButton(
            onPressed: submitting
                ? null
                : () => act(
                    keyboard ? HomeCommand.microphone : HomeCommand.keyboard,
                  ),
            icon: Icon(
              keyboard ? Icons.mic_none_rounded : Icons.keyboard_alt_outlined,
            ),
            tooltip: keyboard ? HomeCopy.microphone : HomeCopy.keyboard,
          ),
        if (keyboard || model.generating)
          ValueListenableBuilder(
            valueListenable: text,
            builder: (context, value, child) {
              final ready =
                  canSubmit &&
                  (value.text.trim().isNotEmpty || model.files.isNotEmpty);
              return IconButton.filled(
                tooltip: model.generating ? HomeCopy.stop : HomeCopy.send,
                onPressed: model.generating
                    ? () => act(HomeCommand.stop)
                    : ready
                    ? () => act(HomeCommand.send)
                    : null,
                icon: Icon(
                  model.generating
                      ? Icons.stop_rounded
                      : Icons.arrow_upward_rounded,
                ),
              );
            },
          ),
      ],
    );
  }

  Widget panel(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return SizeChangedLayoutNotifier(
      child: Padding(
        key: widget.measureKey,
        padding: EdgeInsets.fromLTRB(
          p.padding * .75,
          p.gap * .5,
          p.padding * .75,
          p.gap * .75,
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Material(
              color: colors.surface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(p.radius * 1.35),
                side: BorderSide(color: colors.outlineVariant),
              ),
              elevation: 2,
              shadowColor: colors.shadow.withValues(alpha: .22),
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: p.gap * .6,
                  vertical: p.gap * .45,
                ),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (model.picking)
                      AttachmentSources(
                        onPick: submitting ? null : (source) => act(source),
                      )
                    else
                      toolbar(context),
                    if (model.files.isNotEmpty)
                      AttachmentStrip(
                        files: model.files,
                        gap: p.gap,
                        onAction:
                            !keyboard ||
                                model.generating ||
                                model.importing ||
                                submitting
                            ? null
                            : (command, token) => act(command, token: token),
                      ),
                    if (model.importing)
                      const LinearProgressIndicator(
                        semanticsLabel: HomeCopy.importing,
                      ),
                    if (options) efforts(context),
                    input(context),
                  ],
                ),
              ),
            ),
            SizedBox(height: p.gap / 2),
            Text(
              HomeCopy.generated,
              style: theme.textTheme.labelSmall?.copyWith(
                color: colors.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, box) => Column(
      mainAxisAlignment: MainAxisAlignment.end,
      children: [
        if (model.empty)
          Expanded(
            child: Welcome(
              palette: p,
              suggest: keyboard && !model.generating ? suggest : null,
            ),
          ),
        ConstrainedBox(
          constraints: BoxConstraints(maxHeight: box.maxHeight),
          child: SingleChildScrollView(reverse: true, child: panel(context)),
        ),
      ],
    ),
  );
}
