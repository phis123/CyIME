package com.kingzcheung.xime.ai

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
 */
object AiChatRepository {
    // ======== 配置项：修改此处即可接入自定义 OpenAI 兼容接口（如局域网 / Tailscale / DeepSeek API） ========
    val BASE_URL: String = BuildConfig.AI_BASE_URL
    val API_KEY: String = BuildConfig.AI_API_KEY
    val MODEL: String = BuildConfig.AI_MODEL
    // ======================================================================================================

    private const val MAX_HISTORY_MESSAGES = 6
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicLong(1L)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        // SSE 流式回复耗时不固定，关闭读超时避免长回答被中途掐断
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

    @Volatile
    private var currentJob: Job? = null

    @Volatile
    private var currentCall: Call? = null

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
                streamChatCompletion(historyToSend, assistantMsgId)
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

    private fun streamChatCompletion(history: List<AiChatMessage>, assistantMsgId: Long) {
        val endpoint = buildEndpointUrl(BASE_URL)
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

        val requestBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (API_KEY.isNotBlank() && API_KEY != "YOUR_API_KEY") {
            requestBuilder.header("Authorization", "Bearer $API_KEY")
        }

        val call = client.newCall(requestBuilder.build())
        currentCall = call

        call.execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body.string().take(200)
                markAssistantError(
                    assistantMsgId,
                    "接口返回 HTTP ${response.code}" + if (errBody.isNotBlank()) "：$errBody" else ""
                )
                return
            }

            val reader = BufferedReader(InputStreamReader(response.body.byteStream(), Charsets.UTF_8))
            var receivedAnyContent = false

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
