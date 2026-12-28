import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/core/task_api.g.dart',
    kotlinOut: '../app/src/main/java/com/ai/phoneagent/automation/TaskApi.g.kt',
    kotlinOptions: KotlinOptions(package: 'com.ai.phoneagent.automation'),
  ),
)
enum TaskCommand { pause, resume, cancel, answer, reject, back, next }

class TaskFrame {
  TaskFrame({
    required this.runId,
    required this.sequence,
    required this.goal,
    required this.status,
    required this.message,
    required this.steps,
    required this.log,
    required this.startedAt,
    required this.promptId,
    required this.level,
  });
  String runId;
  int sequence;
  String goal;
  String status;
  String message;
  int steps;
  String log;
  int startedAt;
  int promptId;
  String level;
}

class TaskPalette {
  TaskPalette({
    required this.primary,
    required this.surface,
    required this.onSurface,
    required this.container,
    required this.outline,
    required this.error,
    required this.radius,
    required this.padding,
    required this.gap,
    this.fontScale,
    this.fontFamily,
  });
  int primary;
  int surface;
  int onSurface;
  int container;
  int outline;
  int error;
  double radius;
  double padding;
  double gap;
  double? fontScale;
  String? fontFamily;
}

@HostApi()
abstract class TaskHost {
  TaskFrame attach();
  TaskPalette palette();
  void displayed(String runId, int sequence);
  bool submit(
    String runId,
    int sequence,
    int promptId,
    TaskCommand command,
    String text,
  );
}

@FlutterApi()
abstract class TaskListener {
  void changed(TaskFrame frame);
  void appearance(TaskPalette palette);
}

/// Only the active surface receives its projection. A history preview never
/// includes a transcript, a file path, an attachment payload or an API key.
enum HomeCommand {
  select,
  delete,
  newChat,
  input,
  send,
  stop,
  attach,
  camera,
  gallery,
  document,
  insertAttachment,
  removeAttachment,
  model,
  chooseModel,
  manageModels,
  reasoningMenu,
  reasoning,
  microphone,
  keyboard,
  record,
  release,
  cancel,
  alarmTime,
  confirmAlarm,
  dismissAlarm,
  retryMessage,
  editMessage,
  taskAction,
  taskDetails,
  openLink,
}

enum VoicePhase {
  keyboard,
  microphone,
  preparing,
  recording,
  recognizing,
  finalizing,
}

class HistoryPreview {
  HistoryPreview({
    required this.id,
    required this.title,
    required this.preview,
    required this.updatedAt,
  });
  int id;
  String title;
  String preview;
  int updatedAt;
}

/// A reference is scoped to this process. Paths, file data and permission
/// grants always remain with the Android draft that owns the attachment.
class FilePreview {
  FilePreview({
    required this.token,
    required this.name,
    required this.bytes,
    required this.image,
  });
  int token;
  String name;
  int bytes;
  bool image;
}

/// Display labels only. Android retains endpoints and key handles and
/// resolves each selection against the exact provider revision.
class ModelGroup {
  ModelGroup({required this.name, required this.models, required this.active});
  String name;
  List<String> models;
  bool active;
}

class ComposerModels {
  ComposerModels({
    required this.revision,
    required this.groups,
    required this.loading,
  });
  int revision;
  List<ModelGroup> groups;
  bool loading;
}

class ComposerFrame {
  ComposerFrame({
    required this.empty,
    required this.draft,
    required this.version,
    required this.model,
    required this.files,
    required this.picking,
    required this.importing,
    required this.generating,
    required this.voice,
    required this.amplitude,
    required this.local,
    required this.editable,
    this.modelMenu,
    this.choosingEffort,
    this.reasoning,
  });
  bool empty;
  String draft;
  int version;
  String model;
  List<FilePreview> files;
  bool picking;
  bool importing;
  bool generating;
  VoicePhase voice;
  double amplitude;
  bool local;
  bool editable;
  ComposerModels? modelMenu;
  bool? choosingEffort;
  String? reasoning;
}

