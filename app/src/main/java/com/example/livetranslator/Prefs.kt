package com.example.livetranslator

import android.content.Context
import android.content.SharedPreferences
import java.text.Normalizer

// 設定の保存先と、保存名(キー)の一覧
object Prefs {
    private const val NAME = "settings"

    const val DEEPL_KEY = "deepl_key"
    const val GEMINI_KEY = "gemini_key"
    const val USE_DEEPL = "use_deepl"
    const val USE_GEMINI = "use_gemini"
    const val DEEPL_FIRST = "deepl_first"     // true なら DeepL を Gemini より先に使う
    const val USE_LOCAL = "use_local"         // 同じLANのPC(LM Studio)で翻訳するか
    const val LOCAL_ADDRESS = "local_address" // PCのアドレス(例 192.168.1.10:1234)
    const val LOCAL_MODEL = "local_model"     // LM Studio のモデル名
    const val USE_WHISPER = "use_whisper"     // 同じLANのPC(whisper.cpp)で聞き取り直すか
    const val WHISPER_ADDRESS = "whisper_address"
    const val FONT_SCALE = "font_scale"       // 字幕の文字サイズ(0.5〜1.5)
    const val WINDOW_RATIO = "window_ratio"   // 字幕ウィンドウの高さ(画面に対する割合)
    const val WINDOW_WIDTH = "window_width"   // 字幕ウィンドウの幅(画面に対する割合。1なら画面いっぱい)
    const val THEME = "theme"                 // 画面のテーマ
    const val TONE = "tone"                   // 訳の口調(0:まじめ 1:ふつう 2:ワル)

    const val TONE_SERIOUS = 0
    const val TONE_NORMAL = 1
    const val TONE_BAD = 2
    val TONE_NAMES = listOf("まじめ", "ふつう", "ワル")

    const val WINDOW_WIDTH_NOW = "window_width_2"
    const val DEFAULT_WINDOW_WIDTH = 0.9f
    const val DEFAULT_WINDOW_RATIO = 0.6f
    const val DEFAULT_LOCAL_MODEL = "gemma-4-12b-it-qat"

    // 字幕ウィンドウの幅。前の版は画面いっぱいが初期値だったので、そのままの人も9割にする
    fun windowWidth(p: SharedPreferences) = p.getFloat(WINDOW_WIDTH_NOW, 0f).takeIf { it > 0f }
        ?: p.getFloat(WINDOW_WIDTH, 1f).takeIf { it < 0.98f } ?: DEFAULT_WINDOW_WIDTH

    fun of(ctx: Context): SharedPreferences = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun tone(p: SharedPreferences) = p.getInt(TONE, TONE_NORMAL).coerceIn(TONE_SERIOUS, TONE_BAD)

    // 入力済みのAPIキー(未入力なら空。アプリを更新しても保存した値は残る)
    fun deeplKey(p: SharedPreferences) = p.getString(DEEPL_KEY, "").orEmpty().trim()
    fun geminiKey(p: SharedPreferences) = p.getString(GEMINI_KEY, "").orEmpty().trim()

    // 日本語キーボードで全角になった数字・記号を半角に直す
    fun cleanAddress(a: String) =
        Normalizer.normalize(a, Normalizer.Form.NFKC).replace('。', '.').filterNot { it.isWhitespace() }

    // 「192.168.1.10」「192.168.1.10:1234」「http://192.168.1.10:1234/v1」のどれでも「http://ホスト:ポート」にそろえる
    // (パスは捨てる。ポートが無ければ defaultPort を付ける)
    fun serverUrl(address: String, defaultPort: Int): String {
        val a = cleanAddress(address)
        val scheme = if (a.contains("://")) a.substringBefore("://") else "http"
        val host = a.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').trimEnd(':')
        return if (Regex(":\\d+$").containsMatchIn(host)) "$scheme://$host" else "$scheme://$host:$defaultPort"
    }

    // ローカルLLM(最初はオフ。アドレスを入れてオンにすると使う)
    fun localAddress(p: SharedPreferences) = cleanAddress(p.getString(LOCAL_ADDRESS, "").orEmpty())
    fun localModel(p: SharedPreferences) =
        p.getString(LOCAL_MODEL, "").orEmpty().trim().ifBlank { DEFAULT_LOCAL_MODEL }
    // PCでの音声認識(アドレスが空なら、ローカルLLMと同じPCを使う)
    fun whisperAddress(p: SharedPreferences) = cleanAddress(p.getString(WHISPER_ADDRESS, "").orEmpty())
        .ifBlank { defaultWhisperAddress(localAddress(p)) }
    fun defaultWhisperAddress(local: String): String {
        val host = local.substringAfter("://").substringBefore("/").substringBefore(":")
        return if (host.isBlank()) "" else "$host:${WhisperClient.DEFAULT_PORT}"
    }
    fun useWhisper(p: SharedPreferences) = p.getBoolean(USE_WHISPER, false) && whisperAddress(p).isNotBlank()
    fun useLocal(p: SharedPreferences) = p.getBoolean(USE_LOCAL, false) && localAddress(p).isNotBlank()
}
