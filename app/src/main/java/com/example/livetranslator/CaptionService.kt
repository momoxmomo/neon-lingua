package com.example.livetranslator

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import kotlin.random.Random

// 再生中の音声を取り込み → 英語に文字起こし → 日本語に翻訳 → 字幕として表示する
class CaptionService : Service() {

    enum class Mode { OFF, WINDOW, EMBED, DIRECT }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_DIRECT = "direct" // true:アプリ内の再生画面から音を直接受け取る(画面共有は使わない)
        const val EXTRA_EMBED = "embed"   // true:アプリ内YouTubeの画面の下に字幕を表示する

        // アプリ内YouTubeモード:字幕の画面を渡す/終了を知らせる
        var embeddedView: View? = null
        var onEmbeddedReady: ((View) -> Unit)? = null
        var onStopped: (() -> Unit)? = null
        var onQuit: (() -> Unit)? = null   // アプリ内の再生画面を閉じる
        var mode = Mode.OFF   // 今どの形で動いているか(二重に始めないため)
        var speaker = ""   // 名札に出す名前(アプリ内の再生画面で見ている動画のチャンネル名)
        // 字幕ウィンドウの最小化/元に戻す(設定画面を開いている間は最小化する)
        var setOverlayMinimized: ((Boolean) -> Unit)? = null

        private const val CH_ID = "caption"
        private const val FRAME = 8                    // 字幕ウィンドウの枠の太さ(dp)
        private const val VOSK = "Vosk(端末内)"
        private const val MLKIT = "ML Kit(端末内)"
        private const val SAMPLE_RATE = 16000
        private const val MAX_WORDS = 22               // 話し続ける配信を区切る語数
        // PCで聞き取り直すときは早めに区切る(SOFT語を超えたら音の切れ目で、HARD語で必ず)
        private const val SOFT_WORDS = 9
        private const val HARD_WORDS = 15
        private const val RESET = -100
        private const val MAX_SEGMENT = SAMPLE_RATE * 14   // 1文としてためる音声の上限
        private const val PRE_ROLL = SAMPLE_RATE * 2       // 話し始めの前に残しておく音声
        // 英語以外は端末内の認識が当てにならないので、音の大きさで区切る
        private const val VOICE_LEVEL = 250.0              // これより大きければ、何か鳴っている
        private const val VOICE_MIN = SAMPLE_RATE * 6 / 10 // 鳴った時間がこれ未満なら、文とみなさない
        private const val PAUSE = SAMPLE_RATE / 2          // この長さの間があいたら区切る
        private const val SOUND_MIN = SAMPLE_RATE * 2
        private const val SOUND_MAX = SAMPLE_RATE * 8
        private const val MAX_LINES = 10               // 字幕に表示する最大行数
        private const val CONTEXT_LINES = 3            // 翻訳の文脈として渡す直前の英文の数
        private const val SHOW_PARTIAL = true          // 話し中の文字起こしをリアルタイムで表示するか
        private const val SHOW_ORIGINAL_BELOW = true   // 変換後も原文を下に小さく残すか
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var direct = false
    private var embed = false                          // アプリ内YouTubeモードかどうか

    // ---------- 音声・認識・翻訳 ----------
    private var projection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    private var started = false                        // 始めたか(running は準備が終わってから true になる)
    private var closed = false                         // 終了したか(準備中に閉じると、準備はあとから終わる)
    private var model: Model? = null
    private var translator: Translator? = null
    @Volatile private var translatorReady = false
    private val net = Executors.newSingleThreadExecutor()
    private val deepl = DeepLClient()
    private val gemini = GeminiClient()
    private val local = LocalLlmClient()
    private val whisper = WhisperClient()

    // ---------- 今使っているもの(一番下の帯に流す。メインスレッドで読み書きする) ----------
    private var heardBy = ""        // 空なら、まだ1文も聞き取っていない
    private var translatedBy = ""
    // 最初の文が来るまでは、最初に使うものの名前と、起動中か音声待ちかを出す
    private fun waiting(name: String, ready: Boolean) = if (ready) "$name 音声待ち" else "${name}を起動中"
    private fun firstHearing() = waiting(if (Prefs.useWhisper(prefs)) "Whisper(PC)" else VOSK, running)
    private fun firstTranslation(): String {
        val gemini = prefs.getBoolean(Prefs.USE_GEMINI, true) && Prefs.geminiKey(prefs).isNotBlank()
        val deepl = prefs.getBoolean(Prefs.USE_DEEPL, true) && Prefs.deeplKey(prefs).isNotBlank()
        return when {
            Prefs.useLocal(prefs) -> waiting("ローカルLLM(PC)", local.isReady(Prefs.localAddress(prefs), Prefs.localModel(prefs)))
            deepl && (!gemini || prefs.getBoolean(Prefs.DEEPL_FIRST, false)) -> waiting("DeepL(ネット)", running)
            gemini -> waiting("Gemini(ネット)", running)
            else -> waiting(MLKIT, translatorReady)
        }
    }
    private var heardMs = 0L
    private var translatedMs = 0L
    private fun engines(): List<Pair<String, String>> {
        fun sec(ms: Long) = "%.1f秒".format(ms / 1000.0)
        val speed = listOfNotNull(heardMs.takeIf { it > 0 }?.let { "音声認識 ${sec(it)}" }, translatedMs.takeIf { it > 0 }?.let { "翻訳 ${sec(it)}" })
        return listOfNotNull("音声認識" to heardBy.ifEmpty { firstHearing() }, "翻訳" to translatedBy.ifEmpty { firstTranslation() },
            if (speed.isEmpty()) null else "速さ" to speed.joinToString(" / "),
            "口調" to Prefs.TONE_NAMES[Prefs.tone(prefs)])
    }
    private fun heard(by: String, ms: Long) { heardBy = by; heardMs = ms }
    private fun translated(by: String, ms: Long) { translatedBy = by; translatedMs = ms }

    // ---------- 字幕の内容 ----------
    // 1文ぶんの字幕。訳が入れ替わるたびに変換演出を始める
    private class Line(var en: String, val showAt: Long = 0L) {   // showAt:動画のこの時刻になったら出す
        var shown = false
        var ja = ""
        var natural = false   // ローカルLLM / Gemini / DeepL の訳が届いたか
        var from = ""         // 演出の開始時の文
        var start = 0L        // 演出の開始時刻
        var born = 0L         // 最初に画面に出た時刻
        var no = 0            // 出た順の番号(札の色を交互にする)
        private val duration get() = if (Theme.pop) Talk.TYPE_MAX else CyberDecode.DURATION
        fun entering(now: Long) = Theme.pop && now - born < PopMotion.ENTER
        fun updateJa(newJa: String) {
            from = if (ja.isBlank()) en else ja
            ja = newJa
            start = SystemClock.uptimeMillis()
        }
        fun morphing(now: Long) = (Theme.fx || Theme.pop) && ja.isNotBlank() && start > 0 && now - start < duration
    }
    private val history = ArrayDeque<Line>()           // 確定した文
    private val recentEnglish = ArrayDeque<String>()   // 文脈用の直前の英文
    private var lastPartial = ""
    @Volatile private var foreign = false              // 直前の文が英語以外だった(PCの Whisper の判定)
    private var missed = 0                             // Whisper が続けて応答しなかった回数
    private var partialEn = ""                         // 話し中の英語
    private var lineNo = 0

