package com.example.livetranslator

import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

// 同じLANのPCで動く whisper.cpp のサーバーに、1文ぶんの音声を聞き取り直してもらう
// 間に合わないときは待たずに null を返し、端末内(Vosk)の聞き取りをそのまま使う
class WhisperClient {

    // language は "english" "japanese" など。text が空なら「話し声ではなかった」
    class Result(val text: String, val language: String)

    companion object {
        const val DEFAULT_PORT = 8910
        private const val SAMPLE_RATE = 16000
        private const val CONNECT_MS = 500
        private const val READ_MS = 1000          // 字幕に間に合わない結果は待たない
        private const val READ_AHEAD_MS = 2500    // 音を先読みしているときは、もう少し待てる
        private const val TEST_MS = 10_000
        private const val FIRST_RETRY_MS = 2_000L // 失敗したとき、次に試すまでの時間
        private const val RETRY_MS = 15_000L      // 3回続けて失敗したとき(PCの停止中・外出先など)
        private const val SHORT_CONTEXT = 768     // 約15秒ぶん。短い音声はこれで速くなる
        private const val SHORT_SAMPLES = 14 * SAMPLE_RATE

        fun baseUrl(address: String) = Prefs.serverUrl(address, DEFAULT_PORT)
    }

    @Volatile private var nextTry = 0L
    @Volatile private var failures = 0

    // PCの Whisper は使うときだけ動くので、最初の文が来る前に起こしておく
    fun warmUp(address: String) {
        thread(isDaemon = true) { try { test(address) } catch (_: Exception) {} }
    }

    fun transcribe(address: String, pcm: ShortArray, ahead: Boolean): Result? {
        if (SystemClock.elapsedRealtime() < nextTry) return null
        return try {
            request(address, pcm, if (ahead) READ_AHEAD_MS else READ_MS).also { failures = 0 }
        } catch (_: Exception) {
            failures++
            nextTry = SystemClock.elapsedRealtime() + if (failures < 3) FIRST_RETRY_MS else RETRY_MS
            null
        }
    }

    // 設定画面の接続テスト用(1秒の無音を送る)。失敗したら例外を投げる
    fun test(address: String) { request(address, ShortArray(SAMPLE_RATE), TEST_MS) }

    private fun request(address: String, pcm: ShortArray, readMs: Int): Result {
        val boundary = "neonlingua-${SystemClock.elapsedRealtimeNanos()}"
        val body = ByteArrayOutputStream(pcm.size * 2 + 1024)
        fun write(s: String) = body.write(s.toByteArray())
        fun field(name: String, value: String) =
            write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        field("response_format", "verbose_json")
        field("temperature", "0.0")
        field("language", "auto")
        field("audio_ctx", if (pcm.size <= SHORT_SAMPLES) "$SHORT_CONTEXT" else "0")
        write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n")
        body.write(wav(pcm))
        write("\r\n--$boundary--\r\n")

        val conn = URL("${baseUrl(address)}/inference").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_MS
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size())
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { body.writeTo(it) }
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            return parse(JSONObject(conn.inputStream.bufferedReader().use { it.readText() }))
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(json: JSONObject): Result {
        val language = json.optString("detected_language").ifBlank { json.optString("language") }
        val sure = json.optDouble("detected_language_probability", 1.0)
        val segments = json.optJSONArray("segments")
        val n = segments?.length() ?: 0
        val score = if (n == 0) 0.0 else
            (0 until n).sumOf { segments!!.getJSONObject(it).optDouble("avg_logprob", 0.0) } / n
        // 無音や物音だけのとき、Whisper は「you」「Okay.」などを作ってしまう。自信の低い結果は捨てる
        val noise = sure < 0.6 && score < -0.35
        val text = json.optString("text").replace(Regex("\\s+"), " ").trim()
        return Result(if (noise || text.none { it.isLetterOrDigit() }) "" else text, language)
    }

    // 16kHz・モノラル・16bit の WAV にする
    private fun wav(pcm: ShortArray): ByteArray {
        val size = pcm.size * 2
        val b = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(size)
        b.asShortBuffer().put(pcm)
        return b.array()
    }
}

// 文が確定するまでの音声をためておく
class AudioSegment(private val limit: Int) {
    private var data = ShortArray(limit)
    var size = 0
        private set

    fun add(buf: ShortArray, n: Int) {
        if (size + n > limit) keepLast(limit - n)
        System.arraycopy(buf, 0, data, size, n)
        size += n
    }

    // 古い部分を捨てて、最後の max 個だけ残す
    fun keepLast(max: Int) {
        if (size <= max) return
        System.arraycopy(data, size - max, data, 0, max)
        size = max
    }

    fun take(): ShortArray = data.copyOf(size).also { size = 0 }
}
