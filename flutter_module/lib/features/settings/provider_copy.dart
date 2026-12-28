/// Simplified Chinese resources for provider settings and model selection.
abstract final class ProviderCopy {
  // Services
  static const providers = '模型提供商';
  static const addProvider = '添加提供商';
  static const editProvider = '编辑提供商';
  static const removeProvider = '删除提供商';
  static const providerName = '提供商名称';
  static const nameLength = '请输入 1 至 64 个字符的名称';
  static const nameInUse = '提供商名称已使用';
  static const presetHint = '选择模板或填写任意兼容 OpenAI Chat Completions 的服务地址。';
  static const deepSeek = 'DeepSeek';
  static const openAI = 'OpenAI';
  static const bailian = '阿里云百炼';
  static const siliconFlow = '硅基流动';
  static const address = '服务地址';
  static const addressHint = 'https://example.com/v1';
  static const addressInvalid = '请输入 HTTP 或 HTTPS 服务地址，不含账号、密钥或查询参数';
  static const addressInsecure = '请使用 HTTPS，只有本机回环地址可以使用 HTTP';
  static const addressLocked = '已绑定密钥，服务地址已锁定。更换地址请添加新提供商，或先移除该服务的所有密钥。';
  static const addressMissing = '原服务地址无效，请重新配置';
  static const httpWarning = '此服务使用 HTTP，密钥和消息可能被读取。';

  // Credentials
  static const keys = 'API 密钥';
  static const addKey = '添加密钥';
  static const editKey = '编辑密钥';
  static const removeKey = '删除密钥';
  static const getOfficialKey = '获取智谱密钥';
  static const keyLabel = '密钥备注';
  static const keyLabelHint = '例如工作账号';
  static const keyLabelRequired = '请填写密钥备注';
  static const keyLabelLength = '备注最多 64 个字符';
  static const keyLabelInUse = '此备注已使用';
  static const apiKey = 'API Key';
  static const keyOptional = '可稍后添加';
  static const keyHint = '输入或粘贴密钥';
  static const keepKey = '留空保留原密钥';
  static const keyRequired = '请输入 API Key';
  static const keyInvalid = '请检查密钥格式';
  static const keyStorage = '密钥加密保存在设备上。保存后会自动获取模型列表，你可以搜索并勾选要启用的模型。';
  static const emptyKeys = '密钥加密保存在本机，仅用于这个提供商。添加后会自动获取模型列表。';
  static const activeKey = '聊天和自动化使用选中的密钥。';
  static const selectKey = '点按一把密钥来启用它。';

  // Models and connection checks
  static const modelId = '模型 ID';
  static const manualModel = '手动填写模型';
  static const manualEntry = '手动填写';
  static const modelOptional = '可留空，保存后搜索并启用模型';
  static const modelHint = '填写服务商提供的模型 ID';
  static const modelRequired = '请输入模型 ID';
  static const modelTooLong = '模型 ID 过长';
  static const currentModel = '当前模型';
  static const noSelection = '未选择模型';
  static const loadingForKey = '正在获取当前密钥可见的模型…';
  static const selectModel = '选择模型';
  static const enableModels = '启用模型';
  static const manageModels = '管理启用模型';
  static const refreshModels = '刷新模型列表';
  static const loadingModels = '正在获取模型';
  static const noMatches = '没有匹配的模型';
  static const noModels = '暂时没有可用模型，请重试。';
  static const selectTestModel = '选择要测试的模型';
  static const testHint = '只测试所选模型，保留当前聊天模型。';
  static const testCost = '测试连接会发送一次简短的模型请求，可能产生费用。';
  static const testing = '正在测试…';
  static const testConnection = '测试连接';

  // Local and hosted models
  static const local = '本地模型';
  static const hosted = 'Aries 托管';
  static const downloadHint = '模型文件由系统下载管理器保存。请预留足够空间，建议连接 Wi-Fi。';
  static const download = '下载模型';
  static const signIn = '登录 Aries';
  static const finishSignIn = '请在浏览器中完成登录，结束后将自动返回。';
  static const signOut = '退出 Aries 账号';
  static const hostedHint = '使用 Aries 通行证授权后即可选择托管模型。';
  static const sso = '使用 Aries SSO 登录';
  static const account = '账号与会员';
  static const accountHint = '查看账号与服务状态';

  // Actions
  static const cancel = '取消';
  static const retry = '重试';
  static const refresh = '刷新';
  static const confirmDelete = '确认删除';
  static const saveAndEnable = '保存并启用';
  static const save = '保存';

  static String editKeyNamed(String name) => '$editKey $name';
  static String removeKeyNamed(String name) => '$removeKey $name';
  static String defaultKeyName(int number) => '密钥 $number';
  static String keyDestination(String name, String server) => '$name\n$server';
  static String confirmProviderRemoval(String name, int count) =>
      '将从本机删除“$name”和它的 $count 把密钥。删除后切回智谱官方。';
  static String confirmKeyRemoval(String provider, String key) =>
      '将从“$provider”移除“$key”。这不会撤销服务商处的密钥。';

  static String enabledModels(int count) => '已启用 $count 个模型，可在聊天输入框上方切换';
  static String discoveredModels(int count) => '发现 $count 个模型';
  static String searchModels(int count) => '搜索 $count 个模型';
  static String saveSelection(int count) => '$save ($count)';
  static String testResult(
    String model, {
    required bool checking,
    required bool passed,
  }) {
    final result = checking
        ? '正在测试'
        : passed
        ? '连接成功'
        : '连接失败';
    return '$model · $result';
  }
}
