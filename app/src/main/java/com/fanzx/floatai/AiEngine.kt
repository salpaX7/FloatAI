package com.fanzx.floatai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class ApiException(message: String) : Exception(message)

class AiEngine(private val ctx: Context) {

    companion object {
        const val MODEL_FILE = "model.task"
        const val DEFAULT_MODEL = "gemini-3.5-flash"
    }

    data class Result(val text: String, val offline: Boolean, val ok: Boolean)

    private val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private val history = mutableListOf<Pair<String, String>>()
    private var local: LlmInference? = null

    @Synchronized
    fun ask(prompt: String): Result {
        val turns = history + ("user" to prompt)
        val result = try {
            if (!online()) throw IOException("offline")
            Result(remote(turns), false, true)
        } catch (e: ApiException) {
            return Result("Gemini error: ${e.message}", false, false)
        } catch (e: IOException) {
            local(turns)
        } catch (e: Exception) {
            return Result("Error: ${e.message}", false, false)
        }
        if (result.ok) {
            history.add("user" to prompt)
            history.add("model" to result.text)
            while (history.size > 12) history.removeAt(0)
        }
        return result
    }

    @Synchronized
    fun close() {
        local?.close()
        local = null
    }

    private fun online(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun remote(turns: List<Pair<String, String>>): String {
        val key = prefs.getString("key", "").orEmpty()
        if (key.isBlank()) throw ApiException("API key is empty, set it in the app")
        val model = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }

        val contents = JSONArray()
        turns.forEach { (role, text) ->
            contents.put(
                JSONObject().put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", text)))
            )
        }
        val body = JSONObject().put("contents", contents).toString()

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 60000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.outputStream.use { it.write(body.toByteArray()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ApiException("HTTP $code: ${errorMessage(text)}")

            val parts = JSONObject(text)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            return (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(raw: String): String = try {
        JSONObject(raw).getJSONObject("error").getString("message")
    } catch (e: Exception) {
        raw.take(200)
    }

    private fun gemma(turns: List<Pair<String, String>>) =
        turns.takeLast(4).joinToString("") { (role, text) ->
            "<start_of_turn>$role\n$text<end_of_turn>\n"
        } + "<start_of_turn>model\n"

    private fun chatml(turns: List<Pair<String, String>>) =
        turns.takeLast(4).joinToString("") { (role, text) ->
            val r = if (role == "model") "assistant" else role
            "<|im_start|>$r\n$text<|im_end|>\n"
        } + "<|im_start|>assistant\n"

    private fun local(turns: List<Pair<String, String>>): Result {
        val file = File(ctx.filesDir, MODEL_FILE)
        if (!file.exists()) {
            return Result("No internet and no local model installed. Pick a .task model in the app.", true, false)
        }
        return try {
            val llm = local ?: LlmInference.createFromOptions(
                ctx,
                LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(file.absolutePath)
                    .setMaxTokens(1024)
                    .setPreferredBackend(LlmInference.Backend.CPU)
                    .build()
            ).also { local = it }
            val prompt = if (prefs.getString("template", "gemma") == "chatml") chatml(turns) else gemma(turns)
            Result(llm.generateResponse(prompt).trim(), true, true)
        } catch (t: Throwable) {
            Result("Local model failed: ${t.message}", true, false)
        }
    }
}