    // ---------- 字幕の画面 ----------
    private class Row(val row: LinearLayout, val bar: View, val ja: TextView, val en: TextView, val noise: NoiseView,
                      val texts: LinearLayout, val stack: FrameLayout, val arrow: View) {
        var look = -1   // ペルソナ4風の札の種類(変わったときだけ塗り直す)
    }
    private val rows = mutableListOf<Row>()
    private val sizedViews = linkedMapOf<TextView, Float>()   // 文字, 基準サイズ
    private var nameTag: TalkName? = null
    private var wm: WindowManager? = null
    private var overlay: LinearLayout? = null
    private val restyle = mutableListOf<() -> Unit>()   // テーマが変わったときに塗り直す部品
    private var transparent = false                    // 最小化中で背景を消しているか
    private lateinit var statusView: TextView
    private var applyWindowRatio: ((Float) -> Unit)? = null

    // 変換演出の間だけ、40ミリ秒ごとに描き直す
    private var tickerOn = false
    private val ticker = object : Runnable {
        override fun run() {
            renderLines()
            val now = SystemClock.uptimeMillis()
            if (visibleLines().any { it.morphing(now) || (it.born > 0 && it.entering(now)) }) main.postDelayed(this, if (Theme.pop) 16 else 40) else tickerOn = false
        }
    }
    private fun startTicker() {
        if (!tickerOn) { tickerOn = true; main.post(ticker) }
    }

    // 動画の時刻が来た文を出す
    private val dueCheck = object : Runnable {
        override fun run() {
            val now = DirectAudio.clock?.invoke()
            if (now != null) history.filter { !it.shown && it.showAt <= now }.forEach {
                it.shown = true
                if (Log.isLoggable("NLsync", Log.DEBUG)) Log.d("NLsync", "出した at=${it.showAt} 遅れ=${now - it.showAt}ms 訳=${it.natural} ${it.en.ifBlank { it.ja }}")
                if (it.ja.isNotBlank()) { it.from = it.en.ifBlank { it.ja }; it.start = SystemClock.uptimeMillis() }
                startTicker()
            }
            main.postDelayed(this, 100)
        }
    }
    @Volatile private var chunkAt = 0L

