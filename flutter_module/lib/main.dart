import 'package:flutter/material.dart';
import 'features/automation/panel.dart';
import 'features/automation/tasks.dart';
import 'features/home/home.dart';
import 'features/guides/guides.dart';
import 'features/settings/settings.dart';

export 'features/automation/tasks.dart' show AriesTasks;

void main() => runApp(const AriesTasks());

@pragma('vm:entry-point')
void automationPanelMain() => runApp(const AutomationPanel());

@pragma('vm:entry-point')
void homeMain() => runApp(const AriesHome());

@pragma('vm:entry-point')
void settingsMain() => runApp(const AriesSettings());

@pragma('vm:entry-point')
void guidesMain() => runApp(const AriesGuides());
