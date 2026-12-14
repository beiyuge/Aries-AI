if [ "$MODE" = light ]; then reset; launch; sleep 60; dump; adb shell am force-stop $PKG; fi
# --- Onboarding ---
reset; launch
shot onboarding_1_welcome 3
tap "继续"; shot onboarding_2_agreement
tap "我已阅读"; shot onboarding_2_agreement_checked 1
tap "下一步"; shot onboarding_3_permission
tap "稍后再说"; shot home_chat 3
# --- Chat page controls ---
ts chat_task_mode_on "任务模式"; tap "任务模式"
ts chat_model_picker "glm-4.6v-flash"
ts chat_attachments "附件"
ts chat_input_focused "让 Aries AI 帮你操作手机"
# --- History page ---
tap "历史对话"; shot history; explore history
# --- Settings ---
tap "设置"; shot settings 2
ts settings_account "Aries 账户"
if tap "外观设置"; then shot appearance; explore appearance; back; ensure; fi
tap "设置"
if tap "模型与 API"; then shot model_api
  for m in "第三方兼容 API" "本地模型优先" "Aries 托管 API"; do
    tapany "智谱官方 API" "第三方兼容 API" "本地模型优先" "Aries 托管 API"; shot "model_api_menu_before_$m" 1
    tap "$m" && { shot "model_api_$m"; scrolld; shot "model_api_${m}_scrolled" 1; }
  done
  back; ensure
fi
tap "设置"
if tap "关于与帮助"; then shot about; explore about; scrolld; shot about_scrolled 1; explore about_scrolled; back; ensure; fi
tap "设置"
ts settings_exec_mode "执行模式"
ts settings_auto_confirm "自动确认普通任务"
ts settings_accessibility "无障碍"
tap "设置"
if tap "打开自动化控制中心"; then shot automation_center; explore automation_center; scrolld; shot automation_center_scrolled 1; back; ensure; fi
