package com.kingzcheung.xime.ai

import android.content.Context
import android.content.SharedPreferences
import com.kingzcheung.xime.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 极简对话消息模型（仅内存保存当前会话）。
 */
data class AiChatMessage(
    val id: Long,
    val role: String, // "user" 或 "assistant"
    val content: String,
    val isError: Boolean = false,
)

/**
 * 内置 AI 问答仓库（单例，生命周期独立于面板 UI）。
 *
 * 切回主键盘打字时，网络请求和流式 SSE 解析会在 [scope] 中继续执行；
 * 再次打开面板时通过 StateFlow 即可看到实时更新或已生成的完整回复。
 *
 * 支持多地址自动回退（逗号分隔，如局域网 / IPv6 DDNS / Tailscale / 云端），
 * 并在成功后记住可用线路，减少后续探测延迟。
 */
object AiChatRepository {
    // ======== 配置项：支持单地址或逗号分隔的多地址自动回退 ========
    val BASE_URL: String = BuildConfig.AI_BASE_URL
    val API_KEY: String = BuildConfig.AI_API_KEY
    val MODEL: String = BuildConfig.AI_MODEL
    // ==============================================================

    private const val PREFS_NAME = "cyime_ai_prefs"
    private const val KEY_CUSTOM_BASE_URLS = "custom_base_urls"
    private const val MAX_HISTORY_MESSAGES = 6
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicLong(1L)

    // 单地址默认 15s 连接超时；多地址回退使用更短的 6s 探测超时
    private val singleClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        // SSE 流式回复耗时不固定，关闭读超时避免长回答被中途掐断
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val fallbackClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _messages = MutableStateFlow<List<AiChatMessage>>(emptyList())
    val messages: StateFlow<List<AiChatMessage>> = _messages.asStateFlow()

    private val _isThinking = MutableStateFlow(false)
    val isThinking: StateFlow<Boolean> = _isThinking.asStateFlow()

    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    private val _sessionNumber = MutableStateFlow(1)
    val sessionNumber: StateFlow<Int> = _sessionNumber.asStateFlow()

    private val _customBaseUrls = MutableStateFlow("")
    val customBaseUrls: StateFlow<String> = _customBaseUrls.asStateFlow()

    private val _activeEndpointLabel = MutableStateFlow(shortHostLabel(parseBaseUrls(BASE_URL).firstOrNull().orEmpty()))
    val activeEndpointLabel: StateFlow<String> = _activeEndpointLabel.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var lastSucceededBaseUrl: String? = null

    @Volatile
    private var currentJob: Job? = null

    @Volatile
    private var currentCall: Call? = null

