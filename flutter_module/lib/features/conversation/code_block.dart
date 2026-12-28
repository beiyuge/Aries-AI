import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:re_highlight/languages/all.dart';
import 'package:re_highlight/re_highlight.dart';
import 'package:re_highlight/styles/github.dart';
import 'package:re_highlight/styles/github-dark.dart';
import '../../core/task_api.g.dart';
import '../../design_system/control_copy.dart';
import '../../design_system/expressive.dart';
import 'chat_actions.dart';
import 'conversation_copy.dart';
import 'media.dart';
import 'rich_message.dart';

final _lexer = Highlight()..registerLanguages(builtinAllLanguages);

String codeExtension(String language) => switch (language.toLowerCase()) {
  'javascript' || 'js' => 'js',
  'typescript' || 'ts' => 'ts',
  'python' || 'py' => 'py',
  'kotlin' || 'kt' => 'kt',
  'ruby' || 'rb' => 'rb',
  'rust' || 'rs' => 'rs',
  'cpp' || 'c++' => 'cpp',
  'csharp' || 'cs' => 'cs',
  'bash' || 'sh' || 'shell' => 'sh',
  'yaml' || 'yml' => 'yaml',
  'markdown' || 'md' => 'md',
  'html' ||
  'svg' ||
  'xml' ||
  'java' ||
  'dart' ||
  'c' ||
  'go' ||
  'swift' ||
  'php' ||
  'sql' ||
  'json' ||
  'css' => language.toLowerCase(),
  _ => 'txt',
};

enum _CodeOption { wrap, lines, save, diagram }

class CodeBlock extends StatefulWidget {
  const CodeBlock({
    super.key,
    required this.source,
    required this.language,
    required this.options,
    required this.streaming,
    required this.save,
    this.open,
  });
  final String source, language;
  final TranscriptFrame options;
  final bool streaming;
  final SaveFile save;
  final OpenLink? open;
  @override
  State<CodeBlock> createState() => _CodeBlockState();
}

class _CodeBlockState extends State<CodeBlock> {
  late bool wrap = widget.options.wrapCode;
  late bool numbers = widget.options.lineNumbers;
  late bool expanded = !widget.options.collapseCode;
  late bool preview = language == 'mermaid';
  String get language => widget.language.toLowerCase();
  bool get canPreview =>
      !widget.streaming && {'html', 'svg', 'mermaid'}.contains(language);

  @override
  void didUpdateWidget(CodeBlock old) {
    super.didUpdateWidget(old);
    if (old.options.wrapCode != widget.options.wrapCode) {
      wrap = widget.options.wrapCode;
    }
    if (old.options.lineNumbers != widget.options.lineNumbers) {
      numbers = widget.options.lineNumbers;
    }
    if (old.options.collapseCode != widget.options.collapseCode) {
      expanded = !widget.options.collapseCode;
    }
    if (old.language != widget.language) preview = language == 'mermaid';
  }

  Future<void> choose(_CodeOption value) async {
    switch (value) {
      case _CodeOption.wrap:
        setState(() => wrap = !wrap);
      case _CodeOption.lines:
        setState(() => numbers = !numbers);
      case _CodeOption.save:
        final bytes = Uint8List.fromList(utf8.encode(widget.source));
        await exportFile(context, widget.save, codeExtension(language), bytes);
      case _CodeOption.diagram:
        await saveDiagram(context, widget.source, widget.save);
    }
  }

