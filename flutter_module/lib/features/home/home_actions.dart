import '../../core/task_api.g.dart';

typedef HomeSend =
    Future<bool> Function(HomeCommand command, {int? token, String? value});
