package com.moyue.reader.ai

import android.content.Context
import com.moyue.reader.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object DeepSeekClient {
    private const val BASE = "https://api.deepseek.com"

    fun apiKey(context: Context): String = Store.prefs().getString("deepseek_key", "").orEmpty()

    fun model(context: Context): String =
        Store.prefs().getString("deepseek_model", "deepseek-chat") ?: "deepseek-chat"

    suspend fun explain(
        context: Context,
        selected: String,
        chapterTitle: String = "",
        question: String = ""
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey(context)
        if (key.isBlank()) throw IOException("未配置 API Key")
        val prompt = buildString {
            appendLine("你是一位博学、克制的中文阅读助手。请解释下面这段文字，帮助读者理解它的含义、背景、典故或难点。")
            appendLine("要求：先给出一句话直译或概括，再分点解释关键词与背景；如果涉及文学手法，请点明。不要编造事实。")
            if (chapterTitle.isNotBlank()) appendLine("【所在章节】$chapterTitle")
            appendLine("【选中文字】")
            appendLine(selected.take(3000))
            if (question.isNotBlank()) {
                appendLine("【读者追问】")
                appendLine(question)
            }
        }
        chat(context, key, listOf("user" to prompt))
    }

    suspend fun chat(
        context: Context,
        key: String,
        messages: List<Pair<String, String>>
    ): String = withContext(Dispatchers.IO) {
        val model = model(context)
        val body = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("temperature", 0.3)
            put("messages", JSONArray().apply {
                messages.forEach { (role, content) ->
                    put(JSONObject().put("role", role).put("content", content))
                }
            })
        }
        val response = request("$BASE/chat/completions", key, body.toString())
        val root = JSONObject(response)
        root.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content")
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(parseError(root))
    }

    suspend fun testKey(context: Context): String = withContext(Dispatchers.IO) {
        val key = apiKey(context)
        if (key.isBlank()) throw IOException("未填写 API Key")
        val conn = URL("$BASE/models").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            val code = conn.responseCode
            if (code !in 200..299) {
                val error = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                throw IOException("HTTP $code ${error.take(200)}")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
            "ok"
        } finally {
            conn.disconnect()
        }
    }

    private fun request(url: String, key: String, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 20000
            conn.readTimeout = 90000
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (code !in 200..299) {
                val message = runCatching {
                    parseError(JSONObject(text))
                }.getOrDefault(text.take(300))
                throw IOException("HTTP $code $message")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun parseError(root: JSONObject): String {
        val errMsg = root.optJSONObject("error")?.optString("message").orEmpty()
        if (errMsg.isNotBlank()) return errMsg
        val topMsg = root.optString("message").orEmpty()
        if (topMsg.isNotBlank()) return topMsg
        return "请求失败"
    }
}
