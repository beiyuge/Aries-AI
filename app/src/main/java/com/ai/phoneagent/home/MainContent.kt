package com.ai.phoneagent.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ai.phoneagent.MainOnboardingOverlay
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.navigation.AriesNavGraph
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.automation.AutomationDialogs
import com.ai.phoneagent.ui.flutter.LocalReadingStyle
import com.ai.phoneagent.ui.flutter.ReadingStyle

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
        CompositionLocalProvider(
            LocalOverscrollFactory provides null,
            LocalReadingStyle provides ReadingStyle(scale, family),
        ) {
            val nav = rememberNavController()
            val entry by nav.currentBackStackEntryAsState()
            val prompt = router.automation.prompt
            val inline = prompt?.takeIf {
                entry?.destination?.route == Routes.Home.route && router.page == 1 &&
                    !onboarding.isShowing() && chat.book != null
            }
            AriesNavGraph(
                navController = nav,
                onStartNextTask = { router.navigate(Routes.Home.route) },
                homeContent = {
                    if (onboarding.isShowing()) onboarding.Render()
                    else HomeRoute(nav, router, voice, inline, MessageStyle(wrap, numbers, collapse))
                },
            )
            // External launches can arrive during onboarding or above another route.
            // Only one renderer can own the prompt. On home, reuse the existing Flutter window.
            if (inline != null) BackHandler { inline.dismiss() }
            else AutomationDialogs(prompt)
            DisposableEffect(nav, router) {
                router.attach(nav)
                onDispose { router.attach(null) }
            }
        }
    }
}