    /**
     * 初始化持久化配置（幂等，可在 PopupActivity 或 AiChatPanel 中调用）。
     */
    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sp
            val saved = sp.getString(KEY_CUSTOM_BASE_URLS, "").orEmpty().trim()
            if (saved.isNotEmpty()) {
                _customBaseUrls.value = saved
                _activeEndpointLabel.value = shortHostLabel(parseBaseUrls(saved).firstOrNull().orEmpty())
            }
        }
    }

    /**
     * 更新自定义接口地址（支持逗号分隔多地址），传空字符串则恢复编译期默认地址。
     */
    fun setCustomBaseUrls(raw: String) {
        val cleaned = raw.trim()
        _customBaseUrls.value = cleaned
        lastSucceededBaseUrl = null
        prefs?.edit()?.putString(KEY_CUSTOM_BASE_URLS, cleaned)?.apply()
        val first = getCandidateBaseUrls().firstOrNull().orEmpty()
        _activeEndpointLabel.value = shortHostLabel(first)
    }

    fun getEffectiveBaseUrlsText(): String {
        return _customBaseUrls.value.ifBlank { BASE_URL }
    }

    fun getCandidateBaseUrls(): List<String> {
        val custom = parseBaseUrls(_customBaseUrls.value)
        val builtIn = parseBaseUrls(BASE_URL)
        val base = if (custom.isNotEmpty()) custom else builtIn
        val preferred = lastSucceededBaseUrl
        return if (preferred != null && preferred in base) {
            listOf(preferred) + base.filter { it != preferred }
        } else {
            base
        }
    }

    fun updateDraft(text: String) {
        _draft.value = text
    }

    fun clearDraft() {
        _draft.value = ""
    }

    /**
     * 新建对话：中止当前请求并清空历史上下文（防止上下文过长），保留草稿方便直接发到新会话。
     */
    fun newConversation() {
        currentCall?.cancel()
        currentCall = null
        currentJob?.cancel()
        currentJob = null
        _isThinking.value = false
        _messages.value = emptyList()
        _sessionNumber.update { it + 1 }
    }

    /**
     * 清空会话并取消当前正在进行的请求。
     */
    fun clearConversation() {
        currentCall?.cancel()
        currentCall = null
        currentJob?.cancel()
        currentJob = null
        _isThinking.value = false
        _messages.value = emptyList()
        _draft.value = ""
    }

    /**
     * 发送当前草稿（或传入文本）到 OpenAI 兼容的 /v1/chat/completions 流式接口。
     */
    fun sendMessage(rawText: String = _draft.value) {
        val text = rawText.trim()
        if (text.isEmpty() || _isThinking.value) return

        val userMsg = AiChatMessage(id = nextId.getAndIncrement(), role = "user", content = text)
        val assistantMsgId = nextId.getAndIncrement()
        val assistantPlaceholder = AiChatMessage(id = assistantMsgId, role = "assistant", content = "")

        val historyToSend = (_messages.value
            .filter { !it.isError && (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() } + userMsg)
            .takeLast(MAX_HISTORY_MESSAGES)

        _draft.value = ""
        _messages.update { it + userMsg + assistantPlaceholder }
        _isThinking.value = true

        currentJob = scope.launch {
            try {
                streamChatCompletionWithFallback(historyToSend, assistantMsgId)
            } catch (e: IOException) {
                if (currentCall?.isCanceled() != true) {
                    markAssistantError(assistantMsgId, "网络错误：${e.message ?: "连接失败"}")
                }
            } catch (e: Exception) {
                markAssistantError(assistantMsgId, "请求失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                currentCall = null
                _isThinking.value = false
            }
        }
    }

    private fun streamChatCompletionWithFallback(history: List<AiChatMessage>, assistantMsgId: Long) {
        val candidates = getCandidateBaseUrls()
        if (candidates.isEmpty()) {
            markAssistantError(assistantMsgId, "未配置有效的 AI 接口地址")
            return
        }

        val httpClient = if (candidates.size > 1) fallbackClient else singleClient
        val payloadStr = buildPayloadJson(history)
        val errors = mutableListOf<String>()

        for ((index, baseUrl) in candidates.withIndex()) {
            val isLast = index == candidates.lastIndex
            val endpoint = buildEndpointUrl(baseUrl)
            val requestBuilder = Request.Builder()
                .url(endpoint)
                .header("Accept", "text/event-stream")
                .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))

            if (API_KEY.isNotBlank() && API_KEY != "YOUR_API_KEY") {
                requestBuilder.header("Authorization", "Bearer $API_KEY")
            }

            val call = httpClient.newCall(requestBuilder.build())
            currentCall = call

            var receivedAnyContent = false
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val errBody = response.body.string().take(160)
                        val msg = "HTTP ${response.code}" + if (errBody.isNotBlank()) "：$errBody" else ""
                        // 网关/服务端临时不可达时尝试下一条备用线路
                        if (!isLast && response.code in listOf(502, 503, 504)) {
                            errors.add("${shortHostLabel(baseUrl)}($msg)")
                            return@use
                        }
                        markAssistantError(assistantMsgId, "接口返回 $msg")
                        return
                    }

                    lastSucceededBaseUrl = baseUrl
                    _activeEndpointLabel.value = shortHostLabel(baseUrl)

                    val reader = BufferedReader(InputStreamReader(response.body.byteStream(), Charsets.UTF_8))
                    while (true) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (!trimmed.startsWith("data:")) continue

                        val data = trimmed.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        if (data.isEmpty()) continue

                        val deltaText = extractDeltaContent(data)
                        if (!deltaText.isNullOrEmpty()) {
                            receivedAnyContent = true
                            appendAssistantDelta(assistantMsgId, deltaText)
                        }
                    }

                    if (!receivedAnyContent) {
                        updateAssistantContentIfEmpty(assistantMsgId, "（未收到回复内容）")
                    }
                    return
                }
            } catch (e: IOException) {
                if (call.isCanceled()) return
                // 若已经开始吐字后中途断流，不再重发以免重复拼接
                if (receivedAnyContent || isLast) {
                    if (errors.isEmpty()) {
                        throw e
                    } else {
                        errors.add("${shortHostLabel(baseUrl)}(${e.message ?: "连接失败"})")
                        markAssistantError(assistantMsgId, "所有线路均连接失败：${errors.joinToString(" -> ")}")
                        return
                    }
                }
                errors.add("${shortHostLabel(baseUrl)}(${e.javaClass.simpleName})")
            }
        }

        if (errors.isNotEmpty()) {
            markAssistantError(assistantMsgId, "所有线路均不可用：${errors.joinToString(" -> ")}")
        }
    }

    private fun buildPayloadJson(history: List<AiChatMessage>): String {
        val payload = JSONObject().apply {
            put("model", MODEL)
            put("stream", true)
            put(
                "messages",
                JSONArray().apply {
                    history.forEach { msg ->
                        put(
                            JSONObject().apply {
                                put("role", msg.role)
                                put("content", msg.content)
                            }
                        )
                    }
                }
            )
        }
        return payload.toString()
    }

    private fun parseBaseUrls(raw: String): List<String> {
        return raw.split(',', ';', '\n')
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
    }

    private fun shortHostLabel(url: String): String {
        if (url.isBlank()) return "未配置"
        return try {
            val uri = URI(url)
            val host = uri.host ?: return url.take(24)
            val port = if (uri.port != -1) ":${uri.port}" else ""
            "$host$port"
        } catch (_: Exception) {
            url.take(24)
        }
    }

    private fun buildEndpointUrl(baseUrl: String): String {
        val cleaned = baseUrl.trim().trimEnd('/')
        return if (cleaned.endsWith("/v1")) {
            "$cleaned/chat/completions"
        } else {
            "$cleaned/v1/chat/completions"
        }
    }

    private fun extractDeltaContent(jsonLine: String): String? {
        return try {
            val obj = JSONObject(jsonLine)
            val choices = obj.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val choice = choices.optJSONObject(0) ?: return null
            val delta = choice.optJSONObject("delta")
            val content = delta?.optString("content", "").orEmpty()
            if (content.isNotEmpty() && content != "null") {
                content
            } else {
                // 兼容非流式单包回退
                choice.optJSONObject("message")?.optString("content", "")?.takeIf { it.isNotEmpty() && it != "null" }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun appendAssistantDelta(assistantMsgId: Long, delta: String) {
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == assistantMsgId) msg.copy(content = msg.content + delta) else msg
            }
        }
    }

    private fun updateAssistantContentIfEmpty(assistantMsgId: Long, fallback: String) {
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == assistantMsgId && msg.content.isEmpty()) msg.copy(content = fallback) else msg
            }
        }
    }

    private fun markAssistantError(assistantMsgId: Long, errorText: String) {
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == assistantMsgId) {
                    val content = if (msg.content.isBlank()) errorText else "${msg.content}\n[$errorText]"
                    msg.copy(content = content, isError = true)
                } else {
                    msg
                }
            }
        }
    }
}
