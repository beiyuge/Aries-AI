import '../../core/task_api.g.dart';

/// Shared copy for first launch and the read-only pages in Settings.
/// The complete policy is always the version bundled with the Android app.
abstract final class GuideCopy {
  static const product = 'Aries AI';
  static const reconnect = '重新连接';
  static const changed = '页面已更新或操作未保存，请核对后重试';
  static const next = '继续';
  static const close = '关闭';
  static const cancel = '取消';
  static const welcome = '欢迎使用 Aries AI';
  static const introduction = '你想让手机帮你做什么？';
  static const example = '明早 7 点叫醒我';
  static const exampleDetail = 'Aries 可以听懂你的时间要求，打开系统时钟，并让你核对结果。';
  static const chat = '问问题，整理资料';
  static const chatDetail = '输入文字、说话或添加附件。';
  static const automate = '让手机执行任务';
  static const automateDetail = '描述目标，Aries 会选择工具并记录每一步。';
  static const control = '随时暂停或停止';
  static const controlDetail = '需要你决定时，可以直接在悬浮窗里回复。';
  static const agreement = '用户协议与隐私政策';
  static const understand = '开始前，了解 Aries 如何工作';
  static const boundaries = '界面操作';
  static const boundariesDetail =
      '执行任务时，Aries 可能打开应用、读取界面、点击或输入。你可以在设置中调整确认方式。';
  static const privacy = '哪些数据会交给模型';
  static const privacyDetail = '使用在线模型时，任务内容、相关页面文字或截图可能发送到你配置的服务。请避免提供密码和验证码。';
  static const accuracy = '哪些结果需要复核';
  static const accuracyDetail = '模型可能判断有误。请核对重要操作的实际结果。选择“完全”后，部分操作会直接执行。';
  static const readAll = '阅读完整用户协议';
  static const checkbox = '我已阅读并同意用户协议与隐私政策';
  static const accept = '同意并继续';
  static const permissions = '权限设置';
  static const permissionHeading = '按需开启功能';
  static const optional = '只开启你需要的权限，也可以稍后在设置中调整。';
  static const accessibility = '无障碍服务';
  static const accessibilityDetail = '在应用里读取界面、点击、滑动或返回。';
  static const overlay = '悬浮窗显示';
  static const overlayDetail = '不离开当前应用即可查看进度和确认操作。';
  static const microphone = '麦克风权限';
  static const microphoneDetail = '按住说话时采集语音，用于识别你的指令。';
  static const ready = '已开启';
  static const enable = '去开启';
  static const settings = '去设置';
  static const grant = '授权';
  static const shizuku =
      '一键配置会尝试通过 Shizuku 开启以上三项权限。如系统提示授权，请确认后再点一次。未连接 Shizuku 时，可逐项完成设置。';
  static const configure = '一键完成配置';
  static const configuring = '正在配置权限';
  static const start = '开始使用';
  static const later = '稍后再说';
  static const about = '关于';
  static const checking = '正在检查更新';
  static const check = '检查更新';
  static const upToDate = '当前已是最新版本';
  static const checkFailed = '检查更新失败';
  static const newVersion = '有新版本可用';
  static const history = '更新日志';
  static const support = '帮助与反馈';
  static const feedback = '任务反馈';
  static const feedbackIntro = '查看日志包的内容，再决定是否分享';
  static const exportTitle = '你将分享哪些内容？';
  static const logs = '应用日志';
  static const logsDetail = '仅收集当前应用进程的近期日志。';
  static const lastTask = '最近一次自动化结果';
  static const lastTaskDetail = '包括任务结果、步数和执行记录。';
  static const device = '运行环境';
  static const deviceDetail = '包括应用版本、设备型号、系统版本与任务设置。';
  static const readingPreview = '正在读取并隐藏敏感信息';
  static const previewFailed = '暂时无法读取反馈内容，请重试。';
  static const previewNote = '以下是分享文件中的实际内容。返回后可以继续查看其他项目。';
  static const privacyNotice = '分享前请注意';
  static const redaction =
      '预览和分享时会隐藏识别到的邮箱、手机号、令牌、API 密钥和 Cookie。日志可能仍包含任务内容，请谨慎选择接收方。';
  static const export = '打包并分享';
  static const exporting = '正在打包脱敏日志';
  static const copyContact = '复制联系邮箱';
  static const website = '访问官网';
  static const source = '查看源代码';
  static const legal = '协议与许可';
  static const copyright = '© 2025–2026 Aries AI. 保留所有权利。';
  static const author = 'ZG0704666';
  static const alias = 'xuanYu.xyla';
  static const licenses = '开源许可声明';
  static const platform = 'Android 与本地引擎';
  static const flutter = 'Flutter 与依赖包';
  static const licensesFailed = '暂时无法加载依赖包许可';
  static const noLicenses = '暂无其他许可声明';
  static const prerelease = '预发布';
  static const filter = '显示预发布版本';
  static const noReleases = '暂未找到发布记录';
  static const noStable = '本页暂无正式版本';
  static const lastPage = '已显示全部版本';
  static const more = '加载更早版本';
  static const retry = '重试';
  static const notes = '版本说明';
  static const emptyNotes = '此版本未提供更新说明。';
  static const viewRelease = '打开发布页';
  static const download = '下载 APK';
  static const chooseSource = '选择下载源';

  static String title(GuidePage page) => switch (page) {
    GuidePage.welcome => welcome,
    GuidePage.agreement || GuidePage.terms => agreement,
    GuidePage.permissions => permissions,
    GuidePage.about => about,
    GuidePage.feedback || GuidePage.feedbackDetail => feedback,
    GuidePage.licenses => licenses,
    GuidePage.history => history,
    GuidePage.release => notes,
  };
  static String step(int value) => '第 $value 步，共 3 步';
  static String prompt(String value) => '提示词版本 $value';
  static String version(String value) => '版本 $value';

  static const shizukuName = 'Shizuku';
  static const shizukuHint = '可选。授权后，可在隔离屏幕中执行后台任务。';
}