/// A confirmation is scoped to one Android alarm request. Android resolves
/// calendar dates and rechecks the exact displayed time before dispatch.
class AlarmFrame {
  AlarmFrame({
    required this.token,
    required this.title,
    required this.input,
    required this.description,
    required this.invalid,
    required this.valid,
  });
  int token;
  String title;
  String input;
  String description;
  bool invalid;
  bool valid;
}

/// Only names and text used for rendering cross the bridge. The database
/// retains ownership of attachments, execution records and pending approvals.
class TranscriptLine {
  TranscriptLine({
    required this.index,
    required this.author,
    required this.body,
    required this.isUser,
    required this.files,
    required this.retryable,
    this.instruction,
    this.background,
    this.inspectApp,
    this.thinking,
    this.thinkingMs,
  });
  int index;
  String author;
  String body;
  bool isUser;
  List<String> files;
  bool retryable;
  // Task metadata stays with the paged line. A null instruction reuses body.
  String? instruction;
  bool? background;
  String? inspectApp;
  String? thinking;
  int? thinkingMs;
}

enum CardAction { confirm, cancel, retry, setup, authorize, stopReview }

/// Only mutable facts are republished when a task progresses. The device
/// authorizes a single action and owns its timer. Flutter displays time left.
class TranscriptCard {
  TranscriptCard({
    required this.index,
    required this.enabled,
    required this.details,
    required this.rejected,
    this.status,
    this.blocker,
    this.summary,
    this.action,
    this.countdownEndsAtMs,
  });
  int index;
  bool enabled;
  bool details;
  bool rejected;
  String? status;
  String? blocker;
  String? summary;
  CardAction? action;
  int? countdownEndsAtMs;
}

class LiveReply {
  LiveReply({
    required this.id,
    required this.author,
    required this.body,
    this.thinking,
  });
  String id;
  String author;
  String body;
  String? thinking;
}

/// Stable messages are pulled a page at a time, independently of microphone
/// levels, streaming text and countdown frames.
class TranscriptFrame {
  TranscriptFrame({
    required this.version,
    required this.length,
    required this.scroll,
    required this.plain,
    required this.expandThinking,
    required this.wrapCode,
    required this.lineNumbers,
    required this.collapseCode,
    required this.cards,
    this.live,
  });
  int version;
  int length;
  int scroll;
  bool plain;
  bool expandThinking;
  bool wrapCode;
  bool lineNumbers;
  bool collapseCode;
  List<TranscriptCard> cards;
  LiveReply? live;
}

class HomeFrame {
  HomeFrame({
    required this.revision,
    required this.palette,
    required this.activeId,
    required this.visible,
    this.history,
    this.composer,
    this.alarm,
    this.transcript,
    this.settings,
    this.topInset,
  });
  int revision;
  TaskPalette palette;
  int activeId;
  bool visible;
  List<HistoryPreview>? history;
  ComposerFrame? composer;
  AlarmFrame? alarm;
  TranscriptFrame? transcript;
  SettingsFrame? settings;
  double? topInset;
}

@HostApi()
abstract class HomeHost {
  @async
  HomeFrame attach();
  void displayed(int revision);
  List<TranscriptLine>? readMessages(
    int conversationId,
    int version,
    int before,
  );
  @async
  bool saveFile(int revision, String extension, Uint8List contents);
  @async
  bool submit(int revision, HomeCommand command, int token, String value);
}

@FlutterApi()
abstract class HomeListener {
  void changed(HomeFrame frame);

  /// Volatile observations never invalidate the user's current command revision.
  void updateLive(int conversationId, LiveReply reply);
  void voiceLevel(int conversationId, int version, double level);
}

enum SettingsDestination { home, model, appearance, membership, automation }

