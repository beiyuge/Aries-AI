import 'package:aries_ui/core/task_api.g.dart';

class SettingsTestHost extends SettingsHost {
  SettingsTestHost(this.current);
  SettingsFrame current;
  HomeFrame get home => HomeFrame(
    revision: current.revision,
    palette: current.palette,
    activeId: 0,
    visible: true,
    settings: current,
  );
  final seen = <int>[];
  final events = <(int, SettingsCommand, String)>[];
  final keys = <(int, String?, String, String?)>[];
  final enabled = <(int, List<String>)>[];
  @override
  Future<bool> saveEnabledModels(int revision, List<String> models) async {
    enabled.add((revision, models));
    return accept;
  }

  final services = <(int, String?, String, String, String, String?, String?)>[];
  bool accept = true;
  bool offline = false;
  Future<bool>? reply;

  Future<SettingsFrame> attach() async {
    if (offline) throw StateError('offline');
    return current;
  }

  Future<void> displayed(int revision) async => seen.add(revision);
  @override
  Future<bool> submit(
    int revision,
    SettingsCommand command,
    String value,
  ) async {
    events.add((revision, command, value));
    return reply ?? Future.value(accept);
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

class SettingsHomeHost extends HomeHost {
  SettingsHomeHost(this.settings);
  final SettingsTestHost settings;
  @override
  Future<HomeFrame> attach() async {
    await settings.attach();
    return settings.home;
  }

  @override
  Future<void> displayed(int revision) => settings.displayed(revision);
}
