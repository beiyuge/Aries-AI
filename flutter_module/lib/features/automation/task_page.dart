import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../../core/task_api.g.dart';
import '../../design_system/aries_theme.dart';

const _status = {
  'RUNNING': '正在执行',
  'PAUSE_REQUESTED': '正在暂停',
  'PAUSED': '已暂停',
  'WAITING_INPUT': '需要补充信息',
  'WAITING_CONFIRM': '等待你的确认',
  'TAKE_OVER': '需要手动操作',
  'VERIFY': '请核实操作结果',
  'SUCCEEDED': '任务已完成',
  'MODEL_REPORTED_COMPLETE': '模型报告已完成',
  'FAILED': '执行失败',
  'CANCELLED': '已停止',
  'STOP': '已超时',
  'INTERRUPTED': '任务已中断',
  'UNAVAILABLE': '找不到本次任务',
};
const _terminal = {
  'SUCCEEDED',
  'MODEL_REPORTED_COMPLETE',
  'FAILED',
  'CANCELLED',
  'STOP',
  'INTERRUPTED',
  'UNAVAILABLE',
};
const _modes = {
  'ACCESSIBILITY': '无障碍',
  'SHIZUKU': 'Shizuku 主屏',
  'VIRTUAL': '后台虚拟屏',
};
const _levels = {'CAUTIOUS': '谨慎', 'BALANCED': '均衡', 'CONVENIENT': '便捷'};

typedef SendCommand =
    Future<bool> Function(TaskFrame frame, TaskCommand command, String text);

class TaskPage extends StatefulWidget {
  const TaskPage({
    required this.frame,
    required this.palette,
    required this.send,
    super.key,
  });
  final TaskFrame frame;
  final TaskPalette palette;
  final SendCommand send;
  @override
  State<TaskPage> createState() => _TaskPageState();
}

class _TaskPageState extends State<TaskPage> {
  final input = TextEditingController();
  bool sending = false;
  bool? showLog;
  TaskFrame get frame => widget.frame;
  bool get done => _terminal.contains(frame.status);
  bool get waiting => frame.promptId > 0 && !done;
  double get gap => widget.palette.gap;
  double get pad => widget.palette.padding;

