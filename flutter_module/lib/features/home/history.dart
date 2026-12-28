import 'package:flutter/material.dart';
import '../../design_system/expressive.dart';
import '../../design_system/motion.dart';
import '../../core/task_api.g.dart';
import 'home_actions.dart';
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
  final scroll = ScrollController();
  late Map<int, String> terms = _searchIndex();
  Map<int, String> _searchIndex() => {
    for (final row in widget.frame.history ?? const <HistoryPreview>[])
      row.id: '${row.title} ${excerpt(row.preview)}'.toLowerCase(),
  };

  int? confirming;
  bool busy = false;

  @override
  void didUpdateWidget(HistoryPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.frame.history != widget.frame.history) terms = _searchIndex();
    if (!widget.frame.visible ||
        oldWidget.frame.revision != widget.frame.revision) {
      confirming = null;
    }
  }

  @override
  void dispose() {
    scroll.dispose();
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

  Widget tile(HistoryPreview row, int index, int count) {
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

    return AnimatedSize(
      duration: AriesMotion.time(context, AriesMotion.reveal),
      alignment: Alignment.topCenter,
      curve: AriesMotion.enter,
      child: GroupItem(
        index: index,
        count: count,
        color: deleting
            ? colors.errorContainer
            : selected
            ? colors.primaryContainer
            : colors.surfaceContainer,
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

  void filter() {
    if (scroll.hasClients && scroll.offset != 0) scroll.jumpTo(0);
    setState(() => confirming = null);
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final p = widget.frame.palette;
    final query = search.text.trim().toLowerCase();
    final items = widget.frame.history ?? const <HistoryPreview>[];
    final rows = query.isEmpty
        ? items
        : items
              .where((row) => terms[row.id]?.contains(query) ?? false)
              .toList();
    return Padding(
      padding: EdgeInsets.fromLTRB(p.padding, p.gap, p.padding, 0),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  HomeCopy.history,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.headlineSmall?.copyWith(
                    fontWeight: FontWeight.bold,
                  ),
                ),
              ),
              FilledButton.tonalIcon(
                onPressed: busy ? null : () => submit(HomeCommand.newChat),
                icon: const Icon(Icons.add_comment_outlined),
                label: const Text(HomeCopy.newChat),
              ),
            ],
          ),
          Padding(
            padding: EdgeInsets.symmetric(vertical: p.gap),
            child: TextField(
              controller: search,
              onChanged: (_) => filter(),
              textInputAction: TextInputAction.search,
              decoration: InputDecoration(
                prefixIcon: const Icon(Icons.search_rounded),
                hintText: HomeCopy.search,
                hintMaxLines: 1,
                filled: true,
                fillColor: theme.colorScheme.surfaceContainer,
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(Expressive.large),
                  borderSide: BorderSide.none,
                ),
                suffixIcon: search.text.isEmpty
                    ? null
                    : IconButton(
                        tooltip: HomeCopy.clear,
                        icon: const Icon(Icons.close),
                        onPressed: () {
                          search.clear();
                          filter();
                        },
                      ),
              ),
            ),
          ),
          Expanded(
            child: RepaintBoundary(
              child: ListView.builder(
                controller: scroll,
                // Reserve trailing scroll range only. No keyboard padding on
                // the header, viewport, or rows above the visible anchor.
                padding: EdgeInsets.only(
                  bottom: p.padding + MediaQuery.viewInsetsOf(context).bottom,
                ),
                keyboardDismissBehavior:
                    ScrollViewKeyboardDismissBehavior.onDrag,
                itemCount: rows.isEmpty ? 1 : rows.length,
                itemBuilder: (context, index) {
                  if (rows.isEmpty) {
                    return Padding(
                      padding: EdgeInsets.all(p.padding),
                      child: Center(
                        child: Text(
                          query.isEmpty ? HomeCopy.empty : HomeCopy.noMatch,
                        ),
                      ),
                    );
                  }
                  return Padding(
                    key: ValueKey(rows[index].id),
                    padding: const EdgeInsets.only(bottom: Expressive.gap),
                    child: tile(rows[index], index, rows.length),
                  );
                },
              ),
            ),
          ),
        ],
      ),
    );
  }
}
