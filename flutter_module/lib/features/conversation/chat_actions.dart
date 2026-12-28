import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/task_api.g.dart';
import 'conversation_copy.dart';

typedef MessageAction =
    Future<bool> Function(HomeCommand command, {String? value});
typedef SaveFile = Future<bool> Function(String extension, Uint8List data);
typedef OpenLink = Future<bool> Function(String url);

void feedback(BuildContext context, String message) {
  if (!context.mounted) return;
  ScaffoldMessenger.maybeOf(context)
    ?..clearSnackBars()
    ..showSnackBar(
      SnackBar(content: Text(message), behavior: SnackBarBehavior.floating),
    );
}

Future<void> copyText(BuildContext context, String value) async {
  try {
    await Clipboard.setData(ClipboardData(text: value));
    if (context.mounted) feedback(context, ConversationCopy.copied);
  } on PlatformException {
    if (context.mounted) feedback(context, ConversationCopy.clipboardError);
  }
}

Future<void> exportFile(
  BuildContext context,
  SaveFile save,
  String extension,
  Uint8List bytes,
) async {
  var success = false;
  try {
    success = await save(extension, bytes);
  } on PlatformException {
    success = false;
  }
  if (context.mounted) {
    feedback(
      context,
      success ? ConversationCopy.saved : ConversationCopy.saveError,
    );
  }
}

/// Links are user actions, never automatic navigation from model output.
bool webUrl(String value) {
  final target = Uri.tryParse(value);
  return target != null &&
      (target.scheme == 'https' || target.scheme == 'http') &&
      target.host.isNotEmpty &&
      target.userInfo.isEmpty;
}
