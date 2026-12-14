# --- Onboarding (fresh install) ---
reset; launch
shot onboarding_welcome 3
tapany "继续"; shot onboarding_agreement
tapany "我已阅读" "已阅读" "同意" "阅读并同意"; shot onboarding_agreement_checked 1
tapany "下一步"; shot onboarding_permission
tapany "稍后再说"; shot home_chat 3
# --- Home pager pages ---
swiper; shot home_page0
swipel; swipel; shot home_page2_settings
scrolld; shot home_page2_settings_scrolled 1
# settings subpages
for t in "外观设置" "模型与 API" "模型" "自动化" "关于"; do
  if tap "$t"; then shot "settings_$t"; scrolld; shot "settings_${t}_scrolled" 1; back; fi
done
tapany "尚未登录 Aries 账号" "账户" "账号"; shot settings_account; back
# drawer from chat page
swiper; shot back_to_chat 1
tapany "历史" "打开抽屉" "菜单"; shot drawer; back
