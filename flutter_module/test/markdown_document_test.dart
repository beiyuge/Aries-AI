import 'dart:convert';
import 'dart:io';
import 'package:aries_ui/features/conversation/markdown_document.dart';
import 'package:aries_ui/features/conversation/chat_actions.dart';
import 'package:aries_ui/features/conversation/rich_message.dart';
import 'package:aries_ui/features/conversation/media.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'transcript_test.dart' show feed;

void main() {
  test('GFM, disclosure HTML and diagram fences share an inert document', () {
    final doc = parseMessage('''
# 标题

这是普通段落，包含 `code` 和 [link](https://example.com)

<details>
<summary>展开</summary><div style="color:red">内容</div>
<script>evil()</script><iframe src="https://example.com"></iframe>
</details>

```mermaid
graph TD
A-->B
```
''');
    expect(doc.querySelector('summary')?.text, '展开');
    expect(doc.querySelector('div')?.text, '内容');
    expect(doc.querySelector('h1')?.text, '标题');
    expect(doc.querySelector('code')?.text, 'code');
    expect(doc.querySelector('a')?.attributes['href'], 'https://example.com');
    expect(doc.querySelector('pre .language-mermaid')?.text, contains('A-->B'));
    expect(doc.querySelectorAll('script,iframe'), isEmpty);
  });

  test('escaped and padded math is normalized outside code only', () {
    expect(
      prepareMarkdown(r"积分因子为：\$ \mu(x) \$。左边可视为 \$ (y e^{x^2})' \$ 的导数。"),
      r"积分因子为：$ \mu(x) $。左边可视为 $ (y e^{x^2})' $ 的导数。",
    );
    expect(
      prepareMarkdown(r'其中 \$ C \$ 为积分常数，且 \$ k > 0 \$。'),
      r'其中 $ C $ 为积分常数，且 $ k > 0 $。',
    );
    const code = r'''`\$ \mu(x) \$`

```dart
Px = 2x， \$ C \$
```''';
    expect(prepareMarkdown(code), code);
    final text = parseMessage(
      r'积分因子 $ \mu(x) $ 为，乘以 $ e^{x^2} $。假设 $ theta(t) $ 随时间 $ t $ 变化。',
    );
    expect(text.querySelectorAll('aries-inline').map((n) => n.text.trim()), [
      r'\mu(x)',
      r'e^{x^2}',
      'theta(t)',
      't',
    ]);
    expect(normalizeFormula(' theta(t) '), r'\theta(t)');
    expect(normalizeFormula(r'\mut'), r'\mu(t)');
    expect(normalizeFormula(r'\theta0'), r'\theta_0');
    expect(
      prepareMarkdown('其中 Px = 2x， Qx = e^{-x^2}。'),
      r'其中 $Px = 2x$， $Qx = e^{-x^2}$。',
    );
    expect(
      prepareMarkdown(r'代入初始条件 \theta0 = \theta_0：所以 C = \theta_0。'),
      r'代入初始条件 $\theta0 = \theta_0$：所以 $C = \theta_0$。',
    );
  });

  test(
    'stream snapshots retain boundaries without modifying the eventual reply',
    () {
      expect(streamingSnapshot(''), '');
      const prior = '这是一段已经显示的内容';
      expect(streamingSnapshot('$prior慢', previous: prior), prior);
      expect(streamingSnapshot('$prior慢。', previous: prior), '$prior慢。');
      expect(streamingSnapshot('# 标题'), '# 标题');
      expect(streamingSnapshot('- 列表项'), '- 列表项');
      const open = '```kotlin\nval x = 1';
      const closed = '$open\n```';
      expect(streamingSnapshot(open), closed);
      expect(streamingSnapshot(closed), closed);
      expect(streamingSnapshot('行内 `fn()`'), '行内 `fn()`');
      expect(streamingSnapshot('行内 `未结束'), '行内');
      expect(streamingSnapshot('这是 **重要'), '这是');
      expect(streamingSnapshot('这是 **重要**'), '这是 **重要**');
      expect(streamingSnapshot('~~~/code\n**'), '~~~/code\n**\n~~~');
    },
  );

  test('link actions only accept explicit clean web destinations', () {
    expect(webUrl('https://example.com/path?ok=1'), isTrue);
    for (final input in [
      'javascript:alert(1)',
      'file:///data',
      'intent://go',
      'https://key@host.example',
      '/relative',
    ]) {
      expect(webUrl(input), isFalse);
    }
  });

  test(
    'remote images reject private, mapped, reserved and mixed DNS answers',
    () {
      for (final id in [
        '8.8.8.8',
        '1.1.1.1',
        '192.0.1.1',
        '192.88.98.1',
        '198.51.99.1',
        '203.0.112.1',
        '93.184.216.34',
        '2001:db7::1',
      ]) {
        expect(publicImageAddress(InternetAddress(id)), isTrue, reason: id);
      }
      for (final id in [
        '0.0.0.0',
        '192.0.0.1',
        '192.0.2.1',
        '192.88.99.1',
        '198.51.100.1',
        '203.0.113.1',
        '10.0.0.1',
        '10.255.255.255',
        '172.16.0.1',
        '172.31.255.255',
        '192.168.0.1',
        '192.168.1.100',
        '169.254.169.254',
        '127.0.0.1',
        '127.1.2.3',
        '100.64.0.1',
        '::1',
        'fe80::1',
        'fd00::1',
        '2001:db8::1',
        '::ffff:169.254.169.254',
        '198.18.0.1',
        '224.0.0.1',
      ]) {
        expect(publicImageAddress(InternetAddress(id)), isFalse, reason: id);
      }
      expect(
        [
          '93.184.216.34',
          '10.0.0.1',
        ].map(InternetAddress.new).every(publicImageAddress),
        isFalse,
      );
    },
  );

  testWidgets('reading a message never pings a remote image automatically', (
    t,
  ) async {
    await t.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: MessageImage(
            url: 'https://example.invalid/m.png',
            label: '示例',
            streaming: false,
            save: (_, _) async => false,
          ),
        ),
      ),
    );
    await t.pumpAndSettle();
    expect(find.text('加载图片 · example.invalid'), findsOneWidget);
    expect(find.byType(Image), findsNothing);
  });

  testWidgets(
    'compact rich messages keep table, math, disclosure and code export usable',
    (t) async {
      t.view.physicalSize = const Size(320, 900);
      t.view.devicePixelRatio = 1;
      addTearDown(t.view.resetPhysicalSize);
      addTearDown(t.view.resetDevicePixelRatio);
      final exported = <(String, String)>[];
      final links = <String>[];
      await t.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: RichMessage(
                source: r'''# 示例

- 选项一
- 选项二

| 变量 | 参数 |
| --- | --- |
| $ x^2 $ | $ \mu(x) $ |

[打开网站](https://example.org/)

<details><summary>展开</summary><p>内容</p></details>

```dart
void main() {}
```''',
                options: feed(),
                save: (ext, bytes) async {
                  exported.add((ext, utf8.decode(bytes)));
                  return true;
                },
                open: (target) async {
                  links.add(target);
                  return true;
                },
              ),
            ),
          ),
        ),
      );
      await t.pumpAndSettle();
      await t.tap(find.text('打开网站'));
      expect(links, ['https://example.org/']);
      await t.tap(find.text('展开'));
      await t.pumpAndSettle();
      await t.ensureVisible(find.byTooltip('代码选项'));
      await t.tap(find.byTooltip('代码选项'));
      await t.pumpAndSettle();
      await t.tap(find.text('保存代码'));
      await t.pumpAndSettle();
      expect(exported.single.$1, 'dart');
      expect(exported.single.$2.trim(), 'void main() {}');
      expect(t.takeException(), isNull);
    },
  );

  testWidgets('streamed media is inert, and unsafe SVG is never rendered', (
    t,
  ) async {
    await t.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Column(
            children: [
              MessageImage(
                url: 'https://example.invalid/image.png',
                label: '插图',
                streaming: true,
                save: (_, _) async => false,
              ),
              const Diagram(
                source: '<svg><script>test()</script></svg>',
                svg: true,
              ),
            ],
          ),
        ),
      ),
    );
    expect(find.text('插图'), findsOneWidget);
    expect(find.byType(Image), findsNothing);
    expect(find.text('无法绘制图表，请查看源码'), findsOneWidget);
  });
}
