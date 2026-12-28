import 'dart:convert';
import 'package:html/dom.dart' as dom;
import 'package:html/parser.dart' as html;
import 'package:markdown/markdown.dart' as md;

/// A render snapshot is separate from the original text used for copy/retry.
/// Never modify a closed fence or interpret any proposed device action here.
String streamingSnapshot(String text, {String? previous}) {
  if (text.trim().isEmpty) return '';
  if (previous != null &&
      text.startsWith(previous) &&
      text.length - previous.length < 12 &&
      previous.isNotEmpty &&
      !RegExp(r'[。！？.!?：:\n`#*_|\$]$').hasMatch(text)) {
    return previous;
  }
  String? fence;
  for (final match in RegExp(
    r'^[ \t]{0,3}(`{3,}|~{3,}|\$\$)(.*)$',
    multiLine: true,
  ).allMatches(text)) {
    final token = match[1]!;
    final rest = match[2]!.trimRight();
    if (fence == null) {
      if (token == r'$$' && rest.endsWith(r'$$')) continue;
      fence = token;
    } else if (token.startsWith(fence) && rest.isEmpty) {
      fence = null;
    }
  }
  if (fence != null) return '$text\n$fence';
  final start = text.lastIndexOf('\n') + 1;
  final last = text.substring(start);
  if (RegExp(r'^\s{0,3}(?:#{1,6}|[-+*]|\d+\.)\s?$').hasMatch(last)) {
    return text.substring(0, start).trimRight();
  }
  if (RegExp(r'^ {0,3}(?:`{3,}|~{3,})[ \t]*$').hasMatch(last)) return text;
  // Hide only short, unclosed delimiters on the final line. Normal text
  // continues streaming even when the sender never closes a delimiter.
  final tail = RegExp(
    r'(?<![\\*])(?:\*\*[^*\n]{0,32}|`[^`\n]{0,32}|\[[^\]\n]{0,32})$',
  ).firstMatch(last);
  if (tail != null &&
      tail.start > 0 &&
      !(last[tail.start] == '`' &&
          RegExp(
            r'(?<!\\)`',
          ).allMatches(last.substring(0, tail.start)).length.isOdd) &&
      !RegExp(r'[\w\u4e00-\u9fff]').hasMatch(last[tail.start - 1])) {
    return text.substring(0, start + tail.start).trimRight();
  }
  return text;
}

final _greek = RegExp(
  r'(?<![\\A-Za-z])(alpha|beta|gamma|delta|epsilon|varepsilon|theta|vartheta|lambda|mu|pi|rho|sigma|omega)(?![A-Za-z])',
);
String normalizeFormula(String raw) => raw
    .trim()
    .replaceAll(RegExp(r'\\theta0\b'), r'\theta_0')
    .replaceAll(RegExp(r'\\mut\b'), r'\mu(t)')
    .replaceAllMapped(_greek, (match) => '\\${match[0]}');

final _protected = RegExp(
  r'^ {0,3}(`{3,}|~{3,})[^\n]*\n[\s\S]*?(?:^ {0,3}\1[ \t]*$|(?![\s\S]))'
  r'|`+[^`\n]*`+|<pre\b[^>]*>[\s\S]*?</pre>|<code\b[^>]*>[\s\S]*?</code>',
  multiLine: true,
  caseSensitive: false,
);
final _math = RegExp(
  r'\$\$[\s\S]*?\$\$|(?<!\\)\$[^\n$]+\$'
  r'|\\\[([\s\S]*?)\\\]|\\\(([^\n]+?)\\\)|\\\$([^\n$]{1,512}?)\\\$'
  r'|(?<![\\\w$])((?:\\[a-zA-Z]\w*|[a-zA-Z](?:[a-zA-Z]|\([^\n)]{1,24}\))?)\s*=\s*[-+\\a-zA-Z0-9{}^_*/(). ]{1,64})(?=[，,。.;；:：])',
);

String prepareMarkdown(String raw) => raw.splitMapJoin(
  _protected,
  onMatch: (m) => m[0]!,
  onNonMatch: (plain) => plain.replaceAllMapped(_math, (m) {
    if (m[1] != null) return r'$$' + m[1]! + r'$$';
    final body = m[2] ?? m[3] ?? m[4];
    if (body == null) return m[0]!;
    if (m[3] != null && !RegExp(r'[a-zA-Z\\^_><=]').hasMatch(body)) {
      return m[0]!;
    }
    return r'$' + body + r'$';
  }),
);

class _FormulaSyntax extends md.InlineSyntax {
  _FormulaSyntax()
    : super(r'\$\$([\s\S]+?)\$\$|\$([^\n$]+?)\$', startCharacter: 36);
  @override
  bool onMatch(md.InlineParser parser, Match match) {
    final value = match[1] ?? match[2]!;
    if (match[1] == null && !RegExp(r'[a-zA-Z\\^_+=()*/-]').hasMatch(value)) {
      return false;
    }
    parser.addNode(
      md.Element.text(
        match[1] == null ? 'aries-inline' : 'aries-math',
        htmlEscape.convert(value),
      ),
    );
    return true;
  }
}

/// GFM, raw HTML and code previews all use an inert document tree. No WebView,
/// script execution, forms or implicit navigation are part of the renderer.
dom.DocumentFragment parseMessage(String source, {bool htmlOnly = false}) {
  final markup = htmlOnly
      ? source
      : md.markdownToHtml(
          prepareMarkdown(source),
          extensionSet: md.ExtensionSet.gitHubFlavored,
          inlineSyntaxes: [_FormulaSyntax()],
        );
  final document = html.parseFragment(markup);
  for (final element in document.querySelectorAll(
    'script, style, template, iframe, frame, object, embed, link, meta, form, noscript, head, video, audio, base',
  )) {
    element.remove();
  }
  return document;
}
