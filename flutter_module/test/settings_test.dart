import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/settings/settings.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'task_page_test.dart' show samplePalette;

SettingsFrame _frame({
  int revision = 1,
  SettingsDestination page = SettingsDestination.model,
  SettingsProvider provider = SettingsProvider.official,
  bool unlocked = false,
  bool key = true,
  bool ready = false,
  bool dark = false,
  bool download = true,
  List<String>? models,
}) => SettingsFrame(
  revision: revision,
  page: page,
  palette: samplePalette(dark: dark),
  embedded: true,
  provider: provider,
  providerName: provider == SettingsProvider.custom ? '工作服务' : '智谱官方',
  model: 'Sample Chat',
  account: ready ? 'Aries 测试' : '',
  positive: ready,
  checking: false,
  status: '接口未测试',
  connection: page != SettingsDestination.model
      ? null
      : SettingsConnection(
          unlocked: unlocked,
          activeProvider: provider.name,
          signingIn: false,
          loadingModels: false,
          models: models,
          selectedModel: 'first',
          services: [
            ProviderOption(
              id: 'official',
              name: '智谱官方',
              endpoint: 'https://official.example/v1/',
              keyCount: key ? 2 : 0,
            ),
            ProviderOption(
              id: 'custom',
              name: '工作服务',
              endpoint: 'https://model.example/v1/',
              keyCount: key ? 2 : 0,
            ),
          ],
          activeKey: key ? 'key-a' : '',
          keys: key
              ? [
                  ProviderKey(id: 'key-a', name: '个人'),
                  ProviderKey(id: 'key-b', name: '工作'),
                ]
              : [],
          canDownload: download,
          downloadLabel: '下载文件',
        ),
  appearance: page != SettingsDestination.appearance
      ? null
      : SettingsAppearance(
          theme: dark ? 'dark' : 'light',
          palette: 'default',
          swatches: [
            SettingsSwatch(
              id: 'default',
              colors: [0xff427878, 0xff2c7231, 0xff537676],
            ),
            SettingsSwatch(id: 'dynamic', colors: []),
          ],
          dark: dark,
          amoled: false,
          fontFamily: 'default',
          fontScale: 1,
          plainMessages: false,
          expandThinking: false,
          codeWrap: true,
          codeNumbers: true,
          codeCollapse: false,
        ),
);

class _Host extends SettingsHost {
  _Host(this.current);
  SettingsFrame current;
  final seen = <int>[];
  final events = <(int, SettingsCommand, String)>[];
  final keys = <(int, String?, String, String?)>[];
  final services = <(int, String?, String, String, String, String?, String?)>[];
  bool accept = true;

  @override
  Future<SettingsFrame> attach() async => current;
  @override
  Future<void> displayed(int revision) async => seen.add(revision);
  @override
  Future<bool> submit(
    int revision,
    SettingsCommand command,
    String value,
  ) async {
    events.add((revision, command, value));
    return accept;
  }

  @override
  Future<bool> saveKey(
    int revision,
    String? id,
    String label,
    String? credential,
  ) async {
    keys.add((revision, id, label, credential));
    return accept;
  }

  @override
  Future<bool> saveProvider(
    int revision,
    String? id,
    String name,
    String endpoint,
    String model,
    String? label,
    String? credential,
  ) async {
    services.add((revision, id, name, endpoint, model, label, credential));
    return accept;
  }
}

Future<_Host> _show(WidgetTester tester, SettingsFrame frame) async {
  final host = _Host(frame);
  await tester.pumpWidget(AriesSettings(host: host));
  await tester.pumpAndSettle();
  return host;
}

Future<void> _change(
  WidgetTester tester,
  _Host host,
  SettingsFrame frame,
) async {
  host.current = frame;
  (tester.state(find.byType(AriesSettings)) as SettingsListener).changed(frame);
  await tester.pumpAndSettle();
}