enum SettingsProvider { official, custom, local, aries }

enum SettingsLoading { pending, failed }

enum SettingsCommand {
  back,
  retryLoad,
  openModel,
  openAppearance,
  openMembership,
  openAutomation,
  level,
  confirmFull,
  confirmSmart,
  reasoning,
  autoStart,
  webTools,
  shizukuTools,
  openPermissions,
  openAbout,
  provider,
  removeProvider,
  selectKey,
  removeKey,
  verifyConnection,
  refreshModels,
  manualModel,
  keyPortal,
  download,
  login,
  logout,
  showModels,
  dismissModels,
  selectModel,
  theme,
  palette,
  amoled,
  fontFamily,
  fontScale,
  plainMessages,
  expandThinking,
  codeWrap,
  codeNumbers,
  codeCollapse,
  reasoningMenu,
}

class SettingsSwatch {
  SettingsSwatch({required this.id, required this.colors});
  String id;
  List<int> colors;
}

class SettingsAppearance {
  SettingsAppearance({
    required this.theme,
    required this.palette,
    required this.swatches,
    required this.dark,
    required this.amoled,
    required this.fontFamily,
    required this.fontScale,
    required this.plainMessages,
    required this.expandThinking,
    required this.codeWrap,
    required this.codeNumbers,
    required this.codeCollapse,
  });
  String theme;
  String palette;
  List<SettingsSwatch> swatches;
  bool dark;
  bool amoled;
  String fontFamily;
  double fontScale;
  bool plainMessages;
  bool expandThinking;
  bool codeWrap;
  bool codeNumbers;
  bool codeCollapse;
}

class ProviderOption {
  ProviderOption({
    required this.id,
    required this.name,
    required this.endpoint,
    required this.keyCount,
  });
  String id;
  String name;
  String endpoint;
  int keyCount;
}

class ProviderKey {
  ProviderKey({required this.id, required this.name});
  String id;
  String name;
}

/// Only the active service's opaque key IDs and labels are projected.
/// No secret, suffix, length or authentication token is returned to Flutter.
class SettingsConnection {
  SettingsConnection({
    required this.unlocked,
    required this.activeProvider,
    required this.services,
    required this.keys,
    required this.activeKey,
    this.downloadLabel,
    required this.canDownload,
    required this.signingIn,
    this.selectedModel,
    this.enabledModels,
    this.models,
    required this.loadingModels,
    this.modelCount,
    this.discoveryHint,
    this.testing,
    this.testModel,
    this.testPassed,
  });
  bool unlocked;
  String activeProvider;
  List<ProviderOption> services;
  List<ProviderKey> keys;
  String activeKey;
  String? downloadLabel;
  bool canDownload;
  bool signingIn;
  String? selectedModel;
  List<String>? enabledModels;
  List<String>? models;
  bool loadingModels;
  int? modelCount;
  String? discoveryHint;
  bool? testing;
  String? testModel;
  bool? testPassed;
}

/// This page only receives editable preferences. Task data belongs to TaskFrame.
class SettingsAutomation {
  SettingsAutomation({
    required this.level,
    required this.reasoning,
    required this.autoStart,
    required this.editable,
    required this.webTools,
    required this.shizukuTools,
    this.choosingEffort,
  });
  String level;
  String reasoning;
  bool autoStart;
  bool editable;
  bool webTools;
  bool shizukuTools;
  bool? choosingEffort;
}

class SettingsFrame {
  SettingsFrame({
    required this.revision,
    required this.page,
    required this.palette,
    required this.embedded,
    required this.provider,
    required this.providerName,
    required this.account,
    required this.model,
    required this.status,
    required this.positive,
    required this.checking,
    this.loading,
    this.accessibility,
    this.connection,
    this.appearance,
    this.automation,
  });
  int revision;
  SettingsDestination page;
  TaskPalette palette;
  bool embedded;
  SettingsProvider provider;
  String providerName;
  String account;
  String model;
  String status;
  bool positive;
  bool checking;
  SettingsLoading? loading;
  String? accessibility;
  SettingsConnection? connection;
  SettingsAppearance? appearance;

