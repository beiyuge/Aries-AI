package com.ai.phoneagent.home

import android.widget.Toast
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.navigation.compose.rememberNavController
import com.ai.phoneagent.MainOnboardingOverlay
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.navigation.AriesNavGraph
import com.ai.phoneagent.ui.automation.AutomationDialogs
import com.ai.phoneagent.ui.messages.CodeBlockPrefs

@Composable
internal fun MainContent(
    router: HomeRouter,
    prefs: AppPreferencesRepository,
    onboarding: MainOnboardingOverlay,
    voice: HomeVoice,
) {
    val context = LocalContext.current
    val chat = router.chat
    LaunchedEffect(prefs) { prefs.restorePencilAppearanceOnce() }
    LaunchedEffect(router) { router.automation.rejectedRuns.collect(chat::launchFailed) }
    LaunchedEffect(chat) {
        chat.notices.collect {
            router.toast(it.messageId)
            if (it.settings) router.models()
        }
    }
    LaunchedEffect(chat.attachments) {
        chat.attachments.toastEvent.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    val mode by prefs.themeModeFlow.collectAsState("system")
    val style by prefs.themeColorStyleFlow.collectAsState(ThemeColorStyle.DEFAULT.storageKey)
    val amoled by prefs.amoledDarkEnabledFlow.collectAsState(false)
    val scale by prefs.chatFontScaleFlow.collectAsState(1f)
    val family by prefs.chatFontFamilyFlow.collectAsState("default")
    val wrap by prefs.codeAutoWrapFlow.collectAsState(true)
    val numbers by prefs.codeLineNumbersFlow.collectAsState(true)
    val collapse by prefs.codeAutoCollapseFlow.collectAsState(false)
    AriesMaterialTheme(
        themeMode = when (mode.lowercase()) {
            "light" -> ThemeMode.LIGHT
            "dark" -> ThemeMode.DARK
            else -> ThemeMode.SYSTEM
        },
        themeColorStyle = ThemeColorStyle.fromStorage(style),
        amoledDark = amoled,
        fontScale = scale,
        fontFamily = when (family.lowercase()) {
            "sans_serif" -> FontFamily.SansSerif
            "serif" -> FontFamily.Serif
            "monospace" -> FontFamily.Monospace
            else -> FontFamily.Default
        },
    ) {
        AutomationDialogs(router.automation.prompt)
        CompositionLocalProvider(LocalOverscrollFactory provides null) {
            val nav = rememberNavController()
            AriesNavGraph(
                navController = nav,
                onStartNextTask = { router.navigate(com.ai.phoneagent.navigation.Routes.Home.route) },
                homeContent = {
                    if (onboarding.isShowing()) onboarding.Render()
                    else HomeRoute(nav, router, voice, CodeBlockPrefs(autoWrap = wrap, lineNumbers = numbers, autoCollapse = collapse))
                },
            )
            DisposableEffect(nav, router) {
                router.attach(nav)
                onDispose { router.attach(null) }
            }
        }
    }
}
