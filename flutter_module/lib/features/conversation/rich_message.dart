import 'package:flutter/material.dart';
import 'package:flutter_math_fork/flutter_math.dart';
import 'package:html/dom.dart' as dom;
import '../../core/task_api.g.dart';
import '../../design_system/expressive.dart';
import 'chat_actions.dart';
import 'code_block.dart';
import 'conversation_copy.dart';
import 'markdown_document.dart';
import 'media.dart';

/// Parse only when this message changes. A task timer, new voice level, theme
/// update or another streamed reply can reuse the same document.
class RichMessage extends StatefulWidget {
  const RichMessage({
    super.key,
    required this.source,
    required this.options,
    required this.save,
    this.streaming = false,
    this.htmlOnly = false,
    this.open,
  });
  final String source;
  final TranscriptFrame options;
  final bool streaming, htmlOnly;
  final SaveFile save;
  final OpenLink? open;

  @override
  State<RichMessage> createState() => _RichMessageState();
}

class _RichMessageState extends State<RichMessage> {
  String? snapshot;
  late dom.DocumentFragment document;
  @override
  void initState() {
    super.initState();
    _parse();
  }

  @override
  void didUpdateWidget(RichMessage old) {
    super.didUpdateWidget(old);
    if (widget.source != old.source ||
        widget.streaming != old.streaming ||
        widget.htmlOnly != old.htmlOnly) {
      _parse();
    }
  }

  void _parse() {
    final source = widget.streaming
        ? streamingSnapshot(widget.source, previous: snapshot)
        : widget.source;
    if (snapshot == source) return;
    snapshot = source;
    try {
      document = parseMessage(source, htmlOnly: widget.htmlOnly);
    } catch (_) {
      document = dom.DocumentFragment()..append(dom.Text(source));
    }
  }

  @override
  Widget build(BuildContext context) {
    final content = _Document(Theme.of(context), widget).blocks(document.nodes);
    return widget.streaming ? content : SelectionArea(child: content);
  }
}

class _Document {
  const _Document(this.theme, this.message);
  final ThemeData theme;
  final RichMessage message;
  TextTheme get type => theme.textTheme;
  ColorScheme get colors => theme.colorScheme;

