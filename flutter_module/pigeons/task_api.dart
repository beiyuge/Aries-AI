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
