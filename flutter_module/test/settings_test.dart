import 'package:aries_ui/core/task_api.g.dart';
import 'package:aries_ui/features/home/home.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'support/settings_test_host.dart';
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

Future<SettingsTestHost> _show(WidgetTester tester, SettingsFrame frame) async {
  final host = SettingsTestHost(frame);
  await tester.pumpWidget(
    AriesHome(host: SettingsHomeHost(host), settingsHost: host),
  );
  await tester.pumpAndSettle();
  return host;
}

Future<void> _change(
  WidgetTester tester,
  SettingsTestHost host,
  SettingsFrame frame,
) async {
  host.current = frame;
  (tester.state(find.byType(AriesHome)) as HomeListener).changed(host.home);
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
    'enabled-model search remains usable on a narrow screen above the keyboard',
    (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(320, 600);
      tester.platformDispatcher.textScaleFactorTestValue = 1.25;
      addTearDown(() {
        tester.view.resetPhysicalSize();
        tester.view.resetDevicePixelRatio();
        tester.view.resetViewInsets();
        tester.platformDispatcher.clearTextScaleFactorTestValue();
      });
      final frame = _frame(models: List.generate(180, (i) => 'name-$i'));
      frame.connection!.enabledModels = ['name-1'];
      final host = await _show(tester, frame);
      final search = find.byKey(const ValueKey('model-search'));
      await tester.enterText(search, '179');
      tester.view.viewInsets = const FakeViewPadding(bottom: 283);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(tester.getBottomLeft(search).dy, lessThan(317));
      await _tap(tester, 'name-179');
      await _tap(tester, '保存 (2)');
      expect(host.enabled.single.$2, ['name-1', 'name-179']);
    },
  );

  testWidgets(
    'the settings home button stays mounted when returning from a different tab',
    (tester) async {
      final host = await _show(tester, _frame(page: SettingsDestination.home));
      final button = find.byKey(const ValueKey('open-model-settings'));
      final element = tester.element(button);
      final origin = tester.getRect(button);
      final home = HomeFrame(
        revision: 2,
        palette: samplePalette(),
        activeId: 0,
        visible: true,
        history: [],
      );
      (tester.state(find.byType(AriesHome)) as HomeListener).changed(home);
      await tester.pumpAndSettle();
      expect(button, findsNothing);
      expect(element.mounted, isTrue);
      await _change(
        tester,
        host,
        _frame(revision: 3, page: SettingsDestination.home),
      );
      expect(tester.element(button), same(element));
      expect(tester.getRect(button), origin);
      await _tap(tester, '模型与 API');
      expect(host.events.single, (3, SettingsCommand.openModel, ''));
      await _change(tester, host, _frame(revision: 4));
      (tester.state(find.byType(AriesHome)) as HomeListener).changed(
        home..revision = 5,
      );
      await tester.pumpAndSettle();
      expect(element.mounted, isFalse);
    },
  );

  testWidgets(
    'enable models with search, preserve hidden checks and save the current revision',
    (tester) async {
      SettingsFrame selection(int revision) {
        final frame = _frame(
          revision: revision,
          models: ['first', 'deepseek-flash', 'Vision-Large'],
        );
        frame.connection!.enabledModels = ['first'];
        return frame;
      }

      final host = await _show(tester, selection(1));
      final search = find.byKey(const ValueKey('model-search'));
      expect(find.text('启用模型'), findsOneWidget);
      await tester.enterText(search, '  FLASH ');
      await tester.pumpAndSettle();
      await _tap(tester, 'deepseek-flash');
      await _change(tester, host, selection(2));
      expect(
        tester
            .widget<EditableText>(
              find.descendant(of: search, matching: find.byType(EditableText)),
            )
            .controller
            .text,
        '  FLASH ',
      );
      await tester.enterText(search, 'vision');
      await tester.pumpAndSettle();
      await _tap(tester, 'Vision-Large');
      expect(host.events, isEmpty);
      await _tap(tester, '保存 (3)');
      expect(host.enabled.single.$1, 2);
      expect(host.enabled.single.$2, [
        'first',
        'deepseek-flash',
        'Vision-Large',
      ]);
      await _tap(tester, '取消');
      expect(host.events.single, (2, SettingsCommand.dismissModels, ''));
      expect(host.enabled, hasLength(1));
    },
  );

  testWidgets('failed startup retries through the visible settings surface', (
    t,
  ) async {
    final host = await _show(t, _frame()..loading = SettingsLoading.failed);
    await _tap(t, '重新读取设置');
    expect(host.events.single, (1, SettingsCommand.retryLoad, ''));
    expect(find.byType(TextField), findsNothing);
    await _change(t, host, _frame(revision: 2, page: SettingsDestination.home));
    expect(find.text('重新读取设置'), findsNothing);
    expect(find.text('模型与 API'), findsOneWidget);
  });

  testWidgets(
    'embedded settings keep the native top tabs and send scoped navigation',
    (tester) async {
      final host = await _show(tester, _frame(page: SettingsDestination.home));
      expect(host.seen, [1]);
      expect(find.byType(AppBar), findsNothing);
      await _tap(tester, '外观与阅读');
      await _tap(tester, '系统权限');
      expect(find.text('自动化控制台'), findsNothing);
      await _tap(tester, '自动化偏好');
      await _tap(tester, '模型与 API');
      expect(host.events.map((event) => event.$2), [
        SettingsCommand.openAppearance,
        SettingsCommand.openPermissions,
        SettingsCommand.openAutomation,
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
    'provider validation explains each rejected field without saving',
    (tester) async {
      final host = await _show(tester, _frame());
      await _tap(tester, '添加提供商');
      await _tap(tester, '保存并启用');
      expect(find.text('请输入 1 至 64 个字符的名称'), findsOneWidget);
      expect(find.textContaining('不含账号'), findsOneWidget);
      final name = find.byKey(const ValueKey('provider-name'));
      final url = find.byKey(const ValueKey('provider-url'));
      await tester.enterText(name, ' 工作服务 ');
      await tester.enterText(url, 'http://models.example/v1');
      await _tap(tester, '保存并启用');
      expect(find.text('提供商名称已使用'), findsOneWidget);
      expect(find.textContaining('请使用 HTTPS'), findsOneWidget);
      expect(host.services, isEmpty);
      expect(host.keys, isEmpty);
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

  testWidgets(
    'test picker is scoped to a model and leaves the current selection alone',
    (t) async {
      final state = _frame();
      state.connection!.modelCount = 2;
      final host = await _show(t, state);
      expect(find.text('发现 2 个模型'), findsOneWidget);
      expect(find.textContaining('目录可见性'), findsNothing);
      await _tap(t, '测试连接');
      final picker = _frame(revision: 2, models: ['first', 'second']);
      picker.connection!.testing = true;
      await _change(t, host, picker);
      expect(find.text('选择要测试的模型'), findsOneWidget);
      await _tap(t, 'second');
      expect(host.events.last, (2, SettingsCommand.verifyConnection, 'second'));
      expect(
        host.events.any((event) => event.$2 == SettingsCommand.selectModel),
        isFalse,
      );
      final result = _frame(revision: 3);
      result.connection!
        ..testModel = 'second'
        ..testPassed = true;
      await _change(t, host, result);
      expect(find.text('second · 连接成功'), findsOneWidget);
      expect(find.text('first'), findsOneWidget);
    },
  );

  testWidgets(
    'settings and model controls animate while the back gesture remains reversible',
    (t) async {
      final host = await _show(t, _frame(page: SettingsDestination.home));
      final listener = t.state(find.byType(AriesHome)) as HomeListener;
      host.current = _frame(revision: 2);
      listener.changed(host.home);
      await t.pump();
      await t.pump(const Duration(milliseconds: 95));
      expect(find.text('外观与阅读'), findsOneWidget);
      expect(find.text('模型提供商'), findsOneWidget);
      expect(find.text('外观与阅读').hitTestable(), findsNothing);
      host.current = _frame(revision: 3, page: SettingsDestination.home);
      listener.changed(host.home);
      await t.pumpAndSettle();
      expect(find.text('外观与阅读').hitTestable(), findsOneWidget);
      expect(find.text('模型提供商'), findsNothing);
    },
  );
}
