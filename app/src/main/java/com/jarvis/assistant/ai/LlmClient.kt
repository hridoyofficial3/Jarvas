package com.jarvis.assistant.ai

import com.jarvis.assistant.security.SecurePrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class JarvisDecision(
    val reply: String,
    val action: String = "NONE",
    val target: String = "",
    val index: Int = -1,
    val text: String = ""
)

private data class ChatResult(val code: Int, val body: String)

data class AttachedImage(val base64: String, val mime: String)

class LlmClient(private val prefs: SecurePrefsManager) {

    companion object {
        // key -> অটো-ডিটেক্ট করা মডেল (মেমোরিতে ক্যাশ)
        private val resolvedModels = ConcurrentHashMap<String, String>()

        // এই শব্দ থাকলে সেটা চ্যাট মডেল নয়, বাদ দেওয়া হবে
        private val EXCLUDE = listOf(
            "whisper", "tts", "guard", "embed", "moderation", "image", "audio",
            "transcribe", "realtime", "dall", "orpheus", "playai", "safeguard",
            "rerank", "vision", "imagen", "veo", "aqa", "learnlm", "robotics",
            "computer-use", "live", "compound"
        )

        fun detectEndpoint(apiKey: String): Pair<String, String> {
            val key = apiKey.trim()
            return when {
                key.startsWith("gsk_") -> "Groq" to "https://api.groq.com/openai/v1/chat/completions"
                key.startsWith("AIza") -> "Google Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
                key.startsWith("github_pat_") || key.startsWith("ghp_") -> "GitHub Models" to "https://models.inference.ai.azure.com/chat/completions"
                key.startsWith("xai-") -> "xAI Grok" to "https://api.x.ai/v1/chat/completions"
                key.startsWith("sk-or-") -> "OpenRouter" to "https://openrouter.ai/api/v1/chat/completions"
                else -> "OpenAI" to "https://api.openai.com/v1/chat/completions"
            }
        }

        private fun modelPreferences(provider: String): List<String> = when (provider) {
            "Groq" -> listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.6", "llama-3.3-70b", "llama-3.1-8b", "llama")
            "Google Gemini" -> listOf("gemini-2.5-flash", "gemini-flash-latest", "gemini-3", "flash", "gemini")
            "GitHub Models" -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o", "gpt-4.1", "llama", "phi")
            "xAI Grok" -> listOf("grok-4-fast", "grok-4", "grok-3-mini", "grok-3", "grok")
            "OpenRouter" -> listOf("gpt-oss-120b:free", "gpt-oss-20b:free", ":free")
            else -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o", "gpt-4.1", "gpt-5", "gpt")
        }
    }

    // সংক্ষিপ্ত কথোপকথনের ইতিহাস (role, content)
    private val history = ArrayDeque<Pair<String, String>>()

    suspend fun decideAction(
        userCommand: String,
        screenContext: String,
        recentNotifications: String,
        systemPromptOverride: String? = null,
        keepHistory: Boolean = true,
        image: AttachedImage? = null
    ): JarvisDecision = withContext(Dispatchers.IO) {
        val entries = prefs.getApiEntries()
        if (entries.isEmpty()) {
            return@withContext JarvisDecision("Settings থেকে অন্তত একটি API Key যোগ করুন।")
        }

        val systemPrompt = systemPromptOverride ?: """
            তুমি Jarvis, একটি স্মার্ট বাংলা ভয়েস ও অটোমেশন অ্যাসিস্ট্যান্ট। সবসময় সংক্ষিপ্ত, স্পষ্ট ও স্বাভাবিক বাংলায় উত্তর দেবে।
            শুধুমাত্র নিচের JSON ফরম্যাটে উত্তর দাও (বাইরে কোনো লেখা রাখবে না):
            {"reply": "তোমার বাংলা উত্তর", "action": "NONE | OPEN_APP | READ_FILE | TAP | TYPE_TEXT | BACK | HOME", "target": ""}
            
            বর্তমান ফোনের স্ক্রিনের লেখা:
            ${screenContext.take(1500)}
            
            সাম্প্রতিক নোটিফিকেশনসমূহ:
            ${recentNotifications.take(1000)}
        """.trimIndent()

        var lastError = "Unknown Error"

        for ((index, entry) in entries.withIndex()) {
            val (providerName, endpointUrl) = detectEndpoint(entry.apiKey)
            val userModel = entry.modelName.trim()
            // Model Name ফাঁকা হলে অটো; দেওয়া মডেল না পেলে অটোতে ফলব্যাক
            var useAuto = userModel.isBlank()
            var attempt = 0

            while (attempt < 2) {
                attempt++

                val model: String? = if (!useAuto) userModel else resolveModel(entry.apiKey, providerName, endpointUrl)
                if (model == null) {
                    lastError = "API #${index + 1} ($providerName): চালু মডেলের তালিকা আনা যায়নি। Key ঠিক আছে কিনা দেখুন বা Model Name দিন।"
                    break
                }

                try {
                    val result = callChat(endpointUrl, entry.apiKey, model, systemPrompt, userCommand, image)

                    if (result.code in 200..299) {
                        val root = JSONObject(result.body)
                        val msg = root.getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("message")
                        var content = if (msg.isNull("content")) "" else msg.optString("content", "")
                        content = content.replace(Regex("(?s)<think>.*?</think>"), "").trim()

                        if (content.isBlank()) {
                            lastError = "API #${index + 1} ($providerName - $model): খালি উত্তর এসেছে"
                            break
                        }

                        val decision = parseJarvisJson(content)
                        if (keepHistory) remember(userCommand, decision.reply)
                        return@withContext decision
                    }

                    lastError = "API #${index + 1} ($providerName - $model) Error ${result.code}: ${result.body.take(300)}"

                    val modelProblem = result.code == 404 ||
                        (result.code == 400 && result.body.contains("model", ignoreCase = true))
                    if (modelProblem) {
                        if (useAuto) {
                            resolvedModels.remove(entry.apiKey)
                        } else {
                            useAuto = true
                        }
                        continue
                    }
                    break
                } catch (e: Exception) {
                    lastError = "API #${index + 1} ($providerName) Failed: ${e.message}"
                    break
                }
            }
        }

        JarvisDecision("সবগুলো API চেষ্টা করা হয়েছে কিন্তু কাজ করেনি।\n$lastError")
    }

