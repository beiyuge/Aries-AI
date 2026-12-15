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
