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

enum PanelPage { preferences, console }

enum PanelCommand {
  back,
  showConsole,
  openTask,
  refresh,
  accessibility,
  shizuku,
  copyLog,
  level,
  confirmFull,
  reasoning,
  countdown,
}

/// The panel never receives a model key, a device snapshot, or a task log
/// while the user is on the preferences page.
class PanelFrame {
  PanelFrame({
    required this.revision,
    required this.page,
    required this.palette,
    required this.summary,
    required this.badge,
    required this.editable,
    this.level,
    this.reasoning,
    this.countdown,
    this.local,
    this.accessibility,
    this.shizuku,
    this.permissionAction,
    this.runId,
    this.log,
  });

  int revision;
  PanelPage page;
  TaskPalette palette;
  String summary;
  String badge;
  bool editable;
  String? level;
  String? reasoning;
  bool? countdown;
  bool? local;
  String? accessibility;
  String? shizuku;
  String? permissionAction;
  String? runId;
  String? log;
}

@HostApi()
abstract class PanelHost {
  @async
  PanelFrame attach();
  void displayed(int revision);
  @async
  bool submit(int revision, PanelCommand command, String value);
}

@FlutterApi()
abstract class PanelListener {
  void changed(PanelFrame frame);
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
  agent,
  reasoning,
  microphone,
  keyboard,
  record,
  release,
  cancel,
  alarmTime,
  confirmAlarm,
  dismissAlarm,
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

class ComposerFrame {
  ComposerFrame({
    required this.empty,
    required this.draft,
    required this.version,
    required this.model,
    required this.agent,
    required this.files,
    required this.picking,
    required this.importing,
    required this.generating,
    required this.voice,
    required this.amplitude,
    required this.local,
    required this.editable,
    this.reasoning,
  });
  bool empty;
  String draft;
  int version;
  String model;
  bool agent;
  List<FilePreview> files;
  bool picking;
  bool importing;
  bool generating;
  VoicePhase voice;
  double amplitude;
  bool local;
  bool editable;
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

class HomeFrame {
  HomeFrame({
    required this.revision,
    required this.palette,
    required this.activeId,
    required this.visible,
    this.history,
    this.composer,
    this.alarm,
  });
  int revision;
  TaskPalette palette;
  int activeId;
  bool visible;
  List<HistoryPreview>? history;
  ComposerFrame? composer;
  AlarmFrame? alarm;
}

@HostApi()
abstract class HomeHost {
  @async
  HomeFrame attach();
  void displayed(int revision, double height);
  @async
  bool submit(int revision, HomeCommand command, int token, String value);
}

@FlutterApi()
abstract class HomeListener {
  void changed(HomeFrame frame);
}
