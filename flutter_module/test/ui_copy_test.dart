import 'dart:io';

import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:flutter_test/flutter_test.dart';

// Check Dart literals, not comments or the Chinese in pattern matching code.
class _InlineCopy extends RecursiveAstVisitor<void> {
  _InlineCopy(this.report);
  final void Function(int offset) report;
  static final _han = RegExp(r'\p{Script=Han}', unicode: true);

  @override
  void visitSimpleStringLiteral(SimpleStringLiteral node) {
    if (!_han.hasMatch(node.value)) return;
    final call = node.parent?.parent;
    if (call is MethodInvocation &&
        const {'RegExp', 'startsWith'}.contains(call.methodName.name)) {
      return;
    }
    if (call is InstanceCreationExpression &&
        call.constructorName.type.name.lexeme == 'RegExp') {
      return;
    }
    report(node.offset);
  }

  @override
  void visitInterpolationString(InterpolationString node) {
    if (_han.hasMatch(node.value)) report(node.offset);
  }
}

void main() {
  test('Chinese UI strings live in feature or shared copy resources', () {
    final inline = <String>[];
    for (final directory in ['lib/features', 'lib/design_system']) {
      for (final file in Directory(
        directory,
      ).listSync(recursive: true).whereType<File>()) {
        if (!file.path.endsWith('.dart') || file.path.endsWith('_copy.dart')) {
          continue;
        }
        final parsed = parseString(
          content: file.readAsStringSync(),
          path: file.path,
        );
        parsed.unit.accept(
          _InlineCopy((offset) {
            final line = parsed.lineInfo.getLocation(offset).lineNumber;
            inline.add('${file.path}:$line');
          }),
        );
      }
    }
    expect(
      inline,
      isEmpty,
      reason: 'Move labels into the corresponding *_copy.dart file.',
    );
  });
}
