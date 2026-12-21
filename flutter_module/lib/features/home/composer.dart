import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import '../../design_system/motion.dart';
import '../../design_system/expressive.dart';
import 'package:flutter/services.dart';
import '../../core/task_api.g.dart';
import 'composer_toolbar.dart';
import 'model_menu.dart';
import 'attachments.dart';
import '../conversation/timeline.dart';
import 'home_actions.dart';
import 'home_copy.dart';
import 'voice.dart';
import 'welcome.dart';

class ComposerPage extends StatefulWidget {
  const ComposerPage({
    super.key,
    required this.frame,
    required this.send,
    required this.host,
    required this.live,
    required this.amplitude,
  });
  final HomeFrame frame;
  final HomeSend send;
  final HomeHost host;
  final ValueListenable<LiveReply?> live;
  final ValueListenable<double> amplitude;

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
    final origin = widget.frame;
    final version = model.version;
    if (command != HomeCommand.reasoning) focus.unfocus();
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
      if (!ok &&
          command == HomeCommand.reasoning &&
          mounted &&
          identical(widget.frame, origin)) {
        setState(() => options = editable);
      }
    } finally {
      if (mounted) setState(() => submitting = false);
    }
  }

  void toggleOptions() {
    HapticFeedback.selectionClick();
    setState(() => options = !options);
  }

  Widget input(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final recording =
        model.voice == VoicePhase.recording ||
        model.voice == VoicePhase.recognizing;
    final canSubmit = !submitting && !model.generating && !model.importing;
    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        if (keyboard)
          IconButton.filledTonal(
            style: IconButton.styleFrom(
              backgroundColor: model.picking
                  ? colors.secondaryContainer
                  : colors.surface,
              foregroundColor: model.picking
                  ? colors.onSecondaryContainer
                  : colors.primary,
            ),
            onPressed: canSubmit ? () => act(HomeCommand.attach) : null,
            icon: Icon(model.picking ? Icons.close : Icons.add_rounded),
            tooltip: model.picking ? HomeCopy.closePicker : HomeCopy.attach,
          ),
        SizedBox(width: p.gap / 2),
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
                    hintText: HomeCopy.input,
                    hintMaxLines: 1,
                    border: InputBorder.none,
                    isDense: true,
                    contentPadding: EdgeInsets.symmetric(vertical: p.gap),
                  ),
                )
              : ValueListenableBuilder<double>(
                  valueListenable: widget.amplitude,
                  builder: (_, level, _) => VoiceButton(
                    phase: model.voice,
                    amplitude: level,
                    send: widget.send,
                  ),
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
                style: IconButton.styleFrom(
                  backgroundColor: model.generating
                      ? colors.error
                      : colors.primary,
                  foregroundColor: model.generating
                      ? colors.onError
                      : colors.onPrimary,
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(ready ? 14 : 24),
                  ),
                ),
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
    return Padding(
      key: const ValueKey('composer-controls'),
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
            color: colors.surfaceContainerLow,
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(Expressive.large),
            ),
            elevation: 1,
            shadowColor: colors.shadow.withValues(alpha: .24),
            child: Padding(
              padding: EdgeInsets.symmetric(
                horizontal: p.gap * .8,
                vertical: p.gap * .45,
              ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  MotionSwap(
                    child: model.picking
                        ? AttachmentSources(
                            onPick: submitting ? null : (source) => act(source),
                          )
                        : ComposerToolbar(
                            model: model,
                            gap: p.gap,
                            options: options,
                            act: idle && !submitting && !model.generating
                                ? act
                                : null,
                            toggle: editable && !submitting
                                ? toggleOptions
                                : null,
                            choose: editable && !submitting
                                ? (key) =>
                                      act(HomeCommand.reasoning, value: key)
                                : null,
                          ),
                  ),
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
    );
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, box) => Column(
      mainAxisAlignment: MainAxisAlignment.end,
      children: [
        Expanded(
          child: Stack(
            fit: StackFit.expand,
            children: [
              ExcludeSemantics(
                excluding: model.modelMenu != null,
                child: model.empty
                    ? Welcome(
                        palette: p,
                        suggest: keyboard && !model.generating && !submitting
                            ? suggest
                            : null,
                      )
                    : widget.frame.transcript == null
                    ? const SizedBox.shrink()
                    : ChatTimeline(
                        key: ValueKey(widget.frame.activeId),
                        host: widget.host,
                        frame: widget.frame.transcript!,
                        live: widget.live,
                        conversationId: widget.frame.activeId,
                        palette: p,
                        save: (extension, bytes) => widget.host.saveFile(
                          widget.frame.revision,
                          extension,
                          bytes,
                        ),
                        active:
                            widget.frame.visible && widget.frame.alarm == null,
                        busy:
                            model.importing ||
                            model.generating ||
                            !idle ||
                            submitting,
                        send: widget.send,
                      ),
              ),
              ModelMenu(
                frame: model,
                inset: p.padding * .75,
                choose: (group, id) =>
                    act(HomeCommand.chooseModel, token: group, value: id),
                manage: () => act(HomeCommand.manageModels),
                dismiss: () => act(HomeCommand.model),
              ),
            ],
          ),
        ),
        ConstrainedBox(
          constraints: BoxConstraints(maxHeight: box.maxHeight),
          child: GestureDetector(
            onTap: model.modelMenu == null
                ? null
                : () => act(HomeCommand.model),
            behavior: HitTestBehavior.opaque,
            child: IgnorePointer(
              ignoring: model.modelMenu != null,
              child: RepaintBoundary(
                child: SingleChildScrollView(
                  reverse: true,
                  child: panel(context),
                ),
              ),
            ),
          ),
        ),
      ],
    ),
  );
}
