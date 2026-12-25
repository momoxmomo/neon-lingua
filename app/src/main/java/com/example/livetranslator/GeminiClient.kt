package com.example.livetranslator

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// Gemini API で、配信の話し言葉らしい口語の日本語に訳す
// 失敗(無料枠の上限など)したら null を返し、DeepL か ML Kit で翻訳
class GeminiClient {

    companion object {
        // 軽くて速いモデル。名前が変わって動かないときはここを書き換える
        const val MODEL = "gemini-flash-lite-latest"
    }

    fun translate(apiKey: String, text: String, context: String, tone: Int): String? {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 3000
            conn.readTimeout = 6000
            conn.doOutput = true
            conn.setRequestProperty("x-goog-api-key", apiKey.trim())
            conn.setRequestProperty("Content-Type", "application/json")

            val prompt = TranslatePrompt.input(text, context)
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts",
                    JSONArray().put(JSONObject().put("text", TranslatePrompt.instruction(tone)))))
                .put("contents", JSONArray().put(JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject().put("temperature", 0.3))

            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode != 200) return null
            val res = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(res).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                .getString("text").trim().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }
}
