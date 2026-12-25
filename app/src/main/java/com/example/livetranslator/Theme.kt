package com.example.livetranslator

import android.content.SharedPreferences
import android.graphics.Color

// 画面のテーマと、字幕の色
object Theme {

    // ---------- テーマごとの配色 ----------
    // 上の10色は画面用、下の6色は字幕の初期色
    class Palette(
        val white: Int, val cyan: Int, val red: Int, val yellow: Int,
        val bg: Int, val panel: Int, val dim: Int, val dim2: Int, val dim3: Int, val menuBg: Int,
        val ja: Int, val en: Int, val noiseA: Int, val noiseB: Int, val accent: Int, val overlay: Int,
    )

    const val CYBER = "cyber"
    const val NORMAL = "normal"
    const val POP = "pop"

    // テーマの一覧(設定画面に並ぶ順)。id → (表示名, 配色)
    val THEMES: Map<String, Pair<String, Palette>> = linkedMapOf(
        // ノーマル:白・黒・グレーだけ。光・ノイズなどの効果は使わない
        NORMAL to ("ノーマル" to Palette(
            white = Color.rgb(240, 240, 240), cyan = Color.rgb(205, 205, 205),
            red = Color.rgb(205, 205, 205), yellow = Color.rgb(240, 240, 240),
            bg = Color.rgb(18, 18, 18), panel = Color.rgb(36, 36, 36),
            dim = Color.rgb(125, 125, 125), dim2 = Color.rgb(75, 75, 75), dim3 = Color.rgb(165, 165, 165),
            menuBg = Color.rgb(36, 36, 36),
            ja = Color.rgb(240, 240, 240), en = Color.rgb(170, 170, 170),
            noiseA = Color.rgb(125, 125, 125), noiseB = Color.rgb(125, 125, 125),
            accent = Color.rgb(205, 205, 205), overlay = Color.rgb(125, 125, 125))),
        // サイバーパンク風:紺の背景に黄・シアン・赤
        CYBER to ("サイ◯ーパンク風" to Palette(
            white = Color.rgb(240, 240, 240), cyan = Color.rgb(94, 246, 255),
            red = Color.rgb(255, 59, 92), yellow = Color.rgb(252, 238, 10),
            bg = Color.rgb(10, 10, 20), panel = Color.rgb(16, 16, 32),
            dim = Color.rgb(90, 90, 110), dim2 = Color.rgb(60, 60, 80), dim3 = Color.rgb(120, 120, 140),
            menuBg = Color.argb(220, 20, 20, 30),
            ja = Color.rgb(240, 240, 240), en = Color.rgb(94, 246, 255),
            noiseA = Color.rgb(255, 59, 92), noiseB = Color.rgb(94, 246, 255),
            accent = Color.rgb(252, 238, 10), overlay = Color.rgb(90, 210, 120))),
        // ペルソナ4風:黄色い背景に虹の帯、傾いた黒い札(絵は Pop.kt。ここの bg は札と字幕の黒)
        POP to ("ペ◯ルソナ４風" to Palette(
            white = Color.WHITE, cyan = Pop.BLUE,
            red = Color.rgb(255, 74, 61), yellow = Pop.YELLOW,
            bg = Pop.INK, panel = Pop.INK,
            dim = Color.rgb(150, 145, 125), dim2 = Color.rgb(120, 115, 95), dim3 = Color.rgb(190, 185, 165),
            menuBg = Pop.INK,
            ja = Color.WHITE, en = Pop.YELLOW,
            noiseA = Pop.PINK, noiseB = Pop.BLUE,
            accent = Pop.YELLOW, overlay = Color.rgb(255, 138, 0))),
    )

    var name = CYBER
        private set
    private val palette get() = THEMES[name]?.second ?: THEMES.getValue(CYBER).second

    // ---------- 画面で使う色(テーマで中身が変わる) ----------
    val WHITE get() = palette.white      // 明るい文字
    val CYAN get() = palette.cyan        // 補助の色
    val RED get() = palette.red          // 枠・終了
    val YELLOW get() = palette.yellow    // メインの色(見出し・開始)
    val BG get() = palette.bg            // 背景
    val PANEL get() = palette.panel      // 枠の中の背景
    val DIM get() = palette.dim          // 薄い文字
    val DIM2 get() = palette.dim2        // オフのときの枠
    val DIM3 get() = palette.dim3        // オフのときの文字
    val MENU_BG get() = palette.menuBg   // 字幕メニューのボタン背景
    val pop get() = name == POP          // 札や背景の絵を使うテーマか
    val NOTE get() = if (pop) Pop.INK else DIM3    // 背景に直接書く説明文
    val fx get() = name == CYBER         // 発光・ノイズ・等幅の文字を使うテーマか
    val glow get() = if (fx) 10f else 0f           // 字幕の発光の強さ
    val DIM_WHITE = Color.rgb(150, 150, 150)   // 差し替え前の訳の色

    // ---------- 字幕の文字の色(設定画面で変更できる。初期色はテーマごと) ----------
    class ColorItem(val key: String, val title: String, private val pick: (Palette) -> Int) {
        val def: Int get() = pick(palette)
    }
    val COLOR_ITEMS = listOf(
        ColorItem("color_ja", "訳文") { it.ja },
        ColorItem("color_en", "原文") { it.en },
    )
    // 選べる色
    val PALETTE = listOf(
        Color.rgb(240, 240, 240), Color.rgb(94, 246, 255), Color.rgb(255, 59, 92),
        Color.rgb(252, 238, 10), Color.rgb(90, 210, 120), Color.rgb(255, 79, 216),
        Color.rgb(255, 159, 28), Color.rgb(167, 139, 250), Color.rgb(77, 159, 255),
        Color.rgb(150, 150, 150), Color.rgb(0, 255, 65), Color.rgb(184, 255, 207),
        Color.rgb(64, 224, 208), Color.rgb(255, 128, 48),
    )

    var jaColor = COLOR_ITEMS[0].def
        private set
    var enColor = COLOR_ITEMS[1].def
        private set
    // 文字以外の色はテーマで決まる
    val noiseA get() = palette.noiseA
    val noiseB get() = palette.noiseB
    val accent get() = palette.accent
    val overlayNoise get() = palette.overlay
    // 字幕ウィンドウの二重の枠(外側・内側)
    val frameOuter get() = if (name == NORMAL) WHITE else YELLOW
    val frameInner get() = if (pop) Pop.INK else if (fx) CYAN else DIM

    // 保存されたテーマと色を読み込む(各画面の最初と、設定が変わったときに呼ぶ)
    fun load(p: SharedPreferences) {
        // 「マトリックス」を選んでいた人は、代わりに入れたノーマルにする
        name = (p.getString(Prefs.THEME, CYBER) ?: CYBER).let { if (it == "matrix") NORMAL else it }.takeIf { it in THEMES } ?: CYBER
        fun get(i: Int) = p.getInt(COLOR_ITEMS[i].key, COLOR_ITEMS[i].def)
        jaColor = get(0); enColor = get(1)
    }

    // テーマを切り替える(字幕の色もそのテーマの初期色に戻す)
    fun switchTo(p: SharedPreferences, theme: String) {
        val e = p.edit().putString(Prefs.THEME, theme)
        COLOR_ITEMS.forEach { e.remove(it.key) }
        e.apply()
    }

    fun resetColors(p: SharedPreferences) {
        val e = p.edit()
        COLOR_ITEMS.forEach { e.remove(it.key) }
        e.apply()
    }
}