  /// Home shows this read-only. Only the automation page can submit edits.
  SettingsAutomation? automation;
}

@HostApi()
abstract class SettingsHost {
  @async
  bool submit(int revision, SettingsCommand command, String value);

  /// A missing ID creates a service. Credentials are one-way editor inputs.
  @async
  bool saveProvider(
    int revision,
    String? id,
    String name,
    String endpoint,
    String model,
    String? label,
    String? credential,
  );
  @async
  bool saveKey(int revision, String? id, String label, String? credential);
  @async
  bool saveEnabledModels(int revision, List<String> models);
}

/// Only the current page crosses this channel. Downloads use an index into the
/// rendered release, never a URL or a credential provided by the renderer.
enum GuidePage {
  welcome,
  agreement,
  terms,
  permissions,
  about,
  feedback,
  feedbackDetail,
  licenses,
  history,
  release,
}

enum GuideCommand {
  back,
  next,
  terms,
  accept,
  finish,
  configure,
  accessibility,
  overlay,
  microphone,
  shizuku,
  checkUpdates,
  history,
  agreement,
  licenses,
  website,
  repository,
  contact,
  developer,
  alias,
  feedback,
  previewFeedback,
  exportFeedback,
  prerelease,
  retry,
  more,
  notes,
  publication,
  download,
}

enum FeedbackPart { logs, lastTask, environment }

class FeedbackPreview {
  FeedbackPreview({required this.part, required this.failed, this.content});
  FeedbackPart part;
  bool failed;
  String? content;
}

class GuideAction {
  GuideAction({
    required this.command,
    this.flag,
    this.item,
    this.source,
    this.part,
  });
  GuideCommand command;
  bool? flag;
  int? item;
  int? source;
  FeedbackPart? part;
}

class GuidePermissions {
  GuidePermissions({
    required this.accessibility,
    required this.overlay,
    required this.microphone,
    this.shizuku,
  });
  bool accessibility;
  bool overlay;
  bool microphone;
  // null when the optional Shizuku service is not connected.
  bool? shizuku;
}

class GuideRelease {
  GuideRelease({
    required this.version,
    required this.title,
    required this.date,
    required this.prerelease,
    required this.sources,
    this.notes,
  });
  String version;
  String title;
  String date;
  bool prerelease;
  List<String> sources;
  String? notes;
}

class GuideHistory {
  GuideHistory({
    required this.items,
    required this.loading,
    required this.includePrerelease,
    required this.hasMore,
    this.error,
  });
  List<GuideRelease> items;
  bool loading;
  bool includePrerelease;
  bool hasMore;
  String? error;
}

class GuideAbout {
  GuideAbout({
    required this.version,
    required this.promptVersion,
    required this.checking,
    required this.current,
    this.error,
    this.update,
  });
  String version;
  String promptVersion;
  bool checking;
  bool current;
  String? error;
  GuideRelease? update;
}

class GuideFrame {
  GuideFrame({
    required this.revision,
    required this.page,
    required this.palette,
    this.firstRun,
    this.terms,
    this.permissions,
    this.about,
    this.feedback,
    this.history,
    this.release,
  });
  int revision;
  GuidePage page;
  TaskPalette palette;
  bool? firstRun;
  String? terms;
  GuidePermissions? permissions;
  GuideAbout? about;
  FeedbackPreview? feedback;
  GuideHistory? history;
  GuideRelease? release;
}

@HostApi()
abstract class GuideHost {
  @async
  GuideFrame attach();
  void displayed(int revision);
  @async
  bool submit(int revision, GuideAction action);
}

@FlutterApi()
abstract class GuideListener {
  void changed(GuideFrame frame);
}
