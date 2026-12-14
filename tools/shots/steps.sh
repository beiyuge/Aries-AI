# warmup (first cold start on fresh emulator ANRs)
if [ "$MODE" = light ]; then reset; launch; sleep 60; dump; adb shell am force-stop $PKG; fi
# --- Onboarding ---
reset; launch
shot onboarding_1_welcome 3
tap "继续"; shot onboarding_2_agreement
tap "我已阅读"; shot onboarding_2_agreement_checked 1
tap "下一步"; shot onboarding_3_permission
tap "稍后再说"; shot home_chat 3
# --- Chat page controls ---
tap "任务模式" && { shot chat_task_mode; back; }
tap "glm-4.6v-flash" && { shot chat_model_picker; back; }
tap "附件" && { shot chat_attachments; back; }
tap "让 Aries AI 帮你操作手机" && { shot chat_input_focused; back; }
# --- History page ---
tap "历史对话"; shot history
# --- Settings ---
tap "设置"; shot settings 2
tap "Aries 账户" && { shot settings_account; scrolld; shot settings_account_scrolled 1; back; }
if tap "外观设置"; then shot appearance; explore appearance; scrolld; shot appearance_scrolled 1; back; fi
if tap "模型与 API"; then shot model_api
  for m in "第三方兼容 API" "本地模型优先" "Aries 托管 API"; do
    tap "智谱官方 API" || tap "选择接入方式"; shot model_api_mode_menu 1
    tap "$m" && { shot "model_api_$m"; scrolld; shot "model_api_${m}_scrolled" 1; }
  done
  back
fi
if tap "关于与帮助"; then shot about; explore about; scrolld; shot about_scrolled 1; explore about_scrolled; back; fi
tap "设置"
tap "执行模式" && { shot settings_exec_mode; back; }
tap "自动确认普通任务" && { shot settings_auto_confirm; back; }
tap "设置"
if tap "打开自动化控制中心"; then shot automation_center; scrolld; shot automation_center_scrolled 1; back; fi
