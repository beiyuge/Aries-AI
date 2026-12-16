import 'package:flutter/material.dart';
import '../../design_system/expressive.dart';
import '../../core/task_api.g.dart';
import 'home_copy.dart';

class AttachmentSources extends StatelessWidget {
  const AttachmentSources({super.key, required this.onPick});
  final ValueChanged<HomeCommand>? onPick;

  static const _choices = [
    (HomeCommand.camera, Icons.photo_camera_outlined, HomeCopy.camera),
    (HomeCommand.gallery, Icons.photo_outlined, HomeCopy.gallery),
    (HomeCommand.document, Icons.description_outlined, HomeCopy.document),
  ];

  @override
  Widget build(BuildContext context) => Row(
    spacing: Expressive.gap,
    children: [
      for (final (index, (command, icon, name)) in _choices.indexed)
        Expanded(
          child: FilledButton.tonal(
            style: FilledButton.styleFrom(
              padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 4),
              shape: RoundedRectangleBorder(
                borderRadius: Expressive.join(
                  index,
                  _choices.length,
                  horizontal: true,
                ),
              ),
            ),
            onPressed: onPick == null ? null : () => onPick!(command),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [Icon(icon), Text(name)],
            ),
          ),
        ),
    ],
  );
}

class AttachmentStrip extends StatelessWidget {
  const AttachmentStrip({
    super.key,
    required this.files,
    required this.gap,
    required this.onAction,
  });
  final List<FilePreview> files;
  final double gap;
  final void Function(HomeCommand command, int token)? onAction;

  String _size(int bytes) {
    const units = ['B', 'KB', 'MB', 'GB'];
    var value = bytes.toDouble();
    var unit = 0;
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return '${value.toStringAsFixed(value < 10 && value % 1 != 0 ? 1 : 0)} ${units[unit]}';
  }

  Widget _tile(BuildContext context, FilePreview file, double width) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final action = onAction;
    return Material(
      key: ValueKey(file.token),
      color: colors.surfaceContainer,
      borderRadius: BorderRadius.circular(gap),
      clipBehavior: Clip.antiAlias,
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Tooltip(
            message: '${HomeCopy.insertFile} · ${file.name}',
            child: InkWell(
              onTap: action == null
                  ? null
                  : () => action(HomeCommand.insertAttachment, file.token),
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: gap,
                  vertical: gap / 2,
                ),
                child: Row(
                  children: [
                    Icon(
                      file.image
                          ? Icons.image_outlined
                          : Icons.description_outlined,
                      size: 20,
                    ),
                    SizedBox(width: gap),
                    ConstrainedBox(
                      constraints: BoxConstraints(maxWidth: width * .47),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            file.name,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: theme.textTheme.bodyMedium,
                          ),
                          if (file.bytes > 0)
                            Text(
                              _size(file.bytes),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: theme.textTheme.labelSmall,
                            ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
          IconButton(
            tooltip: '${HomeCopy.removeFile} · ${file.name}',
            onPressed: action == null
                ? null
                : () => action(HomeCommand.removeAttachment, file.token),
            icon: const Icon(Icons.close_rounded, size: 18),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, box) => SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: Row(
        spacing: gap,
        children: [
          for (final file in files) _tile(context, file, box.maxWidth),
        ],
      ),
    ),
  );
}