  static const _blocks = {
    'p',
    'div',
    'main',
    'article',
    'section',
    'header',
    'figure',
    'figcaption',
    'aside',
    'address',
    'h1',
    'h2',
    'h3',
    'h4',
    'h5',
    'h6',
    'ol',
    'ul',
    'li',
    'table',
    'details',
    'pre',
    'blockquote',
    'hr',
    'img',
    'progress',
    'aries-math',
  };
  Widget blocks(Iterable<dom.Node> nodes, [int depth = 0]) {
    final children = <Widget>[];
    final run = <dom.Node>[];
    void flush() {
      if (run.any(
        (n) => n is dom.Element || (n.text ?? '').trim().isNotEmpty,
      )) {
        children.add(_paragraph(run, depth));
      }
      run.clear();
    }

    for (final node in nodes) {
      if (node is dom.Element && _blocks.contains(node.localName)) {
        flush();
        if (depth >= 16) {
          children.add(Text(node.text));
          continue;
        }
        children.add(_block(node, depth + 1));
      } else if (node is dom.Text || node is dom.Element) {
        run.add(node);
      }
    }
    flush();
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      spacing: 12,
      children: children,
    );
  }

  Widget _block(dom.Element node, int depth) {
    final tag = node.localName;
    final text = node.text;
    switch (tag) {
      case 'h1':
      case 'h2':
      case 'h3':
      case 'h4':
      case 'h5':
      case 'h6':
        final size = switch (tag) {
          'h1' => type.headlineSmall,
          'h2' => type.titleLarge,
          _ => type.titleMedium,
        };
        return Semantics(
          header: true,
          child: _paragraph(
            node.nodes,
            depth,
            size?.copyWith(fontWeight: FontWeight.w700),
          ),
        );
      case 'ul':
      case 'ol':
        final start = int.tryParse(node.attributes['start'] ?? '') ?? 1;
        final items = node.children.where((e) => e.localName == 'li');
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: 6,
          children: [
            for (final (i, item) in items.indexed)
              Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Padding(
                    padding: const EdgeInsetsDirectional.only(end: 10),
                    child: Text(
                      tag == 'ol' ? '${i + start}.' : '•',
                      style: type.bodyLarge?.copyWith(
                        color: colors.primary,
                        fontWeight: FontWeight.w700,
                        height: 1.65,
                      ),
                    ),
                  ),
                  Expanded(child: blocks(item.nodes, depth)),
                ],
              ),
          ],
        );
      case 'hr':
        return const Divider(height: 1);
      case 'pre':
        final code = node.querySelector('code');
        final lang =
            code?.classes
                .where((c) => c.startsWith('language-'))
                .firstOrNull
                ?.substring(9) ??
            '';
        final body = (code?.text ?? text).replaceFirst(RegExp(r'\n$'), '');
        if ({'math', 'tex', 'latex'}.contains(lang.toLowerCase())) {
          return _formula(body, block: true);
        }
        return CodeBlock(
          source: body,
          language: lang,
          options: message.options,
          save: message.save,
          streaming: message.streaming,
          open: message.open,
        );
      case 'blockquote':
        return Container(
          padding: const EdgeInsetsDirectional.fromSTEB(14, 4, 0, 4),
          decoration: BoxDecoration(
            border: BorderDirectional(
              start: BorderSide(color: colors.primary, width: 3),
            ),
          ),
          child: blocks(node.nodes, depth),
        );
      case 'details':
        final summary = node.children
            .where((e) => e.localName == 'summary')
            .firstOrNull;
        return Material(
          color: colors.surfaceContainerLow,
          borderRadius: BorderRadius.circular(Expressive.radius),
          clipBehavior: Clip.antiAlias,
          child: ExpansionTile(
            initiallyExpanded: node.attributes.containsKey('open'),
            shape: const Border(),
            collapsedShape: const Border(),
            title: Text(
              summary?.text ?? ConversationCopy.details,
              style: type.titleSmall,
            ),
            childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
            children: [blocks(node.nodes.where((n) => n != summary), depth)],
          ),
        );
      case 'table':
        return _table(node, depth);
      case 'aries-math':
        return _formula(text, block: true);
      case 'progress':
        final max = double.tryParse(node.attributes['max'] ?? '') ?? 1;
        final value = double.tryParse(node.attributes['value'] ?? '') ?? 0;
        return LinearProgressIndicator(
          value: max > 0 ? (value / max).clamp(0.0, 1.0) : 0.0,
        );
      case 'img':
        return _image(node);
      default:
        return blocks(node.nodes, depth);
    }
  }

  Widget _image(dom.Element node) => MessageImage(
    url: node.attributes['src'] ?? '',
    label: node.attributes['alt'] ?? ConversationCopy.image,
    save: message.save,
    streaming: message.streaming,
  );

  Widget _table(dom.Element table, int depth) {
    final rows = table.children
        .expand(
          (child) => child.localName == 'tr'
              ? [child]
              : child.children.where((row) => row.localName == 'tr'),
        )
        .map(
          (row) => row.children
              .where((c) => c.localName == 'th' || c.localName == 'td')
              .toList(),
        )
        .where((r) => r.isNotEmpty)
        .toList();
    final columns = rows.fold(
      0,
      (max, row) => row.length > max ? row.length : max,
    );
    if (columns == 0 || columns > 32 || rows.length * columns > 2048) {
      return Text(table.text);
    }
    return ClipRRect(
      borderRadius: BorderRadius.circular(16),
      child: SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: Table(
          defaultColumnWidth: const IntrinsicColumnWidth(),
          defaultVerticalAlignment: TableCellVerticalAlignment.middle,
          children: [
            for (final (index, row) in rows.indexed)
              TableRow(
                decoration: BoxDecoration(
                  color: row.first.localName == 'th'
                      ? colors.secondaryContainer
                      : index.isEven
                      ? colors.surfaceContainer
                      : colors.surfaceContainerLow,
                ),
                children: [
                  for (var i = 0; i < columns; i++)
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 260),
                      child: Padding(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 14,
                          vertical: 10,
                        ),
                        child: i >= row.length
                            ? const SizedBox.shrink()
                            : _paragraph(
                                row[i].nodes,
                                depth,
                                row[i].localName == 'th'
                                    ? type.titleSmall?.copyWith(
                                        color: colors.onSecondaryContainer,
                                        fontWeight: FontWeight.w700,
                                      )
                                    : type.bodyMedium,
                              ),
                      ),
                    ),
                ],
              ),
          ],
        ),
      ),
    );
  }

  Widget _paragraph(Iterable<dom.Node> nodes, int depth, [TextStyle? style]) {
    final base = style ?? type.bodyLarge?.copyWith(height: 1.65);
    return Text.rich(
      TextSpan(children: [for (final node in nodes) _span(node, depth)]),
      style: base,
    );
  }

  InlineSpan _span(dom.Node node, int depth) {
    if (node is! dom.Element || depth >= 32) return TextSpan(text: node.text);
    final tag = node.localName;
    final text = node.text;
    WidgetSpan embedded(Widget child) =>
        WidgetSpan(alignment: PlaceholderAlignment.middle, child: child);
    switch (tag) {
      case 'br':
        return const TextSpan(text: '\n');
      case 'input':
        return TextSpan(
          text: node.attributes.containsKey('checked') ? '☑ ' : '☐ ',
        );
      case 'img':
        return embedded(_image(node));
      case 'aries-math':
      case 'aries-inline':
        return embedded(_formula(text, block: tag == 'aries-math'));
      case 'a':
        final url = node.attributes['href'] ?? '';
        final open = message.open;
        if (!webUrl(url) || open == null) return TextSpan(text: text);
        return embedded(
          Semantics(
            link: true,
            child: InkWell(
              onTap: () => open(url),
              child: Text(
                text.isEmpty ? url : text,
                style: type.bodyLarge?.copyWith(
                  color: colors.primary,
                  decoration: TextDecoration.underline,
                  decorationColor: colors.primary,
                ),
              ),
            ),
          ),
        );
      case 'code':
        return TextSpan(
          text: text,
          style: TextStyle(
            fontFamily: 'monospace',
            backgroundColor: colors.surfaceContainerHigh,
            color: colors.onSurface,
          ),
        );
    }
    final style = switch (tag) {
      'b' || 'strong' => const TextStyle(fontWeight: FontWeight.w700),
      'em' || 'i' => const TextStyle(fontStyle: FontStyle.italic),
      'del' ||
      's' ||
      'strike' => const TextStyle(decoration: TextDecoration.lineThrough),
      'u' => const TextStyle(decoration: TextDecoration.underline),
      'mark' => TextStyle(
        backgroundColor: colors.tertiaryContainer,
        color: colors.onTertiaryContainer,
      ),
      'small' || 'sub' || 'sup' => type.bodySmall,
      _ => null,
    };
    return TextSpan(
      style: style,
      children: [for (final child in node.nodes) _span(child, depth + 1)],
    );
  }

  Widget _formula(String text, {required bool block}) {
    final value = normalizeFormula(text);
    if (value.length > 4096) return Text(value);
    final math = Math.tex(
      value,
      mathStyle: block ? MathStyle.display : MathStyle.text,
      textStyle: type.bodyLarge?.copyWith(color: colors.onSurface),
      onErrorFallback: (_) =>
          Text(text, style: type.bodyMedium?.copyWith(fontFamily: 'monospace')),
    );
    return block
        ? SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 6),
              child: math,
            ),
          )
        : FittedBox(fit: BoxFit.scaleDown, child: math);
  }
}