    // 設定画面での変更を、表示中の字幕にすぐ反映する
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == null -> {}
            key.startsWith("color_") || key == Prefs.THEME -> main.post { applyColors() }
            key == Prefs.WINDOW_RATIO ->
                main.post { applyWindowRatio?.invoke(prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO)) }
            key == Prefs.FONT_SCALE ->
                main.post { val sc = fontScale(); sizedViews.forEach { (v, base) -> v.textSize = base * sc } }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started) return START_NOT_STICKY   // 準備中にもう一度始めると、字幕ウィンドウが二重になる
        started = true
        prefs = Prefs.of(this)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        direct = intent?.getBooleanExtra(EXTRA_DIRECT, false) ?: false
        embed = direct || intent?.getBooleanExtra(EXTRA_EMBED, false) ?: false
        mode = if (direct) Mode.DIRECT else if (embed) Mode.EMBED else Mode.WINDOW
        if (!direct) startAsForeground()
        showCaptionWindow()

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null && !direct) { stopSelf(); return START_NOT_STICKY }

        if (data != null) projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)?.also {
            it.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, main)
        }

        Route.load(this)
        setStatus("音声認識(Vosk)を起動中…")
        prepareTranslator()
        if (Prefs.useWhisper(prefs)) whisper.warmUp(Prefs.whisperAddress(prefs))
        if (Prefs.useLocal(prefs)) local.warmUp(Prefs.localAddress(prefs), Prefs.localModel(prefs))
        StorageService.unpack(this, "model-en-us", "model",
            { m -> model = m; if (direct) startDirect() else startCapture() },
            { e -> setStatus("音声認識モデルを読み込めません: ${e.message}") })
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        closed = true
        mode = Mode.OFF
        setOverlayMinimized = null
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        running = false
        main.removeCallbacks(ticker)
        main.removeCallbacks(dueCheck)
        worker?.join(500)
        audioRecord?.run { try { stop() } catch (_: Exception) {}; release() }
        projection?.stop()
        net.shutdownNow()
        translatorReady = false
        translator?.close()
        model?.close()
        model = null
        overlay?.let {
            if (embed) (it.parent as? ViewGroup)?.removeView(it)
            else try { wm?.removeView(it) } catch (_: Exception) {}
        }
        keyboardProbe?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        embeddedView = null
        onStopped?.invoke()
        super.onDestroy()
    }

    // 通知(フォアグラウンドサービスに必須)
    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ID, "字幕", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, CH_ID)
            .setContentTitle("字幕を表示中")
            .setContentText("ENDを押すと終了します")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(1, notif)
    }

    // =====================================================================
    // 音声の取り込み + 文字起こし(Vosk、端末内)
    // =====================================================================
    @SuppressLint("MissingPermission")
    private fun startCapture() {
        if (closed) { model?.close(); return }
        val proj = projection ?: run { setStatus("音声の取り込みの許可が無効になりました"); return }
        val config = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 4)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (e: Exception) {
            setStatus("音声の取り込みを開始できません: ${e.message}"); return
        }
        audioRecord = record

        running = true
        record.startRecording()
        setStatus("待機中…動画かライブを再生してください")
        recognize { record.read(it, 0, it.size) }
    }

    // アプリ内の再生画面から届く音を使う。動画より先に届くので、訳は時刻が来るまで待たせておく
    private fun startDirect() {
        if (closed) { model?.close(); return }
        running = true
        setStatus("字幕の準備ができました")
        main.post(dueCheck)
        recognize { buf ->
            val chunk = DirectAudio.queue.poll(200, TimeUnit.MILLISECONDS) ?: return@recognize 0
            if (chunk.pcm.isEmpty()) return@recognize RESET
            chunk.pcm.copyInto(buf)
            chunkAt = chunk.atMs
            chunk.pcm.size
        }
    }

    private fun recognize(read: (ShortArray) -> Int) {
        val rec = Recognizer(model, SAMPLE_RATE.toFloat())
        worker = Thread {
            var speechAt = -1L                        // 今の文を話し始めた時刻(direct のとき)
            val segment = AudioSegment(MAX_SEGMENT)   // PCで聞き取り直すための音声
            val slack = if (direct) 4 else 0          // 先読みしているので、少し長い文のまま訳せる
            var loud = 0.0                            // 今の文の、おおよその声の大きさ
            var voiced = 0                            // 今の文で、音が鳴っていた長さ
            var quiet = 0                             // 続いている静かな長さ
            val buf = ShortArray(SAMPLE_RATE / 10)   // 0.1秒ずつ読む(小さいほど低遅延)
            var silentSince = System.currentTimeMillis()
            var warned = false
            while (running) {
                val n = read(buf)
                if (n == RESET) {                     // 再生位置が変わった:前の文を捨てる
                    rec.reset(); segment.take(); loud = 0.0; speechAt = -1L; voiced = 0; quiet = 0
                    main.post { history.clear(); recentEnglish.clear(); renderLines() }
                }
                if (n <= 0) continue
                val usePc = Prefs.useWhisper(prefs)
                val level = rms(buf, n)
                segment.add(buf, n)
                if (level > VOICE_LEVEL) voiced += n
                quiet = if (level < maxOf(VOICE_LEVEL, loud * 0.25)) quiet + n else 0

                // 無音チェック:取り込みを拒否されていると、ずっと無音になる
                if (level > 50) {
                    silentSince = System.currentTimeMillis(); warned = false
                } else if (!direct && !warned && System.currentTimeMillis() - silentSince > 8000) {
                    warned = true
                    setStatus("音声を取り込めません(再生中なら、YouTube側が許可していない可能性があります)")
                }

                fun finish(text: String) {
                    val pcm = segment.take()
                    val at = if (!direct) 0L else DirectAudio.offsetMs + (if (speechAt >= 0) speechAt else chunkAt)
                    loud = 0.0
                    speechAt = -1L
                    voiced = 0
                    quiet = 0
                    onFinal(text, if (usePc) pcm else null, at)
                }
                if (rec.acceptWaveForm(buf, n)) {
                    val text = JSONObject(rec.result).optString("text")
                    // PCで聞き取るときは、端末内で何も聞き取れなくても音声を捨てない(英語以外かもしれない)
                    if (!usePc || (text.isNotBlank() && !foreign)) finish(text)
                } else {
                    val partial = JSONObject(rec.partialResult).optString("partial")
                    // 端末内の認識が使えない文は、音の大きさで区切る
                    val bySound = usePc && (foreign || partial.isBlank())
                    if (partial.isBlank() && !(usePc && voiced > 0)) segment.keepLast(PRE_ROLL)
                    else if (speechAt < 0) speechAt = chunkAt - 400   // 認識は少し遅れて始まる
                    if (usePc && partial.isBlank() && voiced < VOICE_MIN && quiet > PAUSE * 4) { voiced = 0; speechAt = -1L; segment.keepLast(PRE_ROLL) }
                    loud = maxOf(loud * 0.98, level)
                    // 切れ目なく話し続ける配信向け:一定の語数で強制的に区切る
                    val words = partial.split(" ").size
                    // 先読みの長さに収まるように、長い文は7秒で区切る
                    if (bySound) {
                        if (voiced >= VOICE_MIN && ((quiet >= PAUSE && segment.size > SOUND_MIN) || segment.size > SOUND_MAX)) {
                            rec.reset()
                            finish("")
                        }
                        continue
                    }
                    val cut = if (direct && speechAt >= 0 && chunkAt - speechAt > 7000) true else if (usePc) words >= HARD_WORDS + slack || (words >= SOFT_WORDS + slack && level < loud * 0.25) ||
                        (partial.isNotBlank() && segment.size > MAX_SEGMENT - SAMPLE_RATE)
                    else words >= MAX_WORDS
                    if (cut) finish(JSONObject(rec.finalResult).optString("text")) else onPartial(partial)
                }
            }
            rec.close()
        }.apply { start() }
    }

    // 話し中:英語の文字起こしだけをリアルタイムで表示(翻訳は文が確定してから)
    private fun onPartial(text: String) {
        if (direct || foreign || !SHOW_PARTIAL || text.isBlank() || text == lastPartial) return
        lastPartial = text
        main.post { partialEn = text; startTicker() }
    }

    private fun onFinal(text: String, pcm: ShortArray?, showAt: Long) {
        lastPartial = ""
        if (text.isBlank() && pcm == null) return
        main.post {
            // 早送り・巻き戻しの前に聞き取った文は出さない
            val now = if (direct) DirectAudio.clock?.invoke() else null
            val stale = now != null && (showAt < now - 6000 || showAt > now + 20_000)
            if (running && !stale) addLine(text, pcm, showAt)
        }
    }

    private fun rms(b: ShortArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += b[i] * b[i].toDouble()
        return sqrt(s / n)
    }

    // =====================================================================
    // 翻訳
    // =====================================================================
    // ML Kit(端末内)を準備する
    private fun prepareTranslator() {
        val opts = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.JAPANESE)
            .build()
        translator = Translation.getClient(opts).also { t ->
            t.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { translatorReady = true }
                .addOnFailureListener { setStatus("翻訳モデルをダウンロードできません: ${it.message}") }
        }
    }

    // 確定した文:端末内の聞き取りをすぐ出し、PCの Whisper が使えるなら聞き取り直してから訳す
    private fun addLine(text: String, pcm: ShortArray?, showAt: Long) {
        // 英語以外のときの端末内の聞き取りは当てにならないので、PCの結果が来てから出す
        val provisional = pcm == null || (text.isNotBlank() && !foreign)
        val line = Line(if (provisional) text else "", showAt)
        fun show() {
            history.addLast(line)
            while (history.size > MAX_LINES + (if (direct) 12 else 0)) history.removeFirst()
        }
        if (provisional) show()
        partialEn = ""
        startTicker()
        if (pcm == null) { heard(VOSK, 0); translateLine(line, true); return }

        val address = Prefs.whisperAddress(prefs)
        net.execute {
            val began = SystemClock.elapsedRealtime()
            val heard = whisper.transcribe(address, pcm, direct)
            val ms = SystemClock.elapsedRealtime() - began
            main.post {
                if (!running) return@post
                if (heard == null) heard("$VOSK ※Whisperは応答なし", 0) else heard("Whisper(PC)", ms)
                if (heard != null && heard.text.isNotBlank()) foreign = heard.language != "english"
                missed = if (heard == null) missed + 1 else 0
                if (missed >= 3) foreign = false               // PCが使えないときは、端末内(英語)の表示に戻す
                if (!provisional) {
                    if (heard == null || heard.text.isBlank()) return@post
                    show()
                }
                when {
                    heard == null -> translateLine(line, true)        // 間に合わない:端末内の聞き取りで訳す
                    heard.text.isBlank() -> history.remove(line)      // 話し声ではなかった
                    heard.language == "japanese" -> {                 // 日本語はそのまま出す
                        line.natural = true
                        line.updateJa(heard.text)
                        line.en = ""
                    }
                    else -> { line.en = heard.text; translateLine(line, heard.language == "english") }
                }
                startTicker()
            }
        }
    }

    // まずML Kitの訳を出し、ローカルLLM / Gemini / DeepL の自然な訳が届いたら差し替える
    private fun translateLine(line: Line, english: Boolean) {
        val text = line.en
        // ML Kit は英語専用
        if (english) translator?.takeIf { translatorReady }?.translate(text)?.addOnSuccessListener { ja ->
            if (!line.natural) { line.updateJa(ja); startTicker() }
        }

        // 優先順:ローカルLLM(PCで動く)→ Gemini と DeepL(どちらが先かは設定で選ぶ)→ ML Kit のまま
        // 設定でオフにしたAPIは使わない。直前の英文を文脈として渡す
        val context = recentEnglish.joinToString("\n")
        val gKey = if (prefs.getBoolean(Prefs.USE_GEMINI, true)) Prefs.geminiKey(prefs) else ""
        val dKey = if (prefs.getBoolean(Prefs.USE_DEEPL, true)) Prefs.deeplKey(prefs) else ""
        val tone = Prefs.tone(prefs)
        val deeplFirst = prefs.getBoolean(Prefs.DEEPL_FIRST, false)
        val useLocal = Prefs.useLocal(prefs)
        val address = Prefs.localAddress(prefs)
        val localModel = Prefs.localModel(prefs)
        if (useLocal || gKey.isNotBlank() || dKey.isNotBlank()) {
            net.execute {
                val began = SystemClock.elapsedRealtime()
                var by = ""
                fun viaGemini() = if (gKey.isNotBlank()) gemini.translate(gKey, text, context, tone)?.also { by = "${GeminiClient.MODEL}(ネット)" } else null
                fun viaDeepl() = if (dKey.isNotBlank()) deepl.translate(dKey, text, context, tone, english)?.also { by = "DeepL(ネット)" } else null
                val ja = (if (useLocal) local.translate(address, localModel, text, context, tone)?.also { by = "${localModel.substringAfterLast('/').removeSuffix(".gguf")}(PC)" } else null)
                    ?: (if (deeplFirst) viaDeepl() ?: viaGemini() else viaGemini() ?: viaDeepl())
                val ms = SystemClock.elapsedRealtime() - began
                main.post {
                    if (ja != null) { translated(by, ms); line.natural = true; line.updateJa(ja); startTicker() }
                    else translated("$MLKIT ※" + (if (useLocal) "ローカルLLM" else "翻訳API") + "は応答なし", 0)
                }
            }
        } else translated(MLKIT, 0)
        recentEnglish.addLast(text)
        while (recentEnglish.size > CONTEXT_LINES) recentEnglish.removeFirst()
    }

    // =====================================================================
    // 字幕の表示
    // =====================================================================
    // 表示する文:最新(話し中)が一番上に出て、古い行が下へ押し出されていく
    private fun visibleLines(): List<Line> {
        val all = mutableListOf<Line>()
        if (SHOW_PARTIAL && partialEn.isNotBlank()) all.add(Line(partialEn))
        val now = if (direct) DirectAudio.clock?.invoke() ?: Long.MIN_VALUE else 0L
        all.addAll(history.filter { !direct || it.shown || it.showAt <= now }.reversed())
        return all.take(MAX_LINES)
    }

    // 1組ごとに 上:訳(変換演出付き)/ 下:原文
    private fun renderLines() {
        val lines = visibleLines()
        val now = SystemClock.uptimeMillis()
        rows.forEachIndexed { i, r ->
            val line = lines.getOrNull(i)
            if (line == null) {
                r.row.visibility = View.GONE
                r.noise.progress = -1f
                return@forEachIndexed
            }
            r.row.visibility = View.VISIBLE
            if (Theme.pop) { renderPop(i, r, line, now, now - lines[0].born); return@forEachIndexed }
            val morphing = line.morphing(now)
            val p = (now - line.start).toFloat() / CyberDecode.DURATION

            // 変換中だけノイズを重ね、ときどき行を横にずらして残像を出す
            if (morphing) {
                r.noise.progress = p
                r.noise.invalidate()
                val glitch = Random(now / 120 * 3 + i).nextFloat() < 0.3f && p < 0.8f
                val dpx = resources.displayMetrics.density
                r.row.translationX = if (glitch) (if ((now / 120 + i) % 2 == 0L) 9f else -9f) * dpx else 0f
                r.ja.setShadowLayer(if (glitch) 1f else Theme.glow, if (glitch) -3f * dpx else 0f, 0f,
                    if (glitch) Theme.overlayNoise else Theme.enColor)
            } else if (r.noise.progress >= 0f) {
                r.noise.progress = -1f
                r.noise.invalidate()
                r.row.translationX = 0f
                r.ja.setShadowLayer(Theme.glow, 0f, 0f, Theme.enColor)
            }

            // 原文:変換し終わったら下に小さく出す
            r.en.text = "» " + line.en
            val converted = line.ja.isNotBlank() && (line.from != line.en || !morphing)
            r.en.visibility = if (SHOW_ORIGINAL_BELOW && converted && line.en.isNotBlank()) View.VISIBLE else View.GONE

            // 訳:届くまでは原文のまま → 届いたらその場で訳文へ変換されていく
            r.ja.text = when {
                line.ja.isBlank() -> CyberDecode.colored(line.en, Theme.enColor)
                morphing -> CyberDecode.frame(line.from, line.ja, p,
                    if (line.from == line.en) Theme.enColor else Theme.DIM_WHITE)
                else -> line.ja
            }
        }
        if (lines.isNotEmpty()) statusView.visibility = View.GONE
        nameTag?.apply {
            visibility = if (Theme.pop && lines.isNotEmpty()) View.VISIBLE else View.GONE
            text = speaker.takeIf { direct && it.isNotBlank() } ?: "CAPTION"
        }
    }

    // ペルソナ風:最新の文は吹き出しに1文字ずつ、前の文は互い違いの札。札の訳が変わるときは5色の帯が横切る
    private fun renderPop(i: Int, r: Row, line: Line, now: Long, newestAge: Long) {
        val dp = resources.displayMetrics.density
        val speaking = line.en == partialEn && line.ja.isBlank() && partialEn.isNotBlank()   // 話し中の英語
        if (line.born == 0L) { line.born = if (speaking) 1L else now; if (!speaking) line.no = lineNo++ }
        val balloon = i == 0
        r.row.translationX = if (balloon) PopMotion.slide(now - line.born, r.row.width.toFloat()) else 0f
        // 吹き出しから押し出された札は、上から降りてくる
        val drop = if (i == 1) (newestAge.toFloat() / PopMotion.ENTER).coerceIn(0f, 1f) else 1f
        r.row.translationY = (drop - 1f) * dp * 44
        r.row.alpha = drop

        val age = now - line.start
        val wiping = !balloon && line.ja.isNotBlank() && line.start > 0 && age < PopMotion.WIPE
        r.noise.progress = if (wiping) age.toFloat() / PopMotion.WIPE else -1f
        r.noise.invalidate()
        val before = wiping && age < PopMotion.WIPE / 2
        val text: CharSequence = when {
            before -> line.from
            line.ja.isBlank() -> line.en
            balloon -> Talk.typed(line.from, line.ja, age)
            else -> line.ja
        }
        if (text !is String || r.ja.text !is String || r.ja.text.toString() != text) r.ja.text = text
        r.en.text = line.en
        r.en.visibility = if (SHOW_ORIGINAL_BELOW && line.ja.isNotBlank() && !before && line.en.isNotBlank()) View.VISIBLE else View.GONE

        val look = if (balloon) 2 else line.no % 2
        if (r.look != look) {
            r.look = look
            r.stack.background = when (look) {
                2 -> TalkBalloon(dp, Theme.accent)
                1 -> TalkSlip(dp, Color.WHITE)
                else -> TalkSlip(dp, Pop.INK)
            }
            r.ja.setTextColor(if (look == 0) Theme.jaColor else Pop.INK)
            r.en.setTextColor(when (look) { 2 -> Talk.EN_ON_YELLOW; 1 -> Talk.EN_ON_WHITE; else -> Theme.enColor })
            if (!balloon) r.stack.layoutParams = (r.stack.layoutParams as LinearLayout.LayoutParams)
                .apply { marginStart = (dp * if (look == 1) 38 else 12).toInt() }
        }
    }

    // 行の余白や書体をテーマに合わせる
    private fun shapeRow(i: Int, r: Row) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val pop = Theme.pop
        val balloon = pop && i == 0
        val slip = pop && i > 0
        val wide = resources.configuration.smallestScreenWidthDp >= 600
        r.look = -1
        r.bar.visibility = if (pop || Theme.fx) View.GONE else View.VISIBLE
        r.row.setPadding(0, px(if (balloon) 0 else if (pop) 3 else 5), 0, px(if (balloon) 5 else if (pop) 3 else 5))
        r.row.translationX = 0f; r.row.translationY = 0f; r.row.alpha = 1f
        r.noise.progress = -1f
        // サイバーパンクは1文ずつパネルに載せ、最新の文だけ枠を光らせる
        if (!pop) r.stack.background = if (Theme.fx) CyberPanel(dp, Theme.PANEL, if (i == 0) Theme.accent else Theme.DIM2, dp * if (i == 0) 1.5f else 1f) else null
        // 札は文の長さに合わせ、それ以外は横幅いっぱい
        r.stack.layoutParams = LinearLayout.LayoutParams(if (slip) LinearLayout.LayoutParams.WRAP_CONTENT else 0,
            LinearLayout.LayoutParams.WRAP_CONTENT, if (slip) 0f else 1f)
        when {
            balloon -> r.texts.setPadding(px(42), px(24), px(48), px(20))
            slip -> r.texts.setPadding(px(14), px(6), px(22), px(9))
            Theme.fx -> r.texts.setPadding(px(16), px(6), px(16), px(8))
            else -> r.texts.setPadding(px(10), 0, 0, 0)
        }
        r.texts.rotation = if (balloon) -0.8f else 0f
        r.arrow.visibility = if (balloon) View.VISIBLE else View.GONE
        sized(r.ja, if (!pop) 28f else if (balloon) { if (wide) 28f else 22f } else if (wide) 19f else 16f)
        sized(r.en, if (!pop) 20f else if (balloon) { if (wide) 18f else 15f } else if (wide) 14f else 12f)
        r.en.typeface = if (pop) Typeface.DEFAULT_BOLD else if (Theme.fx) Typeface.MONOSPACE else Typeface.DEFAULT
        r.en.alpha = if (pop) 1f else 0.85f
    }

    // 色やテーマが変わったとき
    private fun applyColors() {
        Theme.load(prefs)
        restyle.forEach { it() }
        rows.forEachIndexed { i, it ->
            it.bar.setBackgroundColor(barColor(i))
            it.ja.setTextColor(Theme.jaColor)
            it.ja.setShadowLayer(Theme.glow, 0f, 0f, Theme.enColor)
            it.en.setTextColor(Theme.enColor)
            shapeRow(i, it)
        }
        if (::statusView.isInitialized) styleStatus()
        // 背景もテーマの色に(最小化中で透明のときはそのまま)
        overlay?.let { if (!transparent) it.background = windowBackground() }
        renderLines()
    }

    // お知らせの文字(ペルソナ4風では黒い札に載せる)
    private fun styleStatus() {
        val pad = (12 * resources.displayMetrics.density).toInt()
        statusView.setTextColor(Theme.accent)
        statusView.background = if (Theme.pop) buttonBackground(Color.WHITE, 1) else null
        if (Theme.pop) statusView.setPadding(pad, pad * 2 / 3, pad * 3 / 2, pad) else statusView.setPadding(0, 0, 0, 0)
    }

    // 行の左の線。ペルソナ4風では、線の色を変えていなければ行ごとに色を変える
    private fun barColor(i: Int) =
        if (Theme.pop && Theme.accent == Pop.YELLOW) Pop.ROW_COLORS[i % Pop.ROW_COLORS.size] else Theme.accent

    private fun windowBackground(): Drawable =
        if (Theme.pop) TalkBackdrop(resources.displayMetrics.density)
        else if (Theme.fx) CyberBackdrop(resources.displayMetrics.density, 0f) else ColorDrawable(Theme.BG)

    // 字幕ウィンドウのボタンの背景
    private fun buttonBackground(color: Int, seed: Int): Drawable =
        if (Theme.pop) PopCard(resources.displayMetrics.density, Theme.MENU_BG, color, seed)
        else if (Theme.fx) CyberPanel(resources.displayMetrics.density, Theme.MENU_BG, color, resources.displayMetrics.density * 1.3f)
        else GradientDrawable().apply { setColor(Theme.MENU_BG); setStroke(3, color); if (!Theme.fx) cornerRadius = 6 * resources.displayMetrics.density }

    private var onScreenChanged: (() -> Unit)? = null
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!closed) onScreenChanged?.invoke()
    }

    private fun fontScale() = prefs.getFloat(Prefs.FONT_SCALE, 1f)

    // 文字サイズを設定に合わせる(あとで変わったときのために覚えておく)
    private fun sized(v: TextView, base: Float): TextView {
        sizedViews[v] = base
        v.textSize = base * fontScale()
        return v
    }

    private fun setStatus(s: String) {
        main.post {
            if (::statusView.isInitialized) {
                statusView.text = s
                statusView.visibility = View.VISIBLE
            }
        }
    }

    // =====================================================================
    // 字幕ウィンドウを作る(字幕ウィンドウモード:画面に浮かべる / アプリ内YouTube:画面に組み込む)
    // =====================================================================
    @SuppressLint("ClickableViewAccessibility")
    private fun showCaptionWindow() {
        Theme.load(prefs)
        val w = getSystemService(WindowManager::class.java)
        wm = w
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = windowBackground()   // 透過させない
            if (embed) setPadding(24, 16, 24, 16) else setPadding(px(FRAME + 7), px(FRAME + 4), px(FRAME + 7), px(FRAME + 4))
        }
        // 字幕の中身(最小化のときに丸ごと隠す)
        val content = CaptionColumn(this)
        box.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // 今使っている音声認識や翻訳が流れる帯
        val engineBar = EngineTicker(this) { engines() }
        box.addView(engineBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(4) })
        // 最小化したときに出る札(タップで元に戻す)。枠はウィンドウと同じ二重の枠
        val chip = TextView(this).apply {
            sized(this, 24f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val style = {
                setBackgroundColor(Theme.accent); setTextColor(Theme.BG)
                text = android.text.SpannableString("字幕\nタップで開く").apply {
                    setSpan(android.text.style.RelativeSizeSpan(0.6f), 3, length, 0)
                }
            }
            style(); restyle.add(style)
            setPadding(px(20), px(10), px(20), px(12))
            visibility = View.GONE
        }
        box.addView(chip)
        // 大きさを変えるつまみ(一番下。中央は高さだけ、右下の角は幅と高さ)
        val grip = ResizeGrip(this, corner = false)
        val corner = ResizeGrip(this, corner = true)
        val handle = FrameLayout(this).apply {
            addView(grip, FrameLayout.LayoutParams(px(96), px(30), Gravity.CENTER))
            addView(corner, FrameLayout.LayoutParams(px(56), px(38), Gravity.BOTTOM or Gravity.END))
            listOf(grip, corner).forEach { g ->
                val style = { g.background = buttonBackground(Theme.accent, 0); g.invalidate() }
                style(); restyle.add(style)
            }
        }
        box.addView(handle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(4) })

        // お知らせ(準備中・エラーなど)
        statusView = TextView(this).apply {
            setTextColor(Theme.accent); text = "字幕を起動中…"
            sized(this, 20f)
            typeface = if (Theme.pop) Typeface.DEFAULT_BOLD else if (Theme.fx) Typeface.MONOSPACE else Typeface.DEFAULT
        }
        styleStatus()
        content.addView(statusView)

        // ---------- ミニ設定(常に表示) ----------
        var minimized = false
        var setMinimized: (Boolean) -> Unit = {}
        fun menuButton(label: String, color: () -> Int, onTap: () -> Unit) = TextView(this).apply {
            text = label
            sized(this, 16f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val style = { background = buttonBackground(color(), 0); setTextColor(color()) }
            style(); restyle.add(style)
            if (Theme.pop) setPadding(px(12), px(6), px(14), px(9)) else setPadding(24, 12, 24, 12)
            setOnClickListener { onTap() }
        }
        fun changeSize(delta: Float) =
            prefs.edit().putFloat(Prefs.FONT_SCALE, (fontScale() + delta).coerceIn(0.5f, 1.5f)).apply()
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 8, 0, 8)
        }
        // 狭いスマホでも END まで見えるよう、少し小さくする
        val narrow = resources.configuration.smallestScreenWidthDp < 600
        val between = if (narrow) px(3) else 16
        // 英字のボタン。テーマで形が違うので両方を置き、使うほうだけを見せる
        fun word(label: String, pop: Int, color: () -> Int, onTap: () -> Unit) {
            val a = PopWord(this, label, false, tall = if (narrow) 34 else 40, color = pop).apply { setOnClickListener { onTap() } }
            val b = menuButton(label, color, onTap)
            val style = {
                a.visibility = if (Theme.pop) View.VISIBLE else View.GONE
                b.visibility = if (Theme.pop) View.GONE else View.VISIBLE
            }
            style(); restyle.add(style)
            for (v in listOf(a, b)) menu.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = between })
        }
        // 文字の大きさ:小さい A と大きい A。ボタン自体は同じ大きさで、文字の拡大率にも左右されない
        fun sizeButton(sign: String, letter: Int, note: String, delta: Float) = TextView(this).apply {
            text = android.text.SpannableString("A$sign").apply {
                setSpan(android.text.style.AbsoluteSizeSpan(letter, true), 0, 1, 0)
                setSpan(android.text.style.AbsoluteSizeSpan(15, true), 1, 2, 0)
            }
            contentDescription = note
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            val style = { background = buttonBackground(Theme.CYAN, 0); setTextColor(Theme.CYAN) }
            style(); restyle.add(style)
            setPadding(0, 0, 0, 0)
            setOnClickListener { changeSize(delta) }
        }
        fun sizeGap() = LinearLayout.LayoutParams(px(if (narrow) 47 else 58), px(if (narrow) 38 else 42)).apply { marginStart = between }
        menu.addView(sizeButton("−", 12, "文字を小さく", -0.1f), sizeGap())
        menu.addView(sizeButton("+", if (narrow) 25 else 28, "文字を大きく", 0.1f), sizeGap())
        word("CONFIG", Pop.BLUE, { Theme.CYAN }) {
            // 開いている間は字幕が最小化され、閉じると元に戻る(SettingsActivity 側で切り替え)
            startActivity(Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SettingsActivity.EXTRA_FROM_OVERLAY, !embed))   // 字幕ウィンドウなら閉じたらYouTubeへ
        }
        if (!embed) word("MINI", Pop.YELLOW, { Theme.YELLOW }) { setMinimized(true) }
        // アプリ内の再生画面には、上に END がある
        if (!direct) word("END", END_RED, { Theme.RED }) {
            stopSelf()
            MainActivity.current?.finishAndRemoveTask()   // アプリの画面が残っていれば閉じる
        }
        // 幅の狭いスマホでは横にスクロールできる
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(menu) })

        // 吹き出しに重ねる名札(ペルソナ風だけ)
        val chipSize = px(if (resources.configuration.smallestScreenWidthDp >= 600) 27 else 22)
        nameTag = TalkName(this, chipSize.toFloat()).apply { visibility = View.GONE; translationZ = 1f }
        content.addView(nameTag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = px(18); bottomMargin = -chipSize * 3 / 4 })

        // ---------- 字幕の行(縦ライン+訳+原文、変換中はノイズを重ねる) ----------
        repeat(MAX_LINES) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(5), 0, px(5))
                visibility = View.GONE
            }
            val bar = View(this).apply { setBackgroundColor(barColor(it)) }
            val ja = TextView(this).apply {
                setTextColor(Theme.jaColor); sized(this, 28f)
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(Theme.glow, 0f, 0f, Theme.enColor)   // ネオンの発光
            }
            val en = TextView(this).apply {
                setTextColor(Theme.enColor); sized(this, 20f)
                typeface = Typeface.MONOSPACE
                alpha = 0.85f
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(10), 0, 0, 0)
                addView(ja); addView(en)
            }
            val noise = NoiseView(this)
            val arrow = TalkArrow(this)
            val stack = FrameLayout(this).apply {
                addView(texts)
                addView(arrow, FrameLayout.LayoutParams(px(26), px(24), Gravity.BOTTOM or Gravity.END).apply { marginEnd = px(18); bottomMargin = px(10) })
                addView(noise, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            row.addView(bar, LinearLayout.LayoutParams(px(if (Theme.pop) 6 else 3), LinearLayout.LayoutParams.MATCH_PARENT))
            row.addView(stack, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            content.addView(row)
            rows.add(Row(row, bar, ja, en, noise, texts, stack, arrow).also { r -> shapeRow(it, r) })
            if (it == 0) content.always = row
        }

        overlay = box
        if (embed) {
            // アプリ内YouTube:画面の下半分に組み込む(位置・大きさの調整はしない)
            handle.visibility = View.GONE
            embeddedView = box
            onEmbeddedReady?.invoke(box)
            return
        }

        // ---------- 浮かぶウィンドウ(位置・大きさ・最小化) ----------
        // 高さは画面に対する割合。収まらない古い行は下からはみ出して見えなくなる
        var screenW = resources.displayMetrics.widthPixels
        var screenH = resources.displayMetrics.heightPixels
        val full = WindowManager.LayoutParams.MATCH_PARENT
        // 幅は画面いっぱいか、画面に対する割合
        fun savedWidth(): Int {
            val r = Prefs.windowWidth(prefs)
            return if (r >= 0.98f) full else maxOf((screenW * r).toInt(), minOf(px(280), screenW))
        }
        var windowW = savedWidth()
        fun frame() {   // 浮いているウィンドウだとわかるように、テーマの2色の太い枠で二重に囲む
            fun line(color: Int) = GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(px(FRAME / 2), color) }
            box.foreground = LayerDrawable(arrayOf(line(Theme.frameOuter), line(Theme.frameInner))).apply {
                val d = px(FRAME / 2)
                setLayerInset(1, d, d, d, d)
            }
        }
        frame(); restyle.add { frame() }
        var windowH = (screenH * prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO)).toInt()
        val lp = WindowManager.LayoutParams(
            windowW, windowH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START; y = minOf(600, screenH - windowH)
            if (windowW != full) x = (screenW - windowW) / 2
        }
        // キーボードが出ている間は、その上に収める(収まらないときは低くする)
        var keyboardTop = Int.MAX_VALUE   // キーボードの上端(lp.y と同じ基準)
        var openY = 0                     // キーボードが出る前の縦の位置
        fun relayout() {
            if (keyboardTop != Int.MAX_VALUE) {
                val h = if (minimized) box.height else minOf(windowH, keyboardTop)
                if (!minimized) lp.height = h
                lp.y = lp.y.coerceIn(0, maxOf(0, keyboardTop - h))
            }
            w.updateViewLayout(box, lp)
        }
        // 画面の外へ出て、つかめなくなるのを防ぐ
        fun keepInside() {
            lp.x = if (minimized || windowW == full) 0 else lp.x.coerceIn(0, maxOf(0, screenW - windowW))
            lp.y = lp.y.coerceIn(0, maxOf(0, screenH - px(120)))
        }

        // 最小化:字幕を隠して、右上に小さなチップだけを出す(翻訳は裏で続ける)
        var openX = 0   // 最小化する前の横の位置
        setMinimized = { on ->
            if (on && !minimized) openX = lp.x
            minimized = on
            content.visibility = if (on) View.GONE else View.VISIBLE
            chip.visibility = if (on) View.VISIBLE else View.GONE
            engineBar.visibility = if (on) View.GONE else View.VISIBLE
            handle.visibility = if (on) View.GONE else View.VISIBLE
            (content.layoutParams as LinearLayout.LayoutParams).apply {
                height = if (on) LinearLayout.LayoutParams.WRAP_CONTENT else 0
                weight = if (on) 0f else 1f
            }
            transparent = on
            box.background = if (on) null else windowBackground()
            val padX = px(if (on) FRAME else FRAME + 7)
            val padY = px(if (on) FRAME else FRAME + 4)
            box.setPadding(padX, padY, padX, padY)
            lp.width = if (on) WindowManager.LayoutParams.WRAP_CONTENT else windowW
            lp.height = if (on) WindowManager.LayoutParams.WRAP_CONTENT else windowH
            lp.gravity = if (on) Gravity.TOP or Gravity.END else Gravity.TOP or Gravity.START
            lp.x = openX
            keepInside(); frame()
            relayout()
        }

        setOverlayMinimized = { on -> main.post { setMinimized(on) } }

        // 最小化中はタップで元に戻す
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (minimized) setMinimized(false)
                return true
            }
        })

        fun saveSize() = prefs.edit().putFloat(Prefs.WINDOW_RATIO, windowH.toFloat() / screenH)
            .putFloat(Prefs.WINDOW_WIDTH_NOW, if (windowW == full) 1f else windowW.toFloat() / screenW).apply()

        // 2本指で大きさを変える(つまむと小さく、開くと大きく。ウィンドウの真ん中は動かさない)
        // ウィンドウ自体が動くので、指の間隔は画面の座標で測る
        var pinching = false   // 2本目の指が触れてから、全部の指が離れるまで
        var pinchSpan = 1f
        var pinchW = 0
        var pinchH = 0
        var pinchX = 0
        var pinchY = 0
        fun span(e: MotionEvent) = maxOf(1f, kotlin.math.hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0)))
        fun pinch(e: MotionEvent) {
            when (e.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && !minimized) {
                    pinching = true
                    pinchSpan = span(e); pinchW = box.width; pinchH = lp.height
                    pinchX = lp.x + pinchW / 2; pinchY = lp.y + pinchH / 2
                }
                MotionEvent.ACTION_MOVE -> if (pinching && e.pointerCount == 2) {
                    val k = span(e) / pinchSpan
                    val wantW = (pinchW * k).toInt().coerceIn(minOf(px(280), screenW), screenW)
                    windowW = if (wantW >= screenW * 0.98f) full else wantW
                    windowH = (pinchH * k).toInt().coerceIn((screenH * 0.15f).toInt(), (screenH * 0.95f).toInt())
                    lp.width = windowW; lp.height = windowH
                    lp.x = pinchX - wantW / 2; lp.y = pinchY - windowH / 2
                    keepInside(); relayout()
                    openY = lp.y
                }
            }
        }

        // ドラッグで移動(幅を狭めているときは左右にも動く)
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        box.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            pinch(e)
            if (pinching) {
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { pinching = false; saveSize() }
            } else when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = lp.x; startY = lp.y; touchX = e.rawX; touchY = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - touchX).toInt()
                    lp.y = startY + (e.rawY - touchY).toInt()
                    keepInside(); relayout()
                    openY = lp.y   // 自分で動かしたら、キーボードを閉じてもその位置のまま
                }
            }
            true
        }

        // つまみをドラッグして大きさを変える(指を離したら保存)
        var resizeX = 0f
        var resizeY = 0f
        var resizeW = 0
        var resizeH = 0
        fun resizer(wide: Boolean) = View.OnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { resizeX = e.rawX; resizeY = e.rawY; resizeW = box.width; resizeH = lp.height }
                MotionEvent.ACTION_MOVE -> {
                    windowH = (resizeH + (e.rawY - resizeY)).toInt()
                        .coerceIn((screenH * 0.15f).toInt(), (screenH * 0.95f).toInt())
                    lp.height = windowH
                    if (wide) {
                        val room = screenW - lp.x
                        val want = (resizeW + (e.rawX - resizeX)).toInt().coerceIn(minOf(px(280), room), room)
                        windowW = if (want >= screenW * 0.98f) full else want
                        lp.width = windowW
                    }
                    relayout()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> saveSize()
            }
            true
        }
        grip.setOnTouchListener(resizer(false))
        corner.setOnTouchListener(resizer(true))
        // 端末の向きが変わったら、同じ割合で大きさを決め直す
        onScreenChanged = {
            screenW = resources.displayMetrics.widthPixels
            screenH = resources.displayMetrics.heightPixels
            windowW = savedWidth()
            windowH = (screenH * prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO)).toInt()
            if (!minimized) { lp.width = windowW; lp.height = windowH }
            keepInside(); relayout()
        }
        // 設定画面のスライダーで高さを変えたとき
        applyWindowRatio = { r ->
            windowH = (screenH * r).toInt()
            if (!minimized) { lp.height = windowH; relayout() }
        }

        w.addView(box, lp)
        watchKeyboard(w) { top ->
            if (closed || !box.isAttachedToWindow) return@watchKeyboard
            if (top == null) {
                if (keyboardTop == Int.MAX_VALUE) return@watchKeyboard
                keyboardTop = Int.MAX_VALUE
                lp.y = openY
                if (!minimized) lp.height = windowH
            } else {
                if (keyboardTop == Int.MAX_VALUE) openY = lp.y
                // 画面の座標と lp.y のずれ(ステータスバーのぶん)を引く
                val at = IntArray(2).also { box.getLocationOnScreen(it) }
                keyboardTop = maxOf(px(120), top - (at[1] - lp.y))
            }
            relayout()
        }
    }

    // キーボードの出入りを知る:見えない細い窓を重ね、その高さの変化を見る(権限はいらない)
    private var keyboardProbe: View? = null
    private fun watchKeyboard(w: WindowManager, onChange: (Int?) -> Unit) {
        val probe = View(this)
        // キーボードが出ると、この窓だけが低くなる。画面の下に大きく空いたら、キーボードが出ているとみなす
        probe.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.post {
                val real = android.graphics.Point().also { @Suppress("DEPRECATION") w.defaultDisplay.getRealSize(it) }
                val bottom = IntArray(2).also { v.getLocationOnScreen(it) }[1] + v.height
                onChange(if (real.y - bottom > 120 * resources.displayMetrics.density) bottom else null)
            }
        }
        @Suppress("DEPRECATION")
        val lp = WindowManager.LayoutParams(1, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSPARENT).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        w.addView(probe, lp)
        keyboardProbe = probe
    }
}

