package com.example.livetranslator

import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// 同じLANのPCで動く LM Studio に翻訳を頼む
// 使えないとき(PCの停止中・外出先・モデルの読み込み中)は待たずに null を返し、次の翻訳先に任せる
class LocalLlmClient {

    companion object {
        private const val DEFAULT_PORT = 1234
        private const val CONTEXT_LENGTH = 8192
        private const val CONNECT_MS = 800        // LAN内なので短くてよい
        private const val TRANSLATE_MS = 4000     // 字幕に間に合わない訳は待たない
        private const val LOAD_MS = 90_000        // モデルの読み込みは数十秒かかることがある
        private const val RETRY_MS = 30_000L      // つながらなかったとき、次に試すまでの時間

        // 「192.168.1.10」「192.168.1.10:1234」「http://…/」のどれでも受け付ける
        fun baseUrl(address: String): String {
            val a = Prefs.cleanAddress(address).trimEnd('/')
            val url = if (a.contains("://")) a else "http://$a"
            return if (Regex(":\\d+$").containsMatchIn(url)) url else "$url:$DEFAULT_PORT"
        }
    }

    @Volatile private var readyFor = ""           // 準備のできた接続先とモデル
    @Volatile private var noReasoningFor = ""     // 「考える」の指定を受け付けないモデル
    @Volatile private var nextTry = 0L
    private val warming = AtomicBoolean(false)

    // 裏でモデルを読み込ませておく(読み込みが終わるまで translate は null を返す)
    fun warmUp(address: String, model: String) {
        if (address.isBlank() || model.isBlank() || SystemClock.elapsedRealtime() < nextTry) return
        if (!warming.compareAndSet(false, true)) return
        thread(isDaemon = true) {
            try {
                request(address, model, "hello", "", Prefs.TONE_NORMAL, LOAD_MS)
                readyFor = target(address, model)
            } catch (_: Exception) {
                nextTry = SystemClock.elapsedRealtime() + RETRY_MS
            } finally {
                warming.set(false)
            }
        }
    }

    fun translate(address: String, model: String, text: String, context: String, tone: Int): String? {
        if (readyFor != target(address, model)) {
            warmUp(address, model)
            return null
        }
        return try {
            request(address, model, text, context, tone, TRANSLATE_MS)
        } catch (_: Exception) {
            readyFor = ""                         // 次の文で準備からやり直す
            null
        }
    }

    // 設定画面の接続テスト用。失敗したら例外を投げる
    fun test(address: String, model: String, tone: Int): String =
        request(address, model, "hey guys welcome back to the stream", "", tone, LOAD_MS)

    private fun target(address: String, model: String) = "${baseUrl(address)} $model"

    private fun request(address: String, model: String, text: String, context: String, tone: Int, readMs: Int): String {
        val body = JSONObject()
            .put("model", model)
            .put("system_prompt", TranslatePrompt.instruction(tone))
            .put("input", TranslatePrompt.input(text, context))
            .put("context_length", CONTEXT_LENGTH)
            .put("temperature", 0.3)
            .put("stream", false)
            .put("store", false)                  // PC側に会話を残さない
        if (noReasoningFor != model) body.put("reasoning", "off")   // 考えさせると字幕に間に合わない

        var (code, res) = post(address, body, readMs)
        if (code == 400 && body.has("reasoning") && res.contains("reasoning")) {
            noReasoningFor = model
            body.remove("reasoning")
            post(address, body, readMs).let { code = it.first; res = it.second }
        }
        if (code != 200) throw IOException("HTTP $code: ${res.take(200)}")

        val out = JSONObject(res).getJSONArray("output")
        return (0 until out.length()).map { out.getJSONObject(it) }
            .filter { it.optString("type") == "message" }
            .joinToString("") { it.optString("content") }
            .trim().ifBlank { throw IOException("訳が空でした") }
    }

    private fun post(address: String, body: JSONObject, readMs: Int): Pair<Int, String> {
        val conn = URL("${baseUrl(address)}/api/v1/chat").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_MS
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
