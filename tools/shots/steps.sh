warm
# --- Onboarding ---
reset; launch
shot onboarding_1_welcome 3
tap "继续"; shot onboarding_2_agreement
tap "我已阅读"; shot onboarding_2_agreement_checked 1
tap "下一步"; shot onboarding_3_permission
tap "稍后再说"; shot home_chat 3
CUR_TAB="主页"
tap "任务模式" && { shot chat_task_mode_on 1; tap "任务模式"; }
ts chat_attachments "附件"
ts chat_input_focused "让 Aries AI 帮你操作手机"
# --- History page ---
CUR_TAB="历史对话"; tap "历史对话"; shot history
# --- Settings ---
CUR_TAB="设置"; tap "设置"; shot settings 2
ts settings_account "Aries 账户"
if tap "外观设置"; then shot appearance
  for L in "主题模式" "配色系统" "字体及字号" "消息显示样式"; do ts "appearance__$L" "$L"; done
  back; fi
tap "设置"
if tap "模型与 API"; then shot model_api
  for m in "第三方兼容 API"; do
    tapany "智谱官方 API" "第三方兼容 API" "本地模型优先" "Aries 托管 API"; shot "model_api_menu_before_$m" 1
    tap "$m" && { shot "model_api_$m"; scrolld; shot "model_api_${m}_scrolled" 1; }
  done
  back; ensure
fi
tap "设置"
if tap "关于与帮助"; then shot about
  ts about__check_update "检查更新"
  for L in "更新日志" "用户协议与隐私政策" "开源许可声明"; do
    tap "$L" || { scrolld; tap "$L"; } || continue
    shot "about__$L"; scrolld; shot "about__${L}_scrolled" 1; back
  done
  back; fi
tap "设置"
ts settings_exec_mode "执行模式"
ts settings_auto_confirm "自动确认普通任务"
ts settings_accessibility "无障碍"
tap "设置"
if tap "打开自动化控制中心"; then shot automation_center; back; fi