  @override
  void didUpdateWidget(TaskPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.frame.promptId != frame.promptId) input.clear();
    if (_terminal.contains(oldWidget.frame.status) != done) showLog = null;
  }

  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  Future<void> send(TaskCommand command) async {
    if (sending && command != TaskCommand.back) return;
    final text =
        command == TaskCommand.answer && frame.status == 'WAITING_INPUT'
        ? input.text.trim()
        : '';
    if (frame.status == 'WAITING_INPUT' &&
        command == TaskCommand.answer &&
        text.isEmpty) {
      return;
    }
    setState(() => sending = true);
    try {
      final ok = await widget.send(frame, command, text);
      if (!ok && mounted) {
        ScaffoldMessenger.of(
          context,
        ).showSnackBar(const SnackBar(content: Text('任务状态已更新，请重新查看')));
      }
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final status = frame.status;
    final isError = {'FAILED', 'STOP', 'INTERRUPTED'}.contains(status);
    final accent = isError ? colors.error : colors.primary;
    final title = _status[status] ?? '等待连接';
    final show = showLog ?? !done;
    final start = DateTime.fromMillisecondsSinceEpoch(
      frame.startedAt,
    ).toLocal();
    final time = MaterialLocalizations.of(context).formatTimeOfDay(
      TimeOfDay.fromDateTime(start),
      alwaysUse24HourFormat: true,
    );
    final details = [
      if (_modes[frame.mode] != null) _modes[frame.mode]!,
      if (_levels[frame.level] != null) '${_levels[frame.level]}策略',
      if (frame.startedAt > 0) '$time 开始',
    ];
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) unawaited(send(TaskCommand.back));
      },
      child: Scaffold(
        appBar: AppBar(
          leading: IconButton(
            tooltip: '返回',
            onPressed: () => send(TaskCommand.back),
            icon: const Icon(Icons.arrow_back_rounded),
          ),
          title: Text(
            done ? '任务结果' : '任务详情',
            style: theme.textTheme.titleMedium,
          ),
        ),
        body: SafeArea(
          top: false,
          child: ListView(
            padding: EdgeInsets.all(pad),
            children: [
              if (frame.goal.isNotEmpty) ...[
                Text(
                  '任务目标',
                  style: theme.textTheme.labelLarge?.copyWith(
                    color: colors.onSurfaceVariant,
                  ),
                ),
                SizedBox(height: gap),
                Text(
                  frame.goal,
                  style: theme.textTheme.headlineSmall?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
                SizedBox(height: pad),
              ],
              DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [
                      Color.alphaBlend(
                        accent.withValues(alpha: .07),
                        colors.surface,
                      ),
                      colors.surfaceContainer,
                    ],
                  ),
                  border: Border.all(color: colors.outlineVariant),
                  borderRadius: BorderRadius.circular(widget.palette.radius),
                ),
                child: Padding(
                  padding: EdgeInsets.all(pad),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(
                            waiting
                                ? Icons.pan_tool_alt_outlined
                                : isError
                                ? Icons.error_outline
                                : status == 'SUCCEEDED'
                                ? Icons.check_circle_outline
                                : status == 'PAUSED'
                                ? Icons.pause_circle_outline
                                : done
                                ? Icons.info_outline
                                : Icons.auto_awesome_outlined,
                            color: accent,
                          ),
                          SizedBox(width: gap),
                          Expanded(
                            child: Semantics(
                              liveRegion: true,
                              child: Text(
                                title,
                                style: theme.textTheme.titleMedium?.copyWith(
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                          ),
                          Text(
                            '${frame.steps} 步',
                            style: theme.textTheme.labelLarge,
                          ),
                        ],
                      ),
                      if (details.isNotEmpty) ...[
                        SizedBox(height: gap),
                        Text(
                          details.join(' · '),
                          style: theme.textTheme.bodySmall?.copyWith(
                            color: legible(
                              colors.onSurfaceVariant,
                              colors.surfaceContainer,
                            ),
                          ),
                        ),
                      ],
                      if (frame.message.isNotEmpty) ...[
                        SizedBox(height: pad),
                        Text(frame.message, style: theme.textTheme.bodyLarge),
                      ],
                      if (status == 'MODEL_REPORTED_COMPLETE') ...[
                        SizedBox(height: gap),
                        const Text('请在目标应用中核实实际结果。'),
                      ],
                      if (status == 'RUNNING') ...[
                        SizedBox(height: pad),
                        const LinearProgressIndicator(),
                      ],
                      if (status == 'WAITING_INPUT') ...[
                        SizedBox(height: pad),
                        TextField(
                          controller: input,
                          maxLength: 1024,
                          minLines: 1,
                          maxLines: 4,
                          decoration: const InputDecoration(
                            labelText: '你的回答',
                            helperText: '请勿填写密码或验证码',
                            border: OutlineInputBorder(),
                          ),
                          onChanged: (_) => setState(() {}),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
              if (frame.log.isNotEmpty) ...[
                SizedBox(height: pad),
                Row(
                  children: [
                    Expanded(
                      child: Text('执行记录', style: theme.textTheme.titleMedium),
                    ),
                    if (show)
                      IconButton(
                        icon: const Icon(Icons.copy_outlined),
                        tooltip: '复制记录',
                        onPressed: () async {
                          await Clipboard.setData(
                            ClipboardData(text: frame.log),
                          );
                          if (context.mounted) {
                            ScaffoldMessenger.of(context).showSnackBar(
                              const SnackBar(content: Text('已复制执行记录')),
                            );
                          }
                        },
                      ),
                    TextButton(
                      onPressed: () => setState(() => showLog = !show),
                      child: Text(show ? '收起' : '展开'),
                    ),
                  ],
                ),
                if (show)
                  SelectionArea(
                    child: Text(
                      frame.log,
                      style: theme.textTheme.bodyMedium?.copyWith(height: 1.75),
                    ),
                  ),
              ],
            ],
          ),
        ),
        bottomNavigationBar: SafeArea(
          top: false,
          child: Padding(padding: EdgeInsets.all(pad), child: controls(colors)),
        ),
      ),
    );
  }

  Widget controls(ColorScheme colors) {
    final status = frame.status;
    if (done) {
      return FilledButton(
        onPressed: sending ? null : () => send(TaskCommand.next),
        child: const Text('开始新任务'),
      );
    }
    final paused = status == 'PAUSED' || status == 'PAUSE_REQUESTED';
    final label = switch (status) {
      'WAITING_INPUT' => '提交回答',
      'WAITING_CONFIRM' => '仅允许本次',
      'TAKE_OVER' => '已处理，继续',
      'VERIFY' => '已核实，继续',
      _ => paused ? '继续' : '暂停',
    };
    final disabled =
        sending || (status == 'WAITING_INPUT' && input.text.trim().isEmpty);
    return Row(
      children: [
        Expanded(
          child: OutlinedButton(
            style: OutlinedButton.styleFrom(foregroundColor: colors.error),
            onPressed: sending
                ? null
                : () => send(waiting ? TaskCommand.reject : TaskCommand.cancel),
            child: Text(waiting ? '拒绝并停止' : '停止任务'),
          ),
        ),
        SizedBox(width: gap),
        Expanded(
          child: FilledButton(
            onPressed: disabled
                ? null
                : () => send(
                    waiting
                        ? TaskCommand.answer
                        : paused
                        ? TaskCommand.resume
                        : TaskCommand.pause,
                  ),
            child: Text(label),
          ),
        ),
      ],
    );
  }
}