// アプリ内の再生画面と字幕サービスの受け渡し(画面共有を使わないモード)
object DirectAudio {
    // 16kHz モノラル 0.1秒ぶんの音と、その動画内での時刻。空の pcm は「再生位置が変わった」の印
    class Chunk(val pcm: ShortArray, val atMs: Long)

    val queue = LinkedBlockingQueue<Chunk>()
    @Volatile var offsetMs = 0L                 // Chunk の時刻を clock と同じ基準に直す値
    @Volatile var clock: (() -> Long?)? = null  // 画面に出ている動画の今の時刻(メインスレッドで呼ぶ)

    fun reset() { queue.clear(); queue.add(Chunk(ShortArray(0), 0)) }
}

// 字幕ウィンドウの大きさを変えるつまみ(中央は横線3本、右下の角は斜めの両矢印)
private class ResizeGrip(ctx: android.content.Context, private val corner: Boolean) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp * 3; style = android.graphics.Paint.Style.STROKE; strokeJoin = android.graphics.Paint.Join.MITER
    }

    override fun onDraw(c: android.graphics.Canvas) {
        p.color = Theme.accent
        val x = width / 2f - dp
        val y = height / 2f - if (Theme.pop) dp * 1.5f else 0f
        if (corner) {
            val r = dp * 9
            val a = dp * 8
            c.drawLine(x - r + dp, y - r + dp, x + r - dp, y + r - dp, p)
            c.drawPath(android.graphics.Path().apply {
                moveTo(x - r, y - r + a); lineTo(x - r, y - r); lineTo(x - r + a, y - r)
                moveTo(x + r, y + r - a); lineTo(x + r, y + r); lineTo(x + r - a, y + r)
            }, p)
        } else for (i in -1..1) c.drawLine(x - dp * 20, y + i * dp * 6, x + dp * 20, y + i * dp * 6, p)
    }
}

private val END_RED = Color.rgb(255, 77, 58)