Future<void> _tap(WidgetTester tester, String label) async {
  final target = find.text(label);
  await tester.ensureVisible(target);
  await tester.pumpAndSettle();
  await tester.tap(target);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'embedded settings keep the native top tabs and send scoped navigation',
    (tester) async {
      final host = await _show(tester, _frame(page: SettingsDestination.home));
      expect(host.seen, [1]);
      expect(find.byType(AppBar), findsNothing);
      await _tap(tester, '外观与阅读');
      await _tap(tester, '系统权限');
      await _tap(tester, '自动化控制台');
      await _tap(tester, '模型与 API');
      expect(host.events.map((event) => event.$2), [
        SettingsCommand.openAppearance,
        SettingsCommand.openPermissions,
        SettingsCommand.openConsole,
        SettingsCommand.openModel,
      ]);
      await _change(tester, host, _frame(revision: 3));
      await _change(
        tester,
        host,
        _frame(revision: 2, page: SettingsDestination.home),
      );
      expect(find.byType(AppBar), findsOneWidget);
      expect(host.seen, [1, 3]);
      expect(find.text('本地模型'), findsNothing);
      expect(find.text('Aries 托管'), findsNothing);
      expect(find.text('账号与会员'), findsNothing);
    },
  );

  Future<void> icon(WidgetTester tester, String tip) async {
    final target = find.byTooltip(tip);
    await tester.ensureVisible(target);
    await tester.pumpAndSettle();
    await tester.tap(target);
    await tester.pumpAndSettle();
  }

  final secret = find.byKey(const ValueKey('api-key-input'));

  testWidgets(
    'selection and verification use only an opaque handle and current revision',
    (tester) async {
      final host = await _show(tester, _frame());
      expect(find.byType(TextField), findsNothing);
      await _tap(tester, '测试连接');
      await _tap(tester, '工作');
      await _tap(tester, '工作服务');
      expect(host.events, [
        (1, SettingsCommand.verifyConnection, ''),
        (1, SettingsCommand.selectKey, 'key-b'),
        (1, SettingsCommand.provider, 'custom'),
      ]);
      await icon(tester, '编辑密钥 个人');
      final editor = tester.widget<TextFormField>(secret);
      expect(editor.controller!.text, isEmpty);
      final input = tester.widget<TextField>(
        find.descendant(of: secret, matching: find.byType(TextField)),
      );
      expect(input.obscureText, isTrue);
      expect(input.enableSuggestions, isFalse);
      expect(input.enableIMEPersonalizedLearning, isFalse);
      await tester.enterText(secret, 'dummy-replacement');
      await _tap(tester, '保存');
      expect(host.keys.single, (1, 'key-a', '个人', 'dummy-replacement'));
      await icon(tester, '删除密钥 工作');
      await _tap(tester, '取消');
      expect(host.events, hasLength(3));
      await icon(tester, '删除密钥 工作');
      await _tap(tester, '确认删除');
      expect(host.events.last, (1, SettingsCommand.removeKey, 'key-b'));
    },
  );

  testWidgets(
    'rejected input stays in the editor and never follows another provider',
    (tester) async {
      final host = await _show(tester, _frame());
      await _tap(tester, '添加密钥');
      await _tap(tester, '保存并启用');
      expect(host.keys, isEmpty);
      expect(find.text('请输入 API Key'), findsOneWidget);
      await tester.enterText(secret, 'dummy-edit');
      host.accept = false;
      await _tap(tester, '保存并启用');
      expect(host.keys.single, (1, null, '密钥 3', 'dummy-edit'));
      expect(
        tester.widget<TextFormField>(secret).controller!.text,
        'dummy-edit',
      );
      await _change(
        tester,
        host,
        _frame(revision: 2, provider: SettingsProvider.custom),
      );
      expect(secret, findsNothing);
      await icon(tester, '编辑提供商');
      final input = find.descendant(
        of: find.byKey(const ValueKey('provider-url')),
        matching: find.byType(TextField),
      );
      expect(tester.widget<TextField>(input).readOnly, isTrue);
    },
  );

  testWidgets(
    'a new service can be saved with its first key before choosing a model',
    (tester) async {
      final host = await _show(tester, _frame());
      await _tap(tester, '添加提供商');
      await _tap(tester, 'OpenAI');
      await tester.enterText(secret, 'dummy-first');
      await _tap(tester, 'DeepSeek');
      expect(tester.widget<TextFormField>(secret).controller!.text, isEmpty);
      await tester.enterText(secret, 'dummy-second');
      await _tap(tester, '保存并启用');
      expect(host.services.single, (
        1,
        null,
        'DeepSeek',
        'https://api.deepseek.com/v1',
        '',
        '密钥 1',
        'dummy-second',
      ));
      await _tap(tester, '添加提供商');
      await _tap(tester, 'OpenAI');
      await tester.enterText(
        find.byKey(const ValueKey('provider-url')),
        'https://me:pwd@example.org/',
      );
      await _tap(tester, '保存并启用');
      expect(host.services, hasLength(1));
      expect(find.textContaining('不含账号'), findsOneWidget);
    },
  );

  testWidgets(
    'remote models can be filtered, refreshed and entered manually on a small display',
    (tester) async {
      tester.view.physicalSize = const Size(320, 680);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final frame = _frame(provider: SettingsProvider.custom);
      frame.connection!.discoveryHint = '服务未提供模型目录';
      final host = await _show(tester, frame);
      await icon(tester, '刷新模型列表');
      expect(host.events.last, (1, SettingsCommand.refreshModels, ''));
      await _tap(tester, '手动填写');
      await tester.enterText(
        find.byKey(const ValueKey('provider-model')),
        ' manually-selected ',
      );
      await _tap(tester, '保存');
      expect(host.events.last, (
        1,
        SettingsCommand.manualModel,
        'manually-selected',
      ));
      await _change(
        tester,
        host,
        _frame(
          revision: 2,
          provider: SettingsProvider.custom,
          models: ['one', 'other', 'two'],
        ),
      );
      await tester.enterText(find.byType(TextField), 'Tw');
      await tester.pumpAndSettle();
      expect(find.text('other'), findsNothing);
      await _tap(tester, 'two');
      expect(host.events.last, (2, SettingsCommand.selectModel, 'two'));
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'local downloads and browser login are delegated to the Android host',
    (tester) async {
      final host = await _show(tester, _frame(unlocked: true));
      await _tap(tester, '本地模型');
      expect(host.events.single, (1, SettingsCommand.provider, 'local'));
      await _change(
        tester,
        host,
        _frame(revision: 2, provider: SettingsProvider.local, unlocked: true),
      );
      await _tap(tester, '下载文件');
      expect(host.events.last, (2, SettingsCommand.download, ''));
      await _change(
        tester,
        host,
        _frame(revision: 3, provider: SettingsProvider.aries, unlocked: true),
      );
      await _tap(tester, '使用 Aries SSO 登录');
      await _tap(tester, '账号与会员');
      expect(host.events.last, (3, SettingsCommand.openMembership, ''));
      expect(host.events, contains((3, SettingsCommand.login, '')));
      await _change(
        tester,
        host,
        _frame(revision: 4, page: SettingsDestination.membership, ready: true),
      );
      expect(find.text('Aries 测试'), findsOneWidget);
      expect(find.textContaining('暂不支持在应用内订阅'), findsOneWidget);
    },
  );

  testWidgets('a model list can be retried and only selects a displayed id', (
    tester,
  ) async {
    SettingsFrame account(int revision, List<String>? ids) => _frame(
      revision: revision,
      provider: SettingsProvider.aries,
      unlocked: true,
      ready: true,
      models: ids,
    );
    final host = await _show(tester, account(1, null));
    await _tap(tester, '选择模型');
    expect(host.events.single, (1, SettingsCommand.showModels, ''));
    await _change(tester, host, account(2, []));
    await _tap(tester, '重试');
    expect(host.events.last, (2, SettingsCommand.refreshModels, ''));
    await _change(tester, host, account(3, ['first', 'second']));
    await _tap(tester, 'second');
    expect(host.events.last, (3, SettingsCommand.selectModel, 'second'));
    await _tap(tester, '取消');
    expect(host.events.last, (3, SettingsCommand.dismissModels, ''));
  });

  testWidgets(
    'dark theme, typography and code preferences use the same live settings page',
    (tester) async {
      tester.view.physicalSize = const Size(340, 750);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final frame = _frame(page: SettingsDestination.appearance, dark: true);
      frame.palette.fontScale = 1.4;
      final host = await _show(tester, frame);
      await _tap(tester, '纯黑背景');
      await _tap(tester, '壁纸动态取色');
      await _tap(tester, '140%');
      await _tap(tester, '衬线');
      await _tap(tester, '纯文本');
      await _tap(tester, '默认展开思考过程');
      await _tap(tester, '自动换行');
      await _tap(tester, '显示行号');
      await _tap(tester, '自动折叠');
      expect(host.events, [
        (1, SettingsCommand.amoled, 'true'),
        (1, SettingsCommand.palette, 'dynamic'),
        (1, SettingsCommand.fontScale, '1.4'),
        (1, SettingsCommand.fontFamily, 'serif'),
        (1, SettingsCommand.plainMessages, 'true'),
        (1, SettingsCommand.expandThinking, 'true'),
        (1, SettingsCommand.codeWrap, 'false'),
        (1, SettingsCommand.codeNumbers, 'false'),
        (1, SettingsCommand.codeCollapse, 'true'),
      ]);
      expect(tester.takeException(), isNull);
    },
  );
}