    private fun remember(user: String, reply: String) {
        history.addLast("user" to user)
        history.addLast("assistant" to reply)
        while (history.size > 12) history.removeFirst()
    }

    private fun callChat(
        endpointUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userCommand: String,
        image: AttachedImage? = null
    ): ChatResult {
        val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 40000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }

        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        for ((role, text) in history) {
            messages.put(JSONObject().put("role", role).put("content", text))
        }
        if (image == null) {
            messages.put(JSONObject().put("role", "user").put("content", userCommand))
        } else {
            // OpenAI-সামঞ্জস্যপূর্ণ ভিশন ফরম্যাট: লেখা + ছবি একসাথে
            val parts = JSONArray()
            parts.put(JSONObject().put("type", "text").put("text", userCommand))
            parts.put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:${image.mime};base64,${image.base64}")
                )
            )
            messages.put(JSONObject().put("role", "user").put("content", parts))
        }

        val payload = JSONObject().put("model", model).put("messages", messages)

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = if (stream == null) "" else
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        return ChatResult(code, body)
    }

    // ---------- অটো মডেল ডিটেক্ট ----------

    private fun resolveModel(apiKey: String, provider: String, chatUrl: String): String? {
        resolvedModels[apiKey]?.let { return it }

        val ids = try {
            fetchModelIds(chatUrl, apiKey)
        } catch (e: Exception) {
            emptyList()
        }

        val candidates = ids.filter { id ->
            val low = id.lowercase()
            EXCLUDE.none { low.contains(it) }
        }
        if (candidates.isEmpty()) return null

        val prefsList = modelPreferences(provider)
        var chosen: String? = null

        for (p in prefsList) {
            val exact = candidates.firstOrNull { it.equals(p, ignoreCase = true) }
            if (exact != null) {
                chosen = exact
                break
            }
        }
        if (chosen == null) {
            for (p in prefsList) {
                val match = candidates
                    .filter { it.lowercase().contains(p.lowercase()) }
                    .minByOrNull { it.length }
                if (match != null) {
                    chosen = match
                    break
                }
            }
        }
        if (chosen == null) chosen = candidates.first()

        resolvedModels[apiKey] = chosen
        return chosen
    }

    private fun fetchModelIds(chatUrl: String, apiKey: String): List<String> {
        val modelsUrl = chatUrl.replace("/chat/completions", "/models")
        val conn = (URL(modelsUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        val code = conn.responseCode
        if (code !in 200..299) return emptyList()

        val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }.trim()
        val arr: JSONArray? = if (body.startsWith("[")) JSONArray(body) else JSONObject(body).optJSONArray("data")

        val ids = mutableListOf<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var id = o.optString("id", "")
                if (id.isBlank()) id = o.optString("name", "")
                if (id.isNotBlank()) ids.add(id.removePrefix("models/"))
            }
        }
        return ids
    }

    private fun parseJarvisJson(raw: String): JarvisDecision {
        return try {
            val clean = raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val start = clean.indexOf('{')
            val end = clean.lastIndexOf('}')
            if (start != -1 && end != -1 && end > start) {
                val obj = JSONObject(clean.substring(start, end + 1))
                JarvisDecision(
                    reply = obj.optString("reply", clean),
                    action = obj.optString("action", "NONE"),
                    target = obj.optString("target", ""),
                    index = obj.optInt("index", -1),
                    text = obj.optString("text", "")
                )
            } else {
                JarvisDecision(clean)
            }
        } catch (_: Exception) {
            JarvisDecision(raw)
        }
    }
}
