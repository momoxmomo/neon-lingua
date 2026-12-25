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

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_DIRECT = "direct" // true:アプリ内の再生画面から音を直接受け取る(画面共有は使わない)
        const val EXTRA_EMBED = "embed"   // true:アプリ内YouTubeの画面の下に字幕を表示する

        // アプリ内YouTubeモード:字幕の画面を渡す/終了を知らせる
        var embeddedView: View? = null
        var onEmbeddedReady: ((View) -> Unit)? = null
        var onStopped: (() -> Unit)? = null
        // 字幕ウィンドウの最小化/元に戻す(設定画面を開いている間は最小化する)
        var setOverlayMinimized: ((Boolean) -> Unit)? = null

        private const val CH_ID = "caption"
        private const val SAMPLE_RATE = 16000
        private const val MAX_WORDS = 22               // 話し続ける配信を区切る語数
        // PCで聞き取り直すときは早めに区切る(SOFT語を超えたら音の切れ目で、HARD語で必ず)
        private const val SOFT_WORDS = 9
        private const val HARD_WORDS = 15
        private const val RESET = -100
        private const val MAX_SEGMENT = SAMPLE_RATE * 14   // 1文としてためる音声の上限
        private const val PRE_ROLL = SAMPLE_RATE * 2       // 話し始めの前に残しておく音声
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
    private var model: Model? = null
    private var translator: Translator? = null
    @Volatile private var translatorReady = false
    private val net = Executors.newSingleThreadExecutor()
    private val deepl = DeepLClient()
    private val gemini = GeminiClient()
    private val local = LocalLlmClient()
    private val whisper = WhisperClient()

    // ---------- 字幕の内容 ----------
    // 1文ぶんの字幕。訳が入れ替わるたびに変換演出を始める
    private class Line(var en: String, val showAt: Long = 0L) {   // showAt:動画のこの時刻になったら出す
        var shown = false
        var ja = ""
        var natural = false   // ローカルLLM / Gemini / DeepL の訳が届いたか
        var from = ""         // 演出の開始時の文
        var start = 0L        // 演出の開始時刻
        var born = 0L         // 最初に画面に出た時刻
        private val duration get() = if (Theme.pop) PopMotion.WIPE else CyberDecode.DURATION
        fun entering(now: Long) = Theme.pop && now - born < PopMotion.ENTER
        fun updateJa(newJa: String) {
            from = if (ja.isBlank()) en else ja
            ja = newJa
            start = SystemClock.uptimeMillis()
        }
        fun morphing(now: Long) = ja.isNotBlank() && start > 0 && now - start < duration
    }
    private val history = ArrayDeque<Line>()           // 確定した文
    private val recentEnglish = ArrayDeque<String>()   // 文脈用の直前の英文
    private var lastPartial = ""
    private var partialEn = ""                         // 話し中の英語

    // ---------- 字幕の画面 ----------
    private class Row(val row: LinearLayout, val bar: View, val ja: TextView, val en: TextView, val noise: NoiseView,
                      val texts: LinearLayout, val stack: FrameLayout) {
        var look = -1   // ペルソナ4風の札の種類(変わったときだけ塗り直す)
    }
    private val rows = mutableListOf<Row>()
    private val sizedViews = mutableListOf<Pair<TextView, Float>>()   // 文字, 基準サイズ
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
            key.startsWith("color_") || key == Prefs.SCANLINE_FX || key == Prefs.THEME -> main.post { applyColors() }
            key == Prefs.WINDOW_RATIO ->
                main.post { applyWindowRatio?.invoke(prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO)) }
            key == Prefs.FONT_SCALE ->
                main.post { val sc = fontScale(); sizedViews.forEach { (v, base) -> v.textSize = base * sc } }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        prefs = Prefs.of(this)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        direct = intent?.getBooleanExtra(EXTRA_DIRECT, false) ?: false
        embed = direct || intent?.getBooleanExtra(EXTRA_EMBED, false) ?: false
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

        setStatus("モデルを準備中…")
        prepareTranslator()
        if (Prefs.useLocal(prefs)) local.warmUp(Prefs.localAddress(prefs), Prefs.localModel(prefs))
        StorageService.unpack(this, "model-en-us", "model",
            { m -> model = m; if (direct) startDirect() else startCapture() },
            { e -> setStatus("音声認識モデルの読み込みに失敗: ${e.message}") })
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        setOverlayMinimized = null
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        running = false
        main.removeCallbacks(ticker)
        main.removeCallbacks(dueCheck)
        worker?.join(500)
        audioRecord?.run { try { stop() } catch (_: Exception) {}; release() }
        projection?.stop()
        net.shutdownNow()
        translator?.close()
        model?.close()
        overlay?.let {
            if (embed) (it.parent as? ViewGroup)?.removeView(it)
            else try { wm?.removeView(it) } catch (_: Exception) {}
        }
        embeddedView = null
        onStopped?.invoke()
        super.onDestroy()
    }

    // 通知(フォアグラウンドサービスに必須)
    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ID, "ライブ翻訳", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, CH_ID)
            .setContentTitle("ライブ翻訳字幕を表示中")
            .setContentText("終了するには字幕の「■ 終了」")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    // =====================================================================
    // 音声の取り込み + 文字起こし(Vosk、端末内)
    // =====================================================================
    @SuppressLint("MissingPermission")
    private fun startCapture() {
        val proj = projection ?: run { setStatus("取り込みの許可が無効になりました"); return }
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
        setStatus("待機中…ライブを再生してください")
        recognize { record.read(it, 0, it.size) }
    }

    // アプリ内の再生画面から届く音を使う。動画より先に届くので、訳は時刻が来るまで待たせておく
    private fun startDirect() {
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
            val buf = ShortArray(SAMPLE_RATE / 10)   // 0.1秒ずつ読む(小さいほど低遅延)
            var silentSince = System.currentTimeMillis()
            var warned = false
            while (running) {
                val n = read(buf)
                if (n == RESET) {                     // 再生位置が変わった:前の文を捨てる
                    rec.reset(); segment.take(); loud = 0.0; speechAt = -1L
                    main.post { history.clear(); recentEnglish.clear(); renderLines() }
                }
                if (n <= 0) continue
                val usePc = Prefs.useWhisper(prefs)
                val level = rms(buf, n)
                segment.add(buf, n)

                // 無音チェック:取り込みを拒否されていると、ずっと無音になる
                if (level > 50) {
                    silentSince = System.currentTimeMillis(); warned = false
                } else if (!direct && !warned && System.currentTimeMillis() - silentSince > 8000) {
                    warned = true
                    setStatus("音声が取れていません(再生中ならYouTube側で拒否されている可能性？)")
                }

                fun finish(text: String) {
                    val pcm = segment.take()
                    val at = if (!direct) 0L else DirectAudio.offsetMs + (if (speechAt >= 0) speechAt else chunkAt)
                    loud = 0.0
                    speechAt = -1L
                    onFinal(text, if (usePc) pcm else null, at)
                }
                if (rec.acceptWaveForm(buf, n)) {
                    finish(JSONObject(rec.result).optString("text"))
                } else {
                    val partial = JSONObject(rec.partialResult).optString("partial")
                    if (partial.isBlank()) segment.keepLast(PRE_ROLL)
                    else if (speechAt < 0) speechAt = chunkAt - 400   // 認識は少し遅れて始まる
                    loud = maxOf(loud * 0.98, level)
                    // 切れ目なく話し続ける配信向け:一定の語数で強制的に区切る
                    val words = partial.split(" ").size
                    // 先読みの長さに収まるように、長い文は7秒で区切る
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
        if (direct || !SHOW_PARTIAL || text.isBlank() || text == lastPartial) return
        lastPartial = text
        main.post { partialEn = text; startTicker() }
    }

    private fun onFinal(text: String, pcm: ShortArray?, showAt: Long) {
        lastPartial = ""
        if (text.isBlank()) return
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
                .addOnFailureListener { setStatus("翻訳モデルのダウンロードに失敗: ${it.message}") }
        }
    }

    // 確定した文:端末内の聞き取りをすぐ出し、PCの Whisper が使えるなら聞き取り直してから訳す
    private fun addLine(text: String, pcm: ShortArray?, showAt: Long) {
        val line = Line(text, showAt)
        history.addLast(line)
        while (history.size > MAX_LINES + (if (direct) 12 else 0)) history.removeFirst()
        partialEn = ""
        startTicker()
        if (pcm == null) { translateLine(line, true); return }

        val address = Prefs.whisperAddress(prefs)
        net.execute {
            val heard = whisper.transcribe(address, pcm)
            main.post {
                if (!running) return@post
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

        // 優先順:ローカルLLM(PCで動く)→ Gemini(口語に強い)→ DeepL → ML Kit のまま
        // 設定でオフにしたAPIは使わない。直前の英文を文脈として渡す
        val context = recentEnglish.joinToString("\n")
        val gKey = if (prefs.getBoolean(Prefs.USE_GEMINI, true)) Prefs.geminiKey(prefs) else ""
        val dKey = if (prefs.getBoolean(Prefs.USE_DEEPL, true)) Prefs.deeplKey(prefs) else ""
        val tone = Prefs.tone(prefs)
        val useLocal = Prefs.useLocal(prefs)
        val address = Prefs.localAddress(prefs)
        val localModel = Prefs.localModel(prefs)
        if (useLocal || gKey.isNotBlank() || dKey.isNotBlank()) {
            net.execute {
                val ja = (if (useLocal) local.translate(address, localModel, text, context, tone) else null)
                    ?: (if (gKey.isNotBlank()) gemini.translate(gKey, text, context, tone) else null)
                    ?: (if (dKey.isNotBlank()) deepl.translate(dKey, text, context, tone) else null)
                if (ja != null) main.post { line.natural = true; line.updateJa(ja); startTicker() }
            }
        }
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
            if (Theme.pop) { renderPop(i, r, line, now); return@forEachIndexed }
            val morphing = line.morphing(now)
            val p = (now - line.start).toFloat() / CyberDecode.DURATION

            // 変換中だけノイズを重ね、ときどき行を横にずらして残像を出す
            if (morphing && Theme.scanlineFx) {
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
    }

    // ペルソナ4風:傾いた札で飛び込み、5色の帯が横切ると訳に変わる
    private fun renderPop(i: Int, r: Row, line: Line, now: Long) {
        val speaking = line.en == partialEn && line.ja.isBlank() && partialEn.isNotBlank()   // 話し中の英語
        if (line.born == 0L) line.born = if (speaking) 1L else now
        r.row.translationX = if (Theme.scanlineFx) PopMotion.slide(now - line.born, r.row.width.toFloat()) else 0f

        val p = (now - line.start).toFloat() / PopMotion.WIPE
        val wiping = line.morphing(now) && Theme.scanlineFx
        r.noise.progress = if (wiping) p else -1f
        r.noise.invalidate()
        val text = if (wiping && p < 0.5f) line.from else line.ja.ifBlank { line.en }
        if (r.ja.text.toString() != text) r.ja.text = text
        val done = line.ja.isNotBlank() && !(wiping && p < 0.5f)
        r.en.text = line.en
        r.en.visibility = if (SHOW_ORIGINAL_BELOW && done && line.en.isNotBlank()) View.VISIBLE else View.GONE

        // 最新の文は白い札、古い文は黒い札
        val newest = line === history.lastOrNull { it.born > 0 }
        val look = if (speaking) 2 else if (newest) 1 else 0
        if (r.look != look) {
            r.look = look
            val color = Pop.ROW_COLORS[i % Pop.ROW_COLORS.size]
            val dp = resources.displayMetrics.density
            r.stack.background = when (look) {
                1 -> PopCard(dp, Color.WHITE, Pop.INK, i)
                2 -> PopCard(dp, Theme.accent, Pop.INK, i)
                else -> PopCard(dp, Pop.INK, Color.WHITE, i)
            }
            r.ja.setTextColor(if (look == 0) Theme.jaColor else Pop.INK)
            r.en.setTextColor(if (look == 1) Pop.ORANGE else if (Theme.enColor == Pop.YELLOW) color else Theme.enColor)
        }
    }

    // 行の余白や書体をテーマに合わせる
    private fun shapeRow(r: Row) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val pop = Theme.pop
        r.look = -1
        r.bar.visibility = if (pop) View.GONE else View.VISIBLE
        r.row.setPadding(0, px(if (pop) 2 else 5), 0, px(if (pop) 2 else 5))
        r.row.translationX = 0f
        r.noise.progress = -1f
        if (!pop) r.stack.background = null
        r.texts.setPadding(px(if (pop) 16 else 10), px(if (pop) 7 else 0), px(if (pop) 18 else 0), px(if (pop) 12 else 0))
        r.en.typeface = if (pop) Typeface.DEFAULT_BOLD else Typeface.MONOSPACE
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
            shapeRow(it)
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
        if (Theme.pop) PopWindow(resources.displayMetrics.density) else ColorDrawable(Theme.BG)

    // 字幕ウィンドウのボタンの背景
    private fun buttonBackground(color: Int, seed: Int): Drawable =
        if (Theme.pop) PopCard(resources.displayMetrics.density, Theme.MENU_BG, color, seed)
        else GradientDrawable().apply { setColor(Theme.MENU_BG); setStroke(3, color) }

    private fun fontScale() = prefs.getFloat(Prefs.FONT_SCALE, 1f)

    // 文字サイズを設定に合わせる(あとで変わったときのために覚えておく)
    private fun sized(v: TextView, base: Float): TextView {
        sizedViews.add(v to base)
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
            setPadding(24, 16, 24, 16)
        }
        // 字幕の中身(最小化のときに丸ごと隠す)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // 最小化したときに出る小さなチップ(タップで元に戻す)
        val chip = TextView(this).apply {
            text = "◤ 字幕"
            sized(this, 16f)
            setTextColor(Theme.accent)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            val style = { background = buttonBackground(Theme.accent, 0); setTextColor(Theme.accent) }
            style(); restyle.add(style)
            if (Theme.pop) setPadding(px(12), px(6), px(14), px(9)) else setPadding(24, 12, 24, 12)
            visibility = View.GONE
        }
        box.addView(chip)
        // 高さを変えるつまみ(一番下)
        val handle = TextView(this).apply {
            text = "═══"
            gravity = Gravity.CENTER
            textSize = 14f
            val style = { setTextColor(if (Theme.pop) Pop.INK else Theme.accent) }
            style(); restyle.add(style)
            setPadding(0, 6, 0, 6)
        }
        box.addView(handle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // お知らせ(準備中・エラーなど)
        statusView = TextView(this).apply {
            setTextColor(Theme.accent); text = "▶ 準備中…"
            sized(this, 20f)
            typeface = Typeface.MONOSPACE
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
            val seed = label.length
            val style = { background = buttonBackground(color(), seed); setTextColor(color()) }
            style(); restyle.add(style)
            if (Theme.pop) setPadding(px(12), px(6), px(14), px(9)) else setPadding(24, 12, 24, 12)
            setOnClickListener { onTap() }
        }
        fun changeSize(delta: Float) =
            prefs.edit().putFloat(Prefs.FONT_SCALE, (fontScale() + delta).coerceIn(0.5f, 1.5f)).apply()
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, 8, 0, 8)
        }
        val gap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = 16 }
        menu.addView(menuButton("A−", { Theme.CYAN }) { changeSize(-0.1f) }, gap)
        menu.addView(menuButton("A＋", { Theme.CYAN }) { changeSize(0.1f) }, gap)
        menu.addView(menuButton("⚙ 設定", { Theme.CYAN }) {
            // 開いている間は字幕が最小化され、閉じると元に戻る(SettingsActivity 側で切り替え)
            startActivity(Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SettingsActivity.EXTRA_FROM_OVERLAY, !embed))   // 字幕ウィンドウなら閉じたらYouTubeへ
        }, gap)
        if (!embed) menu.addView(menuButton("▁ 最小化", { Theme.YELLOW }) { setMinimized(true) }, gap)
        menu.addView(menuButton("■ 終了", { Theme.RED }) {
            stopSelf()
            MainActivity.current?.finishAndRemoveTask()   // アプリの画面が残っていれば閉じる
        }, gap)
        // 幅の狭いスマホでは横にスクロールできる
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(menu) })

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
            val stack = FrameLayout(this).apply {
                addView(texts)
                addView(noise, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            row.addView(bar, LinearLayout.LayoutParams(px(if (Theme.pop) 6 else 3), LinearLayout.LayoutParams.MATCH_PARENT))
            row.addView(stack, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            content.addView(row)
            rows.add(Row(row, bar, ja, en, noise, texts, stack).also { r -> shapeRow(r) })
        }

        overlay = box
        if (embed) {
            // アプリ内YouTube:画面の下半分に組み込む(位置・大きさの調整はしない)
            handle.visibility = View.GONE
            embeddedView = box
            onEmbeddedReady?.invoke(box)
            return
        }

        // ---------- 浮かぶウィンドウ(位置・高さ・最小化) ----------
        // 高さは画面に対する割合。収まらない古い行は下からはみ出して見えなくなる
        val screenH = resources.displayMetrics.heightPixels
        var windowH = (screenH * prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO)).toInt()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, windowH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; y = minOf(600, screenH - windowH) }
        fun relayout() = w.updateViewLayout(box, lp)

        // 最小化:字幕を隠して、右上に小さなチップだけを出す(翻訳は裏で続ける)
        setMinimized = { on ->
            minimized = on
            content.visibility = if (on) View.GONE else View.VISIBLE
            chip.visibility = if (on) View.VISIBLE else View.GONE
            handle.visibility = if (on) View.GONE else View.VISIBLE
            (content.layoutParams as LinearLayout.LayoutParams).apply {
                height = if (on) LinearLayout.LayoutParams.WRAP_CONTENT else 0
                weight = if (on) 0f else 1f
            }
            transparent = on
            box.background = if (on) null else windowBackground()
            box.setPadding(if (on) 0 else 24, if (on) 0 else 16, if (on) 0 else 24, if (on) 0 else 16)
            lp.width = if (on) WindowManager.LayoutParams.WRAP_CONTENT else WindowManager.LayoutParams.MATCH_PARENT
            lp.height = if (on) WindowManager.LayoutParams.WRAP_CONTENT else windowH
            lp.gravity = if (on) Gravity.TOP or Gravity.END else Gravity.TOP or Gravity.START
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

        // ドラッグで上下に移動
        var startY = 0
        var touchY = 0f
        box.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startY = lp.y; touchY = e.rawY }
                MotionEvent.ACTION_MOVE -> { lp.y = startY + (e.rawY - touchY).toInt(); relayout() }
            }
            true
        }

        // 下のつまみをドラッグして高さを変える(指を離したら保存)
        var resizeStartY = 0f
        var resizeStartH = 0
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { resizeStartY = e.rawY; resizeStartH = lp.height }
                MotionEvent.ACTION_MOVE -> {
                    windowH = (resizeStartH + (e.rawY - resizeStartY)).toInt()
                        .coerceIn((screenH * 0.15f).toInt(), (screenH * 0.95f).toInt())
                    lp.height = windowH
                    relayout()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    prefs.edit().putFloat(Prefs.WINDOW_RATIO, windowH.toFloat() / screenH).apply()
            }
            true
        }
        // 設定画面のスライダーで高さを変えたとき
        applyWindowRatio = { r ->
            windowH = (screenH * r).toInt()
            if (!minimized) { lp.height = windowH; relayout() }
        }

        w.addView(box, lp)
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
