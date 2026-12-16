/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.ai.phoneagent

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.core.prompt.MainChatPromptRepository
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.home.DownloadMonitor
import com.ai.phoneagent.home.HomeFilePicker
import com.ai.phoneagent.home.HomeRouter
import com.ai.phoneagent.home.HomeVoice
import com.ai.phoneagent.home.MainContent
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.ai.phoneagent.updates.UpdateStartupCoordinator
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.viewmodel.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

class MainActivity : AppCompatActivity() {
    private val preferences by inject<AppPreferencesRepository>()
    private val auth by inject<AutomationDispatchAuthenticator>()
    private val downloader by inject<ModelScopeModelDownloader>()
    private val chat by viewModel<ChatViewModel>()
    private val automation by viewModel<AutomationViewModel>()
    private lateinit var router: HomeRouter
    private lateinit var voice: HomeVoice
    private lateinit var onboarding: MainOnboardingOverlay

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val page = savedInstanceState?.getInt(PAGE, 1) ?: 1
        router = HomeRouter(this, auth, chat, automation, page, HomeFilePicker(this, chat))
        onboarding = MainOnboardingOverlay(this, preferences)
        voice = HomeVoice(this, router)
        lifecycle.addObserver(voice)
        lifecycle.addObserver(DownloadMonitor(this, preferences, downloader))
        automation.attachHostActivity(this)
        chat.load(restore = savedInstanceState != null)
        router.accept(intent)
        setContent { MainContent(router, preferences, onboarding, voice) }

        UpdateStartupCoordinator.silentCheckOnLaunch(this)
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { MainChatPromptRepository.refreshFromRemoteIfNewer(applicationContext) }
        }
    }

    override fun onResume() {
        super.onResume()
        onboarding.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        router.accept(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(PAGE, router.page)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        automation.attachHostActivity(null)
        super.onDestroy()
    }

    private companion object {
        const val PAGE = "aries_main_page"
    }
}
