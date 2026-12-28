package com.ai.phoneagent.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** 复用单点登录会话管理 Aries API 模型和令牌。 */
class AriesApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    // ─── 数据模型 ────────────────────────────────────────────────────────────

    /** API Token 获取结果。 */
    data class TokenResult(
        val success: Boolean,
        val apiKey: String = "",
        val tokenId: Int = 0,
        val message: String = "",
    )

    /** Token 列表项摘要。 */
    private data class TokenSummary(
        val id: Int,
        val name: String,
    )

    // ─── Session 管理 ────────────────────────────────────────────────────────

    /** 规范化 Cookie 头：去重、剔除属性字段，仅保留 name=value。 */
    internal fun normalizeCookieHeader(cookieHeader: String): String {
        if (cookieHeader.isBlank()) return ""
        val normalizedCookies = linkedMapOf<String, Pair<String, String>>()
        cookieHeader.split(';').forEach { segment ->
            val token = segment.trim()
            if (token.isBlank()) return@forEach
            val separatorIndex = token.indexOf('=')
            if (separatorIndex <= 0) return@forEach
            val name = token.substring(0, separatorIndex).trim()
            val lowerName = name.lowercase()
            if (lowerName in COOKIE_ATTRIBUTE_NAMES) return@forEach
            val value = token.substring(separatorIndex + 1).trim()
            if (value.isBlank()) return@forEach
            normalizedCookies[lowerName] = name to value
        }
        return normalizedCookies.values.joinToString("; ") { (name, value) -> "$name=$value" }
    }

    /** 构建在请求缺少 Cookie 时自动附带指定 Cookie 头的客户端。 */
    private fun buildCookieHeaderClient(cookieHeader: String): OkHttpClient {
        val normalizedCookieHeader = normalizeCookieHeader(cookieHeader)
        return client.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val updatedRequest =
                    request.newBuilder()
                        .apply {
                            if (request.header("Cookie").isNullOrBlank() && normalizedCookieHeader.isNotBlank()) {
                                header("Cookie", normalizedCookieHeader)
                            }
                        }.build()
                chain.proceed(updatedRequest)
            }.build()
    }

    // ─── 接口实现 ────────────────────────────────────────────────────────────

    /** 使用用户 access token 获取或创建 API Token；userId 无效时会先查询当前用户。 */
    suspend fun getOrCreateAriesTokenWithUserAccessToken(
        userAccessToken: String,
        userId: Int,
    ): TokenResult =
        withContext(Dispatchers.IO) {
            val token = userAccessToken.trim()
            if (token.isBlank()) {
                return@withContext TokenResult(success = false, message = "Aries API 用户登录 token 为空")
            }
            val resolvedUserId =
                if (userId > 0) {
                    userId
                } else {
                    fetchCurrentUserId(client, token).getOrDefault(0)
                }
            getOrCreateAriesToken(
                client = client,
                userId = resolvedUserId,
                userAccessToken = token,
            )
        }

    /** 使用已携带鉴权信息的客户端获取或创建 API Token。 */
    suspend fun getOrCreateAriesTokenWithAuthenticatedClient(
        client: OkHttpClient,
        userId: Int,
    ): TokenResult =
        withContext(Dispatchers.IO) {
            getOrCreateAriesToken(
                client = client,
                userId = userId,
            )
        }

    /** 使用站点登录会话 Cookie 获取或创建 API Token。 */
    suspend fun getOrCreateAriesTokenWithSessionCookie(
        cookieHeader: String,
        userId: Int,
    ): TokenResult =
        withContext(Dispatchers.IO) {
            val normalizedCookieHeader = normalizeCookieHeader(cookieHeader)
            if (normalizedCookieHeader.isBlank()) {
                return@withContext TokenResult(success = false, message = "Aries API 登录会话 Cookie 为空")
            }
            val client = buildCookieHeaderClient(normalizedCookieHeader)
            val currentUserIdResult =
                if (userId > 0) {
                    Result.success(userId)
                } else {
                    fetchCurrentUserId(client)
                }
            val resolvedUserId = currentUserIdResult.getOrDefault(0)
            val tokenResult = getOrCreateAriesToken(
                client = client,
                userId = resolvedUserId,
            )
            val currentUserError = currentUserIdResult.exceptionOrNull()?.message?.trim().orEmpty()
            if (tokenResult.success) {
                return@withContext tokenResult
            }
            if (resolvedUserId <= 0 && currentUserError.isNotBlank()) {
                return@withContext tokenResult.copy(
                    message = "Aries API 登录会话存在，但无法解析当前用户: $currentUserError；${tokenResult.message}",
                )
            }
            tokenResult
        }

    // ─── 私有步骤 ────────────────────────────────────────────────────────────

    /** 查找已有 Token，存在则取回其 Key，否则新建。 */
    private fun getOrCreateAriesToken(
        client: OkHttpClient,
        userId: Int,
        userAccessToken: String = "",
    ): TokenResult {
        val existingToken = findTokenByName(client, userId, ARIES_TOKEN_NAME, userAccessToken)
            .getOrElse { return TokenResult(success = false, message = it.message.orEmpty()) }
        existingToken?.let { return fetchTokenKeyById(client, userId, it.id, userAccessToken) }
        return createToken(client, userId, userAccessToken)
    }

    /** 通过 /api/user/self 查询当前登录用户 ID。 */
    private fun fetchCurrentUserId(client: OkHttpClient, userAccessToken: String = ""): Result<Int> {
        val request = Request.Builder()
            .url("$BASE_URL/api/user/self")
            .get()
            .apply {
                if (userAccessToken.isNotBlank()) {
                    addHeader("Authorization", "Bearer $userAccessToken")
                }
            }.build()
        return try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val obj = json.parseToJsonElement(raw).jsonObject
                if (!isSuccessResponse(obj)) {
                    return Result.failure(Exception(obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()))
                }
                val id = obj["data"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                if (id > 0) {
                    Result.success(id)
                } else {
                    Result.failure(Exception("当前用户信息缺少 id (HTTP ${response.code})"))
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("当前用户信息读取失败: ${e.message?.trim()}"))
        }
    }

    /** 在 Token 列表中按名称查找匹配项。 */
    private fun findTokenByName(
        client: OkHttpClient,
        userId: Int,
        tokenName: String,
        userAccessToken: String = "",
    ): Result<TokenSummary?> {
        val request = Request.Builder()
            .url("$BASE_URL/api/token/?p=1&size=100&page_size=100")
            .get()
            .apply {
                if (userAccessToken.isNotBlank()) addHeader("Authorization", "Bearer $userAccessToken")
                if (userId > 0) addHeader("New-Api-User", userId.toString())
            }
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                parseTokenListResponse(raw, response.code)
                    .map { tokens -> tokens.firstOrNull { it.name == tokenName } }
            }
        } catch (e: Exception) {
            Result.failure(Exception("Token 列表查询失败: ${e.message?.trim()}"))
        }
    }

    /** 创建一个无限额度、永不过期的 API Token。 */
    private fun createToken(
        client: OkHttpClient,
        userId: Int,
        userAccessToken: String = "",
    ): TokenResult {
        val body = buildJsonObject {
            put("name", ARIES_TOKEN_NAME)
            put("remain_quota", 0)
            put("unlimited_quota", true)
            put("expired_time", -1)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)

        val request = Request.Builder()
            .url("$BASE_URL/api/token/")
            .post(body)
            .addHeader("Content-Type", "application/json")
            .apply {
                if (userAccessToken.isNotBlank()) addHeader("Authorization", "Bearer $userAccessToken")
                if (userId > 0) addHeader("New-Api-User", userId.toString())
            }
            .build()

        return try {
            val raw: String
            val code: Int
            client.newCall(request).execute().use { response ->
                code = response.code
                raw = response.body?.string().orEmpty()
            }
            val result = parseTokenResponse(raw, code)
            when {
                result.success -> result
                result.tokenId > 0 -> fetchTokenKeyById(client, userId, result.tokenId, userAccessToken)
                isSuccessResponse(raw) -> fetchCreatedTokenKeyByName(client, userId, ARIES_TOKEN_NAME, userAccessToken)
                else -> result
            }
        } catch (e: Exception) {
            TokenResult(success = false, message = e.message?.trim().orEmpty().ifBlank { "Token 创建失败" })
        }
    }

    /** 创建响应未直接返回 Key 时，按名称回查并取回 Key。 */
    private fun fetchCreatedTokenKeyByName(
        client: OkHttpClient,
        userId: Int,
        tokenName: String,
        userAccessToken: String = "",
    ): TokenResult {
        val token = findTokenByName(client, userId, tokenName, userAccessToken)
            .getOrElse { return TokenResult(success = false, message = it.message.orEmpty()) }
        return if (token != null) {
            fetchTokenKeyById(client, userId, token.id, userAccessToken)
        } else {
            TokenResult(success = false, message = "Token 已创建，但未能在列表中找到对应 ID")
        }
    }

    /** 按 Token ID 取回其 API Key。 */
    private fun fetchTokenKeyById(
        client: OkHttpClient,
        userId: Int,
        tokenId: Int,
        userAccessToken: String = "",
    ): TokenResult {
        val request = Request.Builder()
            .url("$BASE_URL/api/token/$tokenId/key")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .apply {
                if (userAccessToken.isNotBlank()) addHeader("Authorization", "Bearer $userAccessToken")
                if (userId > 0) addHeader("New-Api-User", userId.toString())
            }
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                parseTokenKeyResponse(raw, response.code, tokenId)
            }
        } catch (e: Exception) {
            TokenResult(success = false, message = "Token Key 查询失败: ${e.message?.trim()}")
        }
    }

    /** 解析 Token 列表响应为摘要列表。 */
    private fun parseTokenListResponse(raw: String, code: Int): Result<List<TokenSummary>> {
        if (raw.isBlank()) return Result.failure(Exception("Token 列表响应为空 (HTTP $code)"))
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            if (!isSuccessResponse(obj)) {
                val message = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                return Result.failure(Exception(message.ifBlank { "Token 列表查询失败 (HTTP $code)" }))
            }
            val dataObj = obj["data"]?.jsonObject
                ?: return Result.failure(Exception("Token 列表响应中无 data 字段"))
            val items = dataObj["items"]?.jsonArray
                ?: return Result.failure(Exception("Token 列表响应中无 items 字段"))
            val tokens = items.mapNotNull { element ->
                val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                val id = item["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
                val name = item["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                TokenSummary(id = id, name = name)
            }
            Result.success(tokens)
        } catch (e: Exception) {
            Result.failure(Exception("Token 列表解析失败: ${e.message?.trim()} body=$raw"))
        }
    }

    /** 解析 Token Key 响应，兼容 data.key 与顶层 key 两种结构。 */
    private fun parseTokenKeyResponse(raw: String, code: Int, tokenId: Int): TokenResult {
        if (raw.isBlank()) return TokenResult(success = false, message = "Token Key 响应为空 (HTTP $code)")
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val message = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dataObj = obj["data"]?.jsonObject
            val key = dataObj?.get("key")?.jsonPrimitive?.contentOrNull
                ?: obj["key"]?.jsonPrimitive?.contentOrNull
                ?: ""
            if (isSuccessResponse(obj) && key.isNotBlank()) {
                TokenResult(success = true, apiKey = key, tokenId = tokenId, message = message)
            } else {
                TokenResult(
                    success = false,
                    tokenId = tokenId,
                    message = message.ifBlank { "Token Key 查询失败 (HTTP $code) body=$raw" },
                )
            }
        } catch (e: Exception) {
            TokenResult(success = false, tokenId = tokenId, message = "Token Key 响应解析失败: ${e.message?.trim()} body=$raw")
        }
    }

    /**
     * 解析创建 Token 的响应。
     *
     * data 可能是含 key 的对象，也可能只是整数 ID（此时需上层回查 Key）。
     */
    private fun parseTokenResponse(raw: String, code: Int): TokenResult {
        if (raw.isBlank()) return TokenResult(success = false, message = "响应为空 (HTTP $code)")
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            // 兼容 JSON boolean 和 JSON string 两种 success 格式
            val success = isSuccessResponse(obj)
            val message = obj["message"]?.jsonPrimitive?.content.orEmpty()
            // data 可能是 object（含 key 字段）或 integer（仅 token ID）
            val dataElement = obj["data"]
            val dataObj = runCatching { dataElement?.jsonObject }.getOrNull()
            val dataId = if (dataObj == null) {
                runCatching { dataElement?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull() ?: 0
            } else 0
            val key = dataObj?.get("key")?.jsonPrimitive?.content.orEmpty()
            val tokenId = dataObj?.get("id")?.jsonPrimitive?.content?.toIntOrNull() ?: dataId
            when {
                success && key.isNotBlank() ->
                    TokenResult(success = true, apiKey = key, tokenId = tokenId, message = message)
                success && tokenId > 0 ->
                    // data 是 integer ID，需上层补充 GET 拉取 key
                    TokenResult(success = false, apiKey = "", tokenId = tokenId, message = message)
                else ->
                    TokenResult(
                        success = false,
                        message = message.ifBlank { "Token 创建失败 (HTTP $code) body=$raw" },
                    )
            }
        } catch (e: Exception) {
            TokenResult(success = false, message = "响应解析失败: ${e.message?.trim()} body=$raw")
        }
    }

    /** 解析原始 JSON 判断是否为成功响应。 */
    private fun isSuccessResponse(raw: String): Boolean =
        runCatching { isSuccessResponse(json.parseToJsonElement(raw).jsonObject) }.getOrDefault(false)

    /** 兼容布尔与字符串两种 success 字段形态。 */
    private fun isSuccessResponse(obj: JsonObject): Boolean {
        val successPrimitive = obj["success"]?.jsonPrimitive
        return successPrimitive?.booleanOrNull
            ?: successPrimitive?.contentOrNull?.equals("true", ignoreCase = true)
            ?: false
    }

    companion object {
        /** 站点根地址。 */
        const val BASE_URL = "https://api.aries.org.cn"

        /** OpenAI 兼容接口前缀。 */
        const val ARIES_API_V1_BASE_URL = "https://api.aries.org.cn/v1"

        /** 默认对话模型。 */
        const val ARIES_CHAT_MODEL = "星环"

        /** 视觉/多模态模型。 */
        const val ARIES_VISION_MODEL = "星环 Pro"

        /** 自动化场景模型。 */
        const val ARIES_AUTOMATION_MODEL = "GUI"

        /** 自动创建的 Token 名称。 */
        private const val ARIES_TOKEN_NAME = "Ariesphone"
        private val COOKIE_ATTRIBUTE_NAMES =
            setOf(
                "comment",
                "commenturl",
                "domain",
                "expires",
                "httponly",
                "max-age",
                "partitioned",
                "path",
                "priority",
                "samesite",
                "secure",
                "version",
            )

    }
}
