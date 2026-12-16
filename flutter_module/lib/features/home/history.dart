import 'package:flutter/material.dart';
import '../../core/task_api.g.dart';
import 'home.dart';
import 'home_copy.dart';

class HistoryPage extends StatefulWidget {
  const HistoryPage({super.key, required this.frame, required this.send});
  final HomeFrame frame;
  final HomeSend send;

  @override
  State<HistoryPage> createState() => _HistoryPageState();
}

class _HistoryPageState extends State<HistoryPage> {
  final search = TextEditingController();
  int? confirming;
  bool busy = false;

  @override
  void didUpdateWidget(HistoryPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.frame.visible ||
        oldWidget.frame.revision != widget.frame.revision) {
      confirming = null;
    }
  }

  @override
  void dispose() {
    search.dispose();
    super.dispose();
  }

  Future<void> submit(HomeCommand command, [int? id]) async {
    if (busy || !widget.frame.visible) return;
    FocusScope.of(context).unfocus();
    setState(() => busy = true);
    try {
      await widget.send(command, token: id);
    } finally {
      if (mounted) {
        setState(() {
          busy = false;
          confirming = null;
        });
      }
    }
  }

  String when(int millis) {
    final date = DateTime.fromMillisecondsSinceEpoch(millis);
    final today = DateTime.now();
    if (DateUtils.isSameDay(date, today)) return HomeCopy.today;
    if (DateUtils.isSameDay(
      date,
      DateTime(today.year, today.month, today.day - 1),
    )) {
      return HomeCopy.yesterday;
    }
    return MaterialLocalizations.of(context).formatShortDate(date);
  }

  // Excerpts are bounded by the host. Keep the original message and any
  // unfinished formatting intact when a preview ends in the middle of a span.
  static final _inline = RegExp(r'\*\*([^*\r\n]+)\*\*|`([^`\r\n]+)`');
  static final _heading = RegExp(r'^#{1,6}[ \t]+', multiLine: true);
  static final _lines = RegExp(r'\s*[\r\n]+\s*');

  String excerpt(String text) => text
      .replaceAll(_heading, '')
      .replaceAllMapped(_inline, (match) => match[1] ?? match[2]!)
      .replaceAll(_lines, ' ')
      .trim();

  Widget tile(HistoryPreview row) {
    final preview = excerpt(row.preview);
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final selected = row.id == widget.frame.activeId;
    final date = Text(
      when(row.updatedAt),
      maxLines: 1,
      overflow: TextOverflow.ellipsis,
      style: theme.textTheme.labelSmall,
    );
    final large = MediaQuery.textScalerOf(context).scale(14) > 19;
    final deleting = confirming == row.id;
    final p = widget.frame.palette;
    void confirm() {
      FocusScope.of(context).unfocus();
      setState(() => confirming = row.id);
    }

    return Material(
      key: ValueKey(row.id),
      color: deleting
          ? colors.errorContainer
          : selected
          ? colors.primaryContainer
          : colors.surfaceContainer,
      borderRadius: BorderRadius.circular(p.radius),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: busy || deleting
            ? null
            : () => submit(HomeCommand.select, row.id),
        onLongPress: busy || deleting ? null : confirm,
        child: Padding(
          padding: EdgeInsetsDirectional.only(
            start: p.padding,
            end: p.gap / 2,
            top: p.gap,
            bottom: p.gap,
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  if (selected && !deleting) ...[
                    Icon(
                      Icons.chat_bubble_outline_rounded,
                      color: colors.onPrimaryContainer,
                      size: 18,
                    ),
                    SizedBox(width: p.gap / 2),
                  ],
                  Expanded(
                    child: Text(
                      row.title.isEmpty ? HomeCopy.untitled : row.title,
                      style: theme.textTheme.titleMedium?.copyWith(
                        fontWeight: FontWeight.w600,
                        color: deleting
                            ? colors.onErrorContainer
                            : selected
                            ? colors.onPrimaryContainer
                            : colors.onSurface,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                  if (!deleting) ...[
                    SizedBox(width: p.gap / 2),
                    if (!large)
                      ConstrainedBox(
                        constraints: BoxConstraints(
                          maxWidth: MediaQuery.sizeOf(context).width * .36,
                        ),
                        child: date,
                      ),
                    IconButton(
                      tooltip: HomeCopy.delete,
                      onPressed: busy ? null : confirm,
                      icon: const Icon(Icons.delete_outline_rounded, size: 20),
                    ),
                  ],
                ],
              ),
              if (!deleting && large) date,
              if (deleting) ...[
                SizedBox(height: p.gap),
                Text(
                  HomeCopy.deleteNote,
                  style: TextStyle(color: colors.onErrorContainer),
                ),
                Align(
                  alignment: Alignment.centerRight,
                  child: Wrap(
                    children: [
                      TextButton(
                        onPressed: busy
                            ? null
                            : () => setState(() => confirming = null),
                        child: const Text(HomeCopy.cancel),
                      ),
                      TextButton(
                        onPressed: busy
                            ? null
                            : () => submit(HomeCommand.delete, row.id),
                        style: TextButton.styleFrom(
                          foregroundColor: colors.error,
                        ),
                        child: const Text(HomeCopy.confirmDelete),
                      ),
                    ],
                  ),
                ),
              ] else if (preview.isNotEmpty && preview != row.title)
                Padding(
                  padding: EdgeInsets.only(right: p.gap, bottom: p.gap / 2),
                  child: Text(
                    preview,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: theme.textTheme.bodyMedium?.copyWith(
                      color: selected
                          ? colors.onPrimaryContainer
                          : colors.onSurfaceVariant,
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final p = widget.frame.palette;
    final filter = search.text.trim().toLowerCase();
    final rows = (widget.frame.history ?? const <HistoryPreview>[])
        .where(
          (row) =>
              filter.isEmpty ||
              row.title.toLowerCase().contains(filter) ||
              excerpt(row.preview).toLowerCase().contains(filter),
        )
        .toList();
    return ListView.builder(
      padding: EdgeInsets.all(p.padding),
      keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
      itemCount: 2 + (rows.isEmpty ? 1 : rows.length),
      itemBuilder: (context, index) {
        if (index == 0) {
          return Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text(
                HomeCopy.history,
                style: theme.textTheme.headlineSmall?.copyWith(
                  fontWeight: FontWeight.bold,
                ),
              ),
              TextButton.icon(
                onPressed: busy ? null : () => submit(HomeCommand.newChat),
                icon: const Icon(Icons.add_comment_outlined),
                label: const Text(HomeCopy.newChat),
              ),
            ],
          );
        }
        if (index == 1) {
          return Padding(
            padding: EdgeInsets.symmetric(vertical: p.gap),
            child: TextField(
              controller: search,
              onChanged: (_) => setState(() => confirming = null),
              decoration: InputDecoration(
                prefixIcon: const Icon(Icons.search),
                hintText: HomeCopy.search,
                filled: true,
                fillColor: theme.colorScheme.surfaceContainer,
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(p.radius),
                  borderSide: BorderSide.none,
                ),
                suffixIcon: search.text.isEmpty
                    ? null
                    : IconButton(
                        tooltip: HomeCopy.clear,
                        icon: const Icon(Icons.close),
                        onPressed: () => setState(() {
                          search.clear();
                          confirming = null;
                        }),
                      ),
              ),
            ),
          );
        }
        if (rows.isEmpty) {
          return Padding(
            padding: EdgeInsets.all(p.padding),
            child: Center(
              child: Text(filter.isEmpty ? HomeCopy.empty : HomeCopy.noMatch),
            ),
          );
        }
        return Padding(
          padding: EdgeInsets.only(bottom: p.gap),
          child: tile(rows[index - 2]),
        );
      },
    );
  }
}
