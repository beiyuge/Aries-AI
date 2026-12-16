package com.ai.phoneagent.net

import com.ai.phoneagent.data.preferences.ChatProfile

internal fun ChatProfile.remoteEndpoint(): String = when {
    aries -> AriesApiClient.ARIES_API_V1_BASE_URL
    !thirdParty -> AutoGlmClient.DEFAULT_BASE_URL
    else -> providerEndpoint(endpoint).orEmpty()
}

internal fun ChatProfile.resolvedModel(images: Boolean = false, automation: Boolean = false) = when {
    !local && !aries && (thirdParty || providerId == "official") -> model.trim()
    else -> ChatModelResolver.resolve(local, aries, thirdParty,
        if (automation) AriesApiClient.ARIES_AUTOMATION_MODEL else selected, model, images)
}

/** 为单次请求解析模型；图像与自动化能力保持显式判断。 */
object ChatModelResolver {
    /** Automation needs a tool-capable default. Preserve an explicitly selected
     * provider, including custom text-only endpoints handled by the adapter. */
    internal fun automation(local: Boolean, aries: Boolean, thirdParty: Boolean, custom: String): String =
        resolve(local, aries, thirdParty, selected = AriesApiClient.ARIES_AUTOMATION_MODEL, custom = custom)

    /**
     * 按优先级解析本次请求应使用的模型：
     * 本地模型 > Aries（有图片用视觉模型，否则用所选/默认）> 第三方自定义 > 默认。
     */
    fun resolve(local: Boolean, aries: Boolean, thirdParty: Boolean, selected: String, custom: String, hasImages: Boolean = false): String = when {
        local -> ModelScopeModelDownloader.QWEN35_MODEL_NAME
        aries && hasImages -> AriesApiClient.ARIES_VISION_MODEL
        aries -> selected.trim().ifBlank { AriesApiClient.ARIES_CHAT_MODEL }
        thirdParty -> custom.trim().ifBlank { AutoGlmClient.DEFAULT_MODEL }
        else -> AutoGlmClient.DEFAULT_MODEL
    }
}
