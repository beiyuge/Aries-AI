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
package com.ai.phoneagent.di

import com.ai.phoneagent.AppState
import com.ai.phoneagent.core.automation.ActivityAutomationInstructionGateway
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.core.automation.AutomationInstructionGateway
import com.ai.phoneagent.core.tools.AppPackageManager
import com.ai.phoneagent.vdiso.ShizukuVirtualDisplayEngine
import com.ai.phoneagent.input.InputHelper
import com.ai.phoneagent.AutomationLiveNotification
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.net.AriesOidcAuthManager
import com.ai.phoneagent.net.LocalMnnInferenceEngine
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.ai.phoneagent.telemetry.TelemetryHeartbeatManager
import com.ai.phoneagent.updates.ReleaseRepository
import org.koin.android.ext.koin.androidApplication
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val appModule = module {

    // AppState 是 Kotlin object（单例）；绑定后 Koin 注入的代码即可解析它。
    single { AppState }
    single { AriesOidcAuthManager(androidApplication(), get()) }
    single { TelemetryHeartbeatManager(androidApplication(), get(), get(), get()) }

    // ReleaseRepository — 拉取 GitHub 发布元数据用于应用内更新。
    // 构造参数（owner/repo）默认取 UpdateConfig.REPO_OWNER/REPO_NAME。
    single { ReleaseRepository() }

    single { ShizukuVirtualDisplayEngine() }
    single { InputHelper() }

    single { AppPackageManager() }

    single { LocalMnnInferenceEngine(get()) }

    single { ModelScopeModelDownloader() }

    // 用进程级 token 守护自动化分发入口。
    single { AutomationDispatchAuthenticator() }

    single { ActivityAutomationInstructionGateway(get()) }
    single<AutomationInstructionGateway> { get<ActivityAutomationInstructionGateway>() }

    single { AutomationLiveNotification(androidContext()) }
    single { AutomationOverlay(get()) }
    single { ScreenshotOverlayGuard(get()) }
    single { AutomationRuntime(androidContext(), get(), get(), get(), get(), get(), get()) }
}
