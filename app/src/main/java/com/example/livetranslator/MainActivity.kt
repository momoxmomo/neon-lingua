package com.example.livetranslator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

// 最初の画面:開始(2種類)・終了・詳細設定
class MainActivity : AppCompatActivity() {

    companion object {
        // 字幕の「END」からアプリを閉じるため
        var current: MainActivity? = null
    }

    private lateinit var info: TextView
    private var createdTheme = ""   // この画面を作ったときのテーマ
    private var asking = false      // 許可を求めている間は、もう一度押しても始めない
    private var embedMode = false   // true:アプリ内YouTubeで開始

    // 画面・音声の取り込み許可の結果
    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            asking = false
            val data = res.data
            if (res.resultCode != RESULT_OK || data == null) {
                info.text = "音声の取り込みが許可されませんでした"
                return@registerForActivityResult
            }
            val service = Intent(this, CaptionService::class.java)
                .putExtra(CaptionService.EXTRA_CODE, res.resultCode)
                .putExtra(CaptionService.EXTRA_DATA, data)
                .putExtra(CaptionService.EXTRA_EMBED, embedMode)
            // 別の形で動いていたら、止めてから始める
            if (CaptionService.mode != CaptionService.Mode.OFF) stopService(Intent(this, CaptionService::class.java))
            if (embedMode) {
                // 先に画面を開いておき、字幕ができたら下に組み込む
                startActivity(Intent(this, PlayerActivity::class.java))
                ContextCompat.startForegroundService(this, service)
                info.text = "TUBEを開始しました"
            } else {
                ContextCompat.startForegroundService(this, service)
                info.text = "FLOATを開始しました。見たいアプリで動画かライブを再生してください"
                moveTaskToBack(true)
            }
        }

    // マイク・通知の権限の結果
    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            asking = false
            if (result[Manifest.permission.RECORD_AUDIO] == true || hasAudioPermission()) startFlow()
            else info.text = "マイクの許可が必要です(再生中の音声の取り込みに使います)"
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.load(Prefs.of(this))
        createdTheme = Theme.name
        current = this

        val ui = CyberUi(this)
        val (scroll, root) = ui.screen(tiles = true)
        ui.header(root, "NEON//LINGUA", "リアルタイム字幕翻訳  v${BuildConfig.VERSION_NAME}")

        // 状態表示(ターミナル風)
        info = TextView(this).apply {
            text = "FLOATか${if (BuildConfig.MINE) "PIPE" else "TUBE"}を押してください"
            textSize = 18f
            typeface = ui.mono
            setTextColor(Theme.CYAN)
            background = ui.box(Theme.PANEL, Theme.CYAN, 1)
            setPadding(ui.px(14), ui.px(12), ui.px(14), ui.px(12))
        }
        root.addView(info, LinearLayout.LayoutParams(ui.full, ui.wrap).apply { topMargin = ui.px(8) })

        fun add(v: android.view.View, top: Int) =
            root.addView(v, LinearLayout.LayoutParams(ui.full, ui.wrap).apply { topMargin = ui.px(top) })

        // FLOAT と PIPE(TUBE)の右上の「i」を押すと出る説明
        val capture = "・マイク: 再生中の音声の取り込みに使います。周りの音は録りません\n・通知: 字幕の表示中を知らせます\n" +
            "・画面共有: 押すたびに確認が出ます。使うのは音声だけです\n\n※ 音声の取り込みを許可していないアプリや動画では、字幕が出ません"
        val notes = listOf(
            "様々なアプリの上に字幕を重ねます。動画はそのアプリで再生します。\n\n必要な許可\n" +
                "・ほかのアプリの上に重ねて表示: 初回だけ設定画面でオンにします\n$capture",
            if (BuildConfig.MINE) "このアプリの中で動画を検索して再生し、映像に合わせて字幕を出します。\n\n必要な許可\n・なし\n\n※ ライブは、字幕を合わせるため20秒以上遅れて再生します"
            else "このアプリの中でYouTubeを開き、下に字幕を出します。\n\n必要な許可\n$capture",
        )
        fun withNote(v: android.view.View, index: Int): android.view.View {
            val note = notes.getOrNull(index) ?: return v
            // FLOAT は明るい札なので、印は濃い色にする
            val dot = if (index == 0) Theme.BG else if (Theme.pop) Pop.GREEN else if (Theme.fx) Cyber.HOT else Theme.WHITE
            val mark = if (index > 0) Theme.BG else if (Theme.fx) Theme.YELLOW else Theme.WHITE
            return ui.withDot(v, note, dot, mark)
        }

        if (Theme.pop) {
            // ペルソナ4風:P4 HOME と同じ大きいタイルを 2×2 に並べる
            val tiles = listOf(
                PopTile(this, 1, "FLOAT", "他のアプリに字幕をつける", PopTile.TALK, Pop.ORANGE, solid = true) to { embedMode = false; startFlow() },
                // 自分用の版では、TUBE の代わりに字幕を映像に合わせる PIPE を置く
                if (BuildConfig.MINE) PopTile(this, 2, "PIPE", "アプリ内でYouTubeをみる", PopTile.SCREEN, Pop.GREEN) to { openDirect() }
                else PopTile(this, 2, "TUBE", "アプリ内でYouTubeをみる", PopTile.TUBE, Theme.RED) to { embedMode = true; startFlow() },
                PopTile(this, 3, "CONFIG", "設定", PopTile.GEAR, Pop.YELLOW) to
                    { startActivity(Intent(this, SettingsActivity::class.java)) },
                PopTile(this, 4, "END", "終了", PopTile.POWER, Theme.RED) to { quit() },
            )
            tiles.withIndex().chunked(2).forEach { pair ->
                val row = LinearLayout(this)
                pair.forEach { (i, tile) ->
                    val (v, action) = tile
                    v.setOnClickListener { action() }
                    row.addView(withNote(v, i), LinearLayout.LayoutParams(0, ui.wrap, 1f).apply { setMargins(ui.px(4), 0, ui.px(4), 0) })
                }
                add(row, 14)
            }
            setContentView(scroll)
            return
        }

        // ほかのテーマ:言葉と並びは同じにして、枠だけのボタンにする
        fun tile(title: String, label: String, color: Int, solid: Boolean = false, onTap: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            background = ui.box(if (solid) color else Theme.PANEL, color, 2)
            minimumHeight = ui.px(150)
            setPadding(ui.px(8), ui.px(20), ui.px(8), ui.px(20))
            val ink = if (solid) Theme.BG else color
            fun line(t: String, size: Float) = addView(TextView(this@MainActivity).apply {
                text = t; textSize = size; typeface = ui.monoBold; setTextColor(ink); gravity = android.view.Gravity.CENTER
            })
            line(title, 30f); line(label, 15f)
            setOnClickListener { onTap() }
        }
        // サイバーパンクは絵の入ったタイル、ノーマルは枠だけのボタン
        fun tile(number: Int, title: String, label: String, icon: PopTile.Icon, color: Int, solid: Boolean = false, onTap: () -> Unit) =
            if (Theme.fx) CyberTile(this, number, title, label, icon, color, solid).apply { setOnClickListener { onTap() } }
            else tile(title, label, color, solid, onTap)
        listOf(
            tile(1, "FLOAT", "他のアプリに字幕をつける", PopTile.TALK, Theme.YELLOW, solid = true) { embedMode = false; startFlow() },
            if (BuildConfig.MINE) tile(2, "PIPE", "アプリ内でYouTubeをみる", PopTile.SCREEN, if (Theme.fx) Cyber.HOT else Theme.YELLOW) { openDirect() }
            else tile(2, "TUBE", "アプリ内でYouTubeをみる", PopTile.TUBE, if (Theme.fx) Cyber.HOT else Theme.YELLOW) { embedMode = true; startFlow() },
            tile(3, "CONFIG", "設定", PopTile.GEAR, Theme.CYAN) { startActivity(Intent(this, SettingsActivity::class.java)) },
            tile(4, "END", "終了", PopTile.POWER, Theme.RED) { quit() },
        ).withIndex().chunked(2).forEach { pair ->
            val row = LinearLayout(this)
            pair.forEach { (i, v) -> row.addView(withNote(v, i), LinearLayout.LayoutParams(0, ui.wrap, 1f).apply { setMargins(ui.px(4), 0, ui.px(4), 0) }) }
            add(row, 14)
        }

        setContentView(scroll)
    }

    // 自分用の版にだけ入っている再生画面
    private fun openDirect() = startActivity(Intent().setClassName(this, "com.example.livetranslator.DirectActivity"))

    private fun quit() {
        stopService(Intent(this, CaptionService::class.java))
        finishAndRemoveTask()
    }

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    // 開始までの手順:重ねて表示の許可 → マイク権限 → 画面・音声の取り込み許可
    private fun startFlow() {
        if (asking) return
        // Android 9 には他のアプリの音を取り込む仕組みがないので、FLOAT と TUBE は使えない(マイクでは拾わない。本人の指示 2026-12-30)
        if (Build.VERSION.SDK_INT < 29) {
            info.text = "Android 9では使えません。PIPEを使ってください"
            android.widget.Toast.makeText(this, info.text, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        // もう動いているときは、新しく始めずにそれを前に出す
        if (!embedMode && CaptionService.mode == CaptionService.Mode.WINDOW) {
            CaptionService.setOverlayMinimized?.invoke(false)
            info.text = "字幕はもう動いています。見たいアプリで動画かライブを再生してください"
            moveTaskToBack(true)
            return
        }
        // 1. 他のアプリの上に表示する権限(字幕ウィンドウのときだけ必要)
        if (!embedMode && !Settings.canDrawOverlays(this)) {
            info.text = "「他のアプリの上に重ねて表示」を許可してから、戻ってFLOATをもう一度押してください"
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        // 2. マイク権限と通知権限
        if (!hasAudioPermission()) {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            asking = true
            permLauncher.launch(perms.toTypedArray())
            return
        }
        // 3. 画面・音声の取り込み許可
        // Android 14以降は「画面全体」だけを選ぶ形にして、アプリの一覧を出さない
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        asking = true
        projectionLauncher.launch(intent)
    }

    // 詳細設定でテーマを変えて戻ってきたら、新しい配色で作り直す
    override fun onResume() {
        super.onResume()
        Theme.load(Prefs.of(this))
        if (createdTheme.isNotEmpty() && createdTheme != Theme.name) recreate()
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }
}
