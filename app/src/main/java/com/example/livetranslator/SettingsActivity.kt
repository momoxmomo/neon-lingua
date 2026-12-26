package com.example.livetranslator

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import java.io.IOException
import kotlin.concurrent.thread

// 詳細設定画面(表示・翻訳API・字幕の色)
class SettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FROM_OVERLAY = "from_overlay"   // 字幕ウィンドウから開いたか
        private const val YOUTUBE = "com.google.android.youtube"
        private const val TEST_TEXT = "hey guys welcome back to the stream"
        private const val TEST_ALL_MS = 95_000L   // LM Studio のモデルの読み込みを待つ時間より少し長く
    }

    private lateinit var geminiInput: EditText
    private lateinit var deeplInput: EditText
    private lateinit var addressInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var whisperInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs.of(this)
        Theme.load(prefs)

        val ui = CyberUi(this).apply { evenCards = true }
        val (scroll, root) = ui.screen()
        root.setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(12))
        // 幅の広い画面では関係のある項目を横に並べて、スクロールせずに見渡せるようにする。スマホでは縦に積む
        val wide = resources.configuration.screenWidthDp >= 600
        fun add(v: View, top: Int = 6) =
            root.addView(v, LinearLayout.LayoutParams(ui.full, ui.wrap).apply { topMargin = ui.px(top) })
        // 列の幅はどの行も同じにする:重み2は2列分(間のすき間8dpも含む)、重み0は右端のボタンで幅を固定
        fun line(vararg cells: Pair<View, Float>) = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            cells.forEachIndexed { i, (v, weight) ->
                ((v as? ViewGroup)?.getChildAt(0) as? TextView ?: v as? TextView)?.let {
                    it.gravity = if (weight == 0f) Gravity.CENTER else it.gravity and Gravity.HORIZONTAL_GRAVITY_MASK or Gravity.CENTER_VERTICAL
                }
                addView(v, if (wide) LinearLayout.LayoutParams(ui.px(if (weight == 0f) 122 else if (weight == 2f) 8 else 0), ui.full, weight).apply { if (i > 0) marginStart = ui.px(8) }
                    else LinearLayout.LayoutParams(ui.full, ui.wrap).apply { if (i > 0) topMargin = ui.px(6) })
            }
        }
        fun row(vararg cells: Pair<View, Float>) = add(line(*cells))
        fun section(t: String) = ui.addLabel(root, ui.section(t), 14)
        fun small(t: String, size: Float = 11f, color: Int = Theme.NOTE) = TextView(this).apply {
            text = t; textSize = size; typeface = ui.mono; setTextColor(color)
        }

        // ---------- 上部:ほかの画面と同じ形のボタン+タイトル ----------
        // ホームから開いたら HOME、字幕や再生画面から開いたら元の画面へ戻る BACK
        add(LinearLayout(this).apply {
            fun put(word: String, color: Int, f: () -> Unit) = addView(ui.word(word, color, onTap = f),
                LinearLayout.LayoutParams(0, ui.wrap, 1f).apply { setMargins(ui.px(3), 0, ui.px(3), 0) })
            if (intent.hasExtra(EXTRA_FROM_OVERLAY)) put("BACK", Theme.CYAN) { close() } else put("HOME", Theme.YELLOW) { close() }
            put("END", Theme.RED) { quit() }
        }, 0)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (Theme.pop) top.addView(PopTitle(this, "CONFIG", ""),
            LinearLayout.LayoutParams(0, ui.wrap, 1f))
        else if (Theme.fx) top.addView(CyberTitle(this, "CONFIG", ""),
            LinearLayout.LayoutParams(0, ui.wrap, 1f))
        else top.addView(TextView(this).apply {
            text = "CONFIG"
            textSize = 22f
            typeface = ui.monoBold
            setTextColor(Theme.YELLOW)
            setPadding(ui.px(4), 0, 0, 0)
        })
        add(top, 8)
        if (!Theme.pop) root.addView(View(this).apply {
            if (Theme.fx) background = CyberHazard(resources.displayMetrics.density, Theme.YELLOW) else setBackgroundColor(Theme.YELLOW) },
            LinearLayout.LayoutParams(ui.full, ui.px(if (Theme.fx) 6 else 2)).apply { topMargin = ui.px(12) })

        // ---------- 表示 ----------
        section("■ 表示")
        // テーマ(切り替えると字幕の色もそのテーマの初期色に戻る)
        val themeIds = Theme.THEMES.keys.toList()
        // 見出しとつまみを1行に
        fun slider(name: String, min: Int, max: Int, value: Int, onChange: (Int, Boolean) -> Unit) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            val label = small("$name  $value%", 13f, if (Theme.pop) Pop.INK else Theme.YELLOW)
            addView(label, LinearLayout.LayoutParams(if (wide) ui.wrap else ui.px(118), ui.wrap))
            addView(ui.slider(min, max, value) { pct, fromUser -> label.text = "$name  $pct%"; onChange(pct, fromUser) },
                LinearLayout.LayoutParams(0, ui.wrap, 1f))
        }
        row(ui.withInfo(ui.dropdown(Theme.THEMES.values.map { "テーマ: ${it.first}" }, themeIds.indexOf(Theme.name)) { i ->
            if (themeIds[i] != Theme.name) {
                Theme.switchTo(prefs, themeIds[i])
                recreate()   // 新しい配色で画面を作り直す
            }
        }, "画面と字幕の見た目を選びます。切り替えると、文字の色もそのテーマの初期色に戻ります。") to 1f,
            ui.withInfo(slider("文字サイズ", 50, 150, (prefs.getFloat(Prefs.FONT_SCALE, 1f) * 100).toInt()) { pct, _ ->
            prefs.edit().putFloat(Prefs.FONT_SCALE, pct / 100f).apply()
        }, "字幕の文字の大きさです。100%が標準です。") to 1f,
            // 字幕ウィンドウの高さ(字幕の下のつまみでも変えられる)
            ui.withInfo(slider("字幕の高さ", 20, 90, (prefs.getFloat(Prefs.WINDOW_RATIO, Prefs.DEFAULT_WINDOW_RATIO) * 100).toInt()) { pct, fromUser ->
                if (fromUser) prefs.edit().putFloat(Prefs.WINDOW_RATIO, pct / 100f).apply()
            }, "字幕ウィンドウの高さです。画面の高さに対する割合で決めます。ウィンドウを2本の指でつまんだり広げたりすると、幅と高さを一緒に変えられます。右下の角のドラッグでも変えられます。") to 1f)

        // ---------- 字幕の文字の色(訳文か原文かをプルダウンで選んで、色をタップ) ----------
        section("■ 文字の色")
        var item = Theme.COLOR_ITEMS[0]
        val swatchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val swatches = Theme.PALETTE.map { c -> View(this) to c }
        fun refresh() {
            val cur = prefs.getInt(item.key, item.def)
            swatches.forEach { (v, c) -> v.background = ui.swatch(c, c == cur) }   // 選ばれている色は白い太枠
        }
        swatches.forEach { (v, c) ->
            v.setOnClickListener { prefs.edit().putInt(item.key, c).apply(); refresh() }
            // 縦に積む画面では、窓の幅に全部の丸が収まる大きさにする(窓は画面の9割、左右の余白が32dp)
            val dot = if (wide) 29 else ((resources.configuration.screenWidthDp * 0.9f - 32).toInt() / swatches.size - 6).coerceAtMost(29)
            swatchRow.addView(v, LinearLayout.LayoutParams(ui.px(dot), ui.px(dot)).apply { marginEnd = ui.px(6) })
        }
        row(ui.withInfo(ui.dropdown(Theme.COLOR_ITEMS.map { it.title }, 0) { i -> item = Theme.COLOR_ITEMS[i]; refresh() },
                "訳文か原文を選んでから、右の色を押すと、その文字の色が変わります。") to 1f,
            HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(swatchRow) } to 2f,
            ui.withInfo(small("RESET", 14f, Theme.CYAN).apply {
                background = ui.box(Theme.PANEL, Theme.CYAN, 1)
                setPadding(ui.px(8), ui.px(8), ui.px(10), ui.px(10))
                setOnClickListener { Theme.resetColors(prefs); refresh() }
            }, "訳文と原文の色を、どちらも今のテーマの初期色に戻します。") to 0f)
        refresh()

        // ---------- 翻訳(オフ・空欄なら端末内のML Kitだけで翻訳) ----------
        section("■ 翻訳")
        // 訳の口調(ローカルLLM・Gemini・DeepLの訳に反映。端末内のML Kitの訳は変わらない)
        val toneRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val toneNotes = listOf(
            "丁寧で落ち着いた「です・ます」の訳文にします。端末内の翻訳には効きません。",
            "友達と話すような、くだけた訳文にします。端末内の翻訳には効きません。",
            "荒っぽい口調の訳文にします。DeepLでは「ふつう」と同じになり、端末内の翻訳には効きません。")
        fun showTones() {
            toneRow.removeAllViews()
            Prefs.TONE_NAMES.forEachIndexed { i, name ->
                toneRow.addView(ui.withInfo(ui.choice(name, Prefs.tone(prefs) == i) {
                    prefs.edit().putInt(Prefs.TONE, i).apply(); showTones()
                }, toneNotes[i]), LinearLayout.LayoutParams(0, ui.wrap, 1f).apply { if (i > 0) marginStart = ui.px(6) })
            }
        }
        showTones()
        add(toneRow)
        // 使う順番。Gemini と DeepL は、右のボタンで入れ替えられる(順番どおりに上から並べる)
        val order = small("", 14f, Theme.YELLOW).apply {
            background = ui.box(Theme.PANEL, Theme.DIM2, 1)
            setPadding(ui.px(12), ui.px(10), ui.px(12), ui.px(10))
            setLineSpacing(0f, 1.2f)
        }
        fun deeplFirst() = prefs.getBoolean(Prefs.DEEPL_FIRST, false)
        fun showOrder() {
            fun api(name: String, use: String, input: EditText) = name + when {
                input.text.isBlank() -> "(キー未入力)"
                !prefs.getBoolean(use, true) -> "(オフ)"
                else -> ""
            }
            val local = "ローカルLLM" + if (addressInput.text.isBlank()) "(未設定)" else if (!prefs.getBoolean(Prefs.USE_LOCAL, false)) "(オフ)" else ""
            val apis = listOf(api("Gemini", Prefs.USE_GEMINI, geminiInput), api("DeepL", Prefs.USE_DEEPL, deeplInput))
            order.text = "使う順番: " + (listOf(local) + (if (deeplFirst()) apis.reversed() else apis) + "端末内の翻訳")
                .mapIndexed { i, t -> "${i + 1} $t" }.joinToString(" → ")
        }
        add(ui.withInfo(order, "左から順に試し、使えないときは次へ自動で切り替わります。(オフ)(未設定)(キー未入力)のものは飛ばします。\n\n" +
            "ローカルLLMは無料なので、いつも最初です。GeminiとDeepLは、下の「▲ 先に使う」で入れ替えられます。"))
        fun apiToggle(name: String, key: String, note: String) = ui.withInfo(ui.toggle(name, name,
            { prefs.getBoolean(key, true) }, { prefs.edit().putBoolean(key, it).apply(); showOrder() }), note)
        val apis = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 1つのAPI:切り替え・キー・順番のボタンと、その下にキーの取得ページへのリンク
        fun api(toggle: View, input: View, isDeepl: Boolean, link: String, url: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val first = isDeepl == deeplFirst()
            addView(line(toggle to 1f, input to 2f, small(if (first) "優先中" else "▲ 先に使う", 14f, if (first) Theme.YELLOW else Theme.CYAN).apply {
                background = ui.box(Theme.PANEL, if (first) Theme.YELLOW else Theme.CYAN, 1)
                setPadding(ui.px(8), ui.px(10), ui.px(10), ui.px(10))
                if (!first) setOnClickListener { prefs.edit().putBoolean(Prefs.DEEPL_FIRST, isDeepl).apply(); recreate() }
            } to 0f))
            addView(small("▸ $link", 13f, if (Theme.pop) Pop.INK else Theme.CYAN).apply {
                paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                setPadding(ui.px(2), ui.px(5), ui.px(12), ui.px(7))
                setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {} }
            }, LinearLayout.LayoutParams(ui.wrap, ui.wrap))
        }
        geminiInput = ui.secretField("Gemini APIキー(未入力)", Prefs.geminiKey(prefs))
        deeplInput = ui.secretField("DeepL APIキー(未入力)", Prefs.deeplKey(prefs))
        val geminiRow = api(apiToggle("Gemini", Prefs.USE_GEMINI, "GoogleのAIで翻訳します。原文をネットへ送ります。キーが空欄なら使いません。"),
            ui.withInfo(geminiInput, "GeminiのAPIキーを貼り付けます。この端末の中に保存されます。"), false,
            "Gemini APIキーを取得(Google AI Studio)", "https://aistudio.google.com/apikey")
        val deeplRow = api(apiToggle("DeepL", Prefs.USE_DEEPL, "DeepLで翻訳します。原文をネットへ送ります。キーが空欄なら使いません。"),
            ui.withInfo(deeplInput, "DeepLのAPIキーを貼り付けます。この端末の中に保存されます。"), true,
            "DeepL APIキーを取得(DeepL API Free)", "https://www.deepl.com/ja/pro-api")
        for (v in if (deeplFirst()) listOf(deeplRow, geminiRow) else listOf(geminiRow, deeplRow)) apis.addView(v)
        add(apis)

        // ---------- 自宅のPC(翻訳は LM Studio、聞き取りは whisper.cpp。使えないときは上の翻訳APIや端末内の Vosk) ----------
        section("■ 自宅のPC")
        fun testButton(note: String, label: String = "TEST", onTap: () -> Unit) = ui.withInfo(ui.button(label, Theme.PANEL, Theme.CYAN, Theme.CYAN, 15f, onTap).apply {
            minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
            setPadding(ui.px(8), ui.px(10), ui.px(10), ui.px(10))
        }, note)
        fun resultLine() = small("", 13f, if (Theme.pop) Pop.INK else Theme.WHITE).apply { visibility = View.GONE; setPadding(ui.px(4), ui.px(2), ui.px(4), ui.px(6)) }
        val localResult = resultLine()
        val whisperResult = resultLine()
        val allResult = resultLine()
        val pcNote = small("※ 翻訳はLM Studio(LANからの接続を許可)、音声認識はwhisper.cppのサーバーを、PCで起動しておきます。\n" +
            "※ 原文と再生中の音声を、暗号化せずにPCへ送ります。自宅など、信頼できるWi-Fiで使ってください。")
        // つながったら、そのまま使えるようにオンにする
        val localToggle = ui.toggle("ローカルLLM", "ローカルLLM",
            { prefs.getBoolean(Prefs.USE_LOCAL, false) },
            { prefs.edit().putBoolean(Prefs.USE_LOCAL, it).apply(); showOrder() })
        addressInput = ui.textField("例 192.168.1.10:1234", Prefs.localAddress(prefs))
        modelInput = ui.textField("モデル名 ${Prefs.DEFAULT_LOCAL_MODEL}", Prefs.localModel(prefs))
        row(ui.withInfo(localToggle, "自宅のPCのLM Studioで翻訳します。オンにすると最優先で使います。接続できないときは、上の「使う順番」のとおりに切り替わります。") to 1f,
            ui.withInfo(addressInput, "LM Studioを動かしているPCのIPアドレスとポートです。例 192.168.1.10:1234") to 1f,
            ui.withInfo(modelInput, "LM Studioに表示されるモデル名です。空欄なら${Prefs.DEFAULT_LOCAL_MODEL}を使います。") to 1f,
            testButton("PCに接続して、1文を翻訳します。成功すると、ローカルLLMがオンになります。") {
            testLocal(localResult) { if (!prefs.getBoolean(Prefs.USE_LOCAL, false)) localToggle.performClick() }
        } to 0f)
        add(localResult, 2)
        val whisperToggle = ui.toggle("Whisper", "Whisper",
            { prefs.getBoolean(Prefs.USE_WHISPER, false) },
            { prefs.edit().putBoolean(Prefs.USE_WHISPER, it).apply() })
        whisperInput = ui.textField("空欄なら上と同じPC",
            prefs.getString(Prefs.WHISPER_ADDRESS, "").orEmpty())
        // モデルはPCのサーバー側で決まるので、入力欄ではなく説明を置いて列をそろえる
        val whisperNote = small("モデルはPC側で設定", 14f, Theme.DIM3).apply {
            background = ui.box(Theme.PANEL, Theme.DIM2, 1)
            setPadding(ui.px(12), ui.px(10), ui.px(12), ui.px(10))
        }
        row(ui.withInfo(whisperToggle, "自宅のPCのWhisperで音声認識をします。接続できないときは、端末内の音声認識(Vosk)に切り替わります。") to 1f,
            ui.withInfo(whisperInput, "whisper.cppのサーバーを動かしているPCのIPアドレスとポートです。空欄なら、ローカルLLMと同じPCのポート${WhisperClient.DEFAULT_PORT}を使います。") to 1f,
            ui.withInfo(whisperNote, "Whisperのモデルは、PCでサーバーを起動するときに決まります。ここでは変えられません。") to 1f,
            testButton("PCのWhisperに接続できるか確かめます。成功すると、Whisperがオンになります。") {
            testWhisper(whisperResult) { if (!prefs.getBoolean(Prefs.USE_WHISPER, false)) whisperToggle.performClick() }
        } to 0f)
        add(whisperResult, 2)
        // 外出先からの接続(自分用の版だけ)。初回のログインをすれば、あとは自動
        Route.load(this)
        Route.away?.let { away ->
            val awayResult = resultLine()
            row(ui.withInfo(small(if (away.ready) "外出先: 自動でつなぐ" else "外出先: 未登録", 14f, Theme.DIM3).apply {
                background = ui.box(Theme.PANEL, Theme.DIM2, 1)
                setPadding(ui.px(12), ui.px(10), ui.px(12), ui.px(10))
            }, "自宅のPCに直接届かないときは、Tailscaleで自宅へつなぎます。自宅のPCは起動しておく必要があります。") to 3f,
                testButton("初回だけ、Tailscaleにログインしてこの端末を登録します。", "LOGIN") {
                    awayResult.visibility = View.VISIBLE
                    awayResult.text = "確認中…"
                    thread(isDaemon = true) {
                        away.setup { message ->
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                if (!message.startsWith("https://")) awayResult.text = message
                                else {
                                    awayResult.text = "ブラウザでログインしてから、この画面に戻ってください"
                                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(message)))
                                }
                            }
                        }
                    }
                } to 0f)
            add(awayResult, 2)
        }
        // 登録したものを、まとめて確かめる(オン・オフは変えない)
        val summary = small("", 14f, Theme.DIM3).apply {
            background = ui.box(Theme.PANEL, Theme.DIM2, 1)
            setPadding(ui.px(12), ui.px(10), ui.px(12), ui.px(10))
        }
        row(ui.withInfo(small("登録したサーバー", 14f, Theme.YELLOW).apply {
            background = ui.box(Theme.PANEL, Theme.DIM2, 1)
            setPadding(ui.px(12), ui.px(10), ui.px(12), ui.px(10))
        }, "ローカルLLM・Whisper・Gemini・DeepLのうち、IPアドレスかAPIキーを入力したものを確かめます。") to 1f,
            summary to 2f,
            testButton("入力したサーバーを、まとめて同時に確かめます。オンとオフは変わりません。GeminiとDeepLは、無料枠を1文ぶん使います。", "TEST ALL") {
            testAll(summary, allResult)
        } to 0f)
        summary.text = "まとめて確かめます"
        add(allResult, 2)
        add(pcNote)
        for (f in listOf(geminiInput, deeplInput, addressInput)) f.doAfterTextChanged { showOrder() }
        showOrder()

        // ---------- このアプリについて(押すと開く) ----------
        val about = small("YouTubeなどの音声を認識して、日本語の字幕にします。\n\n" +
            "使用しているソフトウェア:\n" +
            "・Voskと英語モデル(Apache License 2.0 / Alpha Cephei)\n" +
            "・ML Kit翻訳(Google ML Kit 利用規約)\n" +
            "・whisper.cpp / Whisper(MIT License、PCで音声認識をする場合)\n" +
            "・JNA(Apache License 2.0)\n" +
            "・AndroidX(Apache License 2.0)\n\n" +
            "Gemini・DeepLを使う場合は、各サービスの利用規約に従ってご自身のAPIキーでご利用ください。\n" +
            "本アプリはYouTube・Google・DeepLとは関係のない個人制作のアプリです。").apply {
            setLineSpacing(0f, 1.2f)
            visibility = View.GONE
        }
        val aboutTitle = "ネオン・リンガ v${BuildConfig.VERSION_NAME} について"
        val aboutTag = ui.section("▸ $aboutTitle")
        aboutTag.setOnClickListener {
            val open = about.visibility != View.VISIBLE
            about.visibility = if (open) View.VISIBLE else View.GONE
            aboutTag.text = (if (open) "▾ " else "▸ ") + aboutTitle
            if (open) scroll.post { scroll.smoothScrollTo(0, root.height) }
        }
        ui.addLabel(root, aboutTag, 14)
        add(about)

        setContentView(scroll)
        setFinishOnTouchOutside(false)
        // 窓だと分かるように、太い枠を付ける
        scroll.foreground = android.graphics.drawable.GradientDrawable().apply { setStroke(ui.px(3), Theme.YELLOW) }
        fitPanel()

        // 戻る操作も、左上のボタンと同じ動きにする
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
    }

    // 入力したサーバーを全部同時に確かめ、サーバーごとの結果を1行ずつ出す
    private var testing = false
    private fun testAll(summary: TextView, result: TextView) {
        if (testing) return
        val address = Prefs.cleanAddress(addressInput.text.toString())
        val model = modelInput.text.toString().trim().ifBlank { Prefs.DEFAULT_LOCAL_MODEL }
        val whisper = Prefs.cleanAddress(whisperInput.text.toString()).ifBlank { Prefs.defaultWhisperAddress(address) }
        val gKey = geminiInput.text.toString().trim()
        val dKey = deeplInput.text.toString().trim()
        val tone = Prefs.tone(Prefs.of(this))
        val jobs = listOfNotNull(
            if (address.isBlank()) null else ServerTest.Job("ローカルLLM") { LocalLlmClient().test(address, model, tone) },
            if (whisper.isBlank()) null else ServerTest.Job("Whisper") { WhisperClient().test(whisper); "" },
            if (gKey.isBlank()) null else ServerTest.Job("Gemini") {
                GeminiClient().translate(gKey, TEST_TEXT, "", tone) ?: throw IOException("APIキーと無料枠を確かめてください") },
            if (dKey.isBlank()) null else ServerTest.Job("DeepL") {
                DeepLClient().translate(dKey, TEST_TEXT, "", tone) ?: throw IOException("APIキーと無料枠を確かめてください") },
        )
        if (jobs.isEmpty()) { summary.text = "IPアドレスかAPIキーを入力してください"; return }
        testing = true
        result.visibility = View.VISIBLE
        val lines = jobs.map { "… ${it.name}: 接続中" }.toMutableList()
        var done = 0
        var good = 0
        summary.text = "接続中… 0/${jobs.size}"
        result.text = lines.joinToString("\n")
        val start = SystemClock.elapsedRealtime()
        ServerTest.runAll(jobs, TEST_ALL_MS) { i, r ->
            val sec = "%.1f秒".format((SystemClock.elapsedRealtime() - start) / 1000.0)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                done++
                if (r.ok) good++
                lines[i] = if (r.ok) "○ ${r.name}: 接続できました($sec) ${r.message}".trim() else "✕ ${r.name}: 接続できません(${r.message})"
                result.text = lines.joinToString("\n")
                val all = done == jobs.size
                summary.text = if (all) "${jobs.size}件のうち${good}件に接続できました" else "接続中… $done/${jobs.size}"
                if (all) testing = false
            }
        }
    }

    // 接続テスト:1文を2回訳させる(1回目はモデルの読み込みを含むので、2回目の時間を表示する)
    private fun testLocal(result: TextView, onSuccess: () -> Unit) {
        result.visibility = View.VISIBLE
        Route.forget()
        val address = Prefs.cleanAddress(addressInput.text.toString())
        val model = modelInput.text.toString().trim().ifBlank { Prefs.DEFAULT_LOCAL_MODEL }
        if (address.isBlank()) { result.text = "PCのIPアドレスを入力してください"; return }
        val tone = Prefs.tone(Prefs.of(this))
        result.text = "接続中…(初回はモデルの読み込みに数十秒かかることがあります)"
        thread(isDaemon = true) {
            var ok = false
            val message = try {
                val client = LocalLlmClient()
                client.test(address, model, tone)
                val start = SystemClock.elapsedRealtime()
                val ja = client.test(address, model, tone)
                ok = true
                "接続できました。ローカルLLMをオンにしました(${SystemClock.elapsedRealtime() - start}ミリ秒)\n$ja"
            } catch (e: Exception) {
                "接続できません: ${e.message}"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.text = message
                if (ok) {
                    // 使用中の字幕にもすぐ反映されるよう、入力した接続先もここで保存する
                    Prefs.of(this).edit().putString(Prefs.LOCAL_ADDRESS, address).putString(Prefs.LOCAL_MODEL, model).apply()
                    onSuccess()
                }
            }
        }
    }

    // 接続テスト(音声認識):つながったら保存してオンにする
    private fun testWhisper(result: TextView, onSuccess: () -> Unit) {
        result.visibility = View.VISIBLE
        val typed = Prefs.cleanAddress(whisperInput.text.toString())
        val address = typed.ifBlank { Prefs.defaultWhisperAddress(Prefs.cleanAddress(addressInput.text.toString())) }
        if (address.isBlank()) { result.text = "PCのIPアドレスを入力してください"; return }
        result.text = "接続中…"
        thread(isDaemon = true) {
            var ok = false
            val message = try {
                val client = WhisperClient()
                client.test(address)
                val start = SystemClock.elapsedRealtime()
                client.test(address)
                ok = true
                "接続できました。Whisperをオンにしました(${SystemClock.elapsedRealtime() - start}ミリ秒)"
            } catch (e: Exception) {
                "接続できません: ${e.message}"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.text = message
                if (ok) {
                    Prefs.of(this).edit().putString(Prefs.WHISPER_ADDRESS, typed)
                        .putString(Prefs.LOCAL_ADDRESS, Prefs.cleanAddress(addressInput.text.toString())).apply()
                    onSuccess()
                }
            }
        }
    }

    // アプリごと終わる(ほかの画面の END と同じ)
    private fun quit() {
        CaptionService.onQuit?.invoke()   // 再生画面が開いていれば閉じる
        stopService(Intent(this, CaptionService::class.java))
        MainActivity.current?.finishAndRemoveTask()
        finishAndRemoveTask()
    }

    // 今の画面に重ねる窓の大きさ(周りを少し残す)
    private fun fitPanel() {
        val m = resources.displayMetrics
        window.setLayout((m.widthPixels * 0.90f).toInt(), (m.heightPixels * 0.78f).toInt())
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        fitPanel()
    }

    // 窓の外を押したら閉じる(BACK / HOME ボタンと同じ)
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val d = window.decorView
        val outside = e.action == android.view.MotionEvent.ACTION_OUTSIDE ||
            (e.action == android.view.MotionEvent.ACTION_DOWN && (e.x < 0 || e.y < 0 || e.x > d.width || e.y > d.height))
        if (outside) { close(); return true }
        return super.onTouchEvent(e)
    }

    // 閉じる:字幕ウィンドウから開いたときは、YouTubeを前面(全画面)に戻してから閉じる
    private fun close() {
        if (intent.getBooleanExtra(EXTRA_FROM_OVERLAY, false)) {
            packageManager.getLaunchIntentForPackage(YOUTUBE)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                try { startActivity(it) } catch (_: Exception) {}
            }
        }
        finish()
    }

    // 設定画面を開いている間は、字幕ウィンドウを最小化しておく
    override fun onStart() {
        super.onStart()
        CaptionService.setOverlayMinimized?.invoke(true)
    }

    // 画面を離れるときに入力欄の内容を保存する
    override fun onPause() {
        super.onPause()
        // 閉じたらすぐ字幕を元に戻す(onDestroy は次の画面が落ち着くまで遅れることがある)
        if (isFinishing) CaptionService.setOverlayMinimized?.invoke(false)
        Prefs.of(this).edit()
            .putString(Prefs.DEEPL_KEY, deeplInput.text.toString().trim())
            .putString(Prefs.GEMINI_KEY, geminiInput.text.toString().trim())
            .putString(Prefs.LOCAL_ADDRESS, Prefs.cleanAddress(addressInput.text.toString()))
            .putString(Prefs.LOCAL_MODEL, modelInput.text.toString().trim())
            .putString(Prefs.WHISPER_ADDRESS, Prefs.cleanAddress(whisperInput.text.toString()))
            .apply()
    }

    // 裏で片付けられたときも字幕を元に戻す(テーマ切り替えで作り直すときは戻さない)
    override fun onDestroy() {
        if (!isChangingConfigurations && !isFinishing) CaptionService.setOverlayMinimized?.invoke(false)
        super.onDestroy()
    }
}