  Widget _preview() {
    if (language == 'html') {
      return RichMessage(
        source: widget.source,
        options: widget.options,
        htmlOnly: true,
        save: widget.save,
        open: widget.open,
      );
    }
    return Diagram(source: widget.source, svg: language == 'svg');
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final showPreview = preview && canPreview;
    final parts = widget.source.split('\n');
    final collapsed = parts.length > 12 && !expanded;
    final body = collapsed ? parts.take(12).join('\n') : widget.source;
    return Material(
      color: colors.surfaceContainerLow,
      clipBehavior: Clip.antiAlias,
      borderRadius: BorderRadius.circular(Expressive.radius),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          ColoredBox(
            color: colors.surfaceContainerHigh,
            child: Padding(
              padding: const EdgeInsetsDirectional.only(start: 16, end: 4),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      language.isEmpty ? ConversationCopy.code : language,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.labelLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                  if (canPreview)
                    IconButton(
                      tooltip: showPreview
                          ? ConversationCopy.showSource
                          : ConversationCopy.preview,
                      icon: Icon(
                        showPreview
                            ? Icons.code_rounded
                            : Icons.visibility_outlined,
                        size: 20,
                      ),
                      onPressed: () => setState(() => preview = !preview),
                    ),
                  IconButton(
                    tooltip: ConversationCopy.copyCode,
                    icon: const Icon(Icons.copy_rounded, size: 19),
                    onPressed: () => copyText(context, widget.source),
                  ),
                  PopupMenuButton<_CodeOption>(
                    tooltip: ConversationCopy.codeOptions,
                    onSelected: choose,
                    itemBuilder: (context) => [
                      CheckedPopupMenuItem(
                        value: _CodeOption.wrap,
                        checked: wrap,
                        child: const Text(ControlCopy.wrapCode),
                      ),
                      CheckedPopupMenuItem(
                        value: _CodeOption.lines,
                        checked: numbers,
                        child: const Text(ControlCopy.lineNumbers),
                      ),
                      if (!widget.streaming)
                        const PopupMenuItem(
                          value: _CodeOption.save,
                          child: Text(ConversationCopy.saveCode),
                        ),
                      if (canPreview && language == 'mermaid')
                        const PopupMenuItem(
                          value: _CodeOption.diagram,
                          child: Text(ConversationCopy.saveChart),
                        ),
                    ],
                  ),
                ],
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(14),
            child: showPreview
                ? _preview()
                : _Source(
                    source: body,
                    language: language,
                    wrap: wrap,
                    numbers: numbers,
                    live: widget.streaming,
                  ),
          ),
          if (!showPreview && parts.length > 12)
            TextButton.icon(
              icon: Icon(
                collapsed
                    ? Icons.keyboard_arrow_down_rounded
                    : Icons.keyboard_arrow_up_rounded,
              ),
              label: Text(
                collapsed
                    ? ConversationCopy.expandCode(parts.length)
                    : ConversationCopy.collapseCode,
              ),
              onPressed: () => setState(() => expanded = !expanded),
            ),
        ],
      ),
    );
  }
}

/// Keep line numbers in a separate column aligned to logical lines, even
/// when one source line wraps. Reuse the token tree when only wrap changes.
class _Source extends StatefulWidget {
  const _Source({
    required this.source,
    required this.language,
    required this.wrap,
    required this.numbers,
    required this.live,
  });
  final String source, language;
  final bool wrap, numbers, live;
  @override
  State<_Source> createState() => _SourceState();
}

class _SourceState extends State<_Source> {
  (String, String, Brightness, bool)? cached;
  List<List<InlineSpan>> lines = [];

  void _tokenize(Brightness brightness) {
    final key = (widget.source, widget.language, brightness, widget.live);
    if (cached == key) return;
    cached = key;
    TextSpan? root;
    if (!widget.live &&
        widget.source.length <= 32768 &&
        widget.language.isNotEmpty) {
      try {
        if (_lexer.getLanguage(widget.language) != null) {
          final renderer = TextSpanRenderer(
            null,
            brightness == Brightness.dark ? githubDarkTheme : githubTheme,
          );
          _lexer
              .highlight(code: widget.source, language: widget.language)
              .render(renderer);
          root = renderer.span;
        }
      } catch (_) {
        // An incomplete or unsupported grammar must not hide the original.
      }
    }
    lines = [[]];
    void visit(TextSpan span, TextStyle? style) {
      final effective = style?.merge(span.style) ?? span.style;
      if (span.text case final text?) {
        for (final (index, fragment) in text.split('\n').indexed) {
          if (index != 0) lines.add([]);
          if (fragment.isNotEmpty) {
            lines.last.add(TextSpan(text: fragment, style: effective));
          }
        }
      }
      for (final child in span.children ?? const <InlineSpan>[]) {
        if (child is TextSpan) visit(child, effective);
      }
    }

    visit(root ?? TextSpan(text: widget.source), null);
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final style = theme.textTheme.bodyMedium?.copyWith(
      fontFamily: 'monospace',
      height: 1.5,
    );
    _tokenize(theme.brightness);
    Widget row(int index) {
      final code = Text.rich(
        TextSpan(
          children: lines[index].isEmpty
              ? [const TextSpan(text: ' ')]
              : lines[index],
        ),
        style: style,
        softWrap: widget.wrap,
      );
      if (!widget.numbers) return code;
      return Row(
        mainAxisSize: widget.wrap ? MainAxisSize.max : MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SelectionContainer.disabled(
            child: Text(
              '${(index + 1).toString().padLeft(lines.length.toString().length)}  ',
              style: style?.copyWith(color: theme.colorScheme.onSurfaceVariant),
            ),
          ),
          if (widget.wrap) Expanded(child: code) else code,
        ],
      );
    }

    final source = lines.length > 600
        ? Text(widget.source, style: style, softWrap: widget.wrap)
        : Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: List.generate(lines.length, row),
          );
    return widget.wrap
        ? source
        : SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: source,
          );
  }
}
