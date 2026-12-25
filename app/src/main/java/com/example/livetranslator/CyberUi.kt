package com.example.livetranslator

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

// 各画面で共通の、テーマに合わせた部品を作る
class CyberUi(private val act: Activity) {

    private val dp = act.resources.displayMetrics.density
    fun px(v: Int) = (v * dp).toInt()

    val mono: Typeface = if (Theme.pop) Typeface.DEFAULT_BOLD else Typeface.MONOSPACE
    val monoBold: Typeface = if (Theme.pop) Typeface.DEFAULT_BOLD else Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var cards = 0   // 札の傾きを交互に変えるための番号
    val full = LinearLayout.LayoutParams.MATCH_PARENT
    val wrap = LinearLayout.LayoutParams.WRAP_CONTENT

    // 枠付きの背景
    fun box(fill: Int, stroke: Int, strokeW: Int = 2): Drawable {
        if (Theme.pop) {
            val edge = if (stroke == Theme.YELLOW || stroke == Theme.DIM2 || stroke == Theme.BG) stroke else Theme.WHITE
            return PopCard(dp, if (Color.alpha(fill) == 0) Theme.BG else fill, edge, cards++)
        }
        return GradientDrawable().apply { setColor(fill); setStroke(px(strokeW), stroke) }
    }

    // 見出しの小さな札(背景が明るいテーマで文字を読めるようにする)
    private fun tag(v: TextView, color: Int) = v.apply {
        if (!Theme.pop) return@apply
        setTextColor(color)
        background = PopCard(dp, Theme.BG, Theme.BG, cards++)
        setPadding(px(12), px(6), px(16), px(8))
    }

    // 縦に並べるとき、見出しの札だけは文字の幅に合わせる
    fun addLabel(root: LinearLayout, v: TextView, top: Int) =
        root.addView(v, LinearLayout.LayoutParams(if (Theme.pop) wrap else full, wrap).apply { topMargin = px(top) })

    // 設定の区切りの見出し
    fun section(t: String) = tag(TextView(act).apply {
        text = t
        textSize = 13f
        typeface = monoBold
        setTextColor(Theme.CYAN)
        setPadding(0, 0, 0, px(2))
    }, Theme.YELLOW)

    // 画面全体(縦に並べる+スクロール)。root に部品を追加していく
    // tiles:大きいタイルを並べる画面か(ペルソナ4風の背景だけが変わる)
    fun screen(tiles: Boolean = false): Pair<ScrollView, LinearLayout> {
        // 札を並べる画面では、上のアプリ名のバーを出さない
        if (Theme.pop) (act as? AppCompatActivity)?.supportActionBar?.hide()
        act.window.statusBarColor = Theme.BG   // 時計などが読めるよう、どのテーマでも暗い色
        act.window.navigationBarColor = Theme.BG
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            if (!Theme.pop) setBackgroundColor(Theme.BG)
            setPadding(px(24), px(40), px(24), px(24))
        }
        val scroll = ScrollView(act).apply {
            if (Theme.pop) background = PopBackdrop(dp, tiles) else setBackgroundColor(Theme.BG)
            isFillViewport = true
            addView(root)
        }
        return scroll to root
    }

    // タイトル・サブタイトル・区切り線をまとめて追加
    fun header(root: LinearLayout, title: String, subtitle: String) {
        if (Theme.pop) {
            root.addView(PopTitle(act, title, subtitle), LinearLayout.LayoutParams(full, wrap).apply { bottomMargin = px(16) })
            return
        }
        root.addView(TextView(act).apply {
            text = title
            textSize = 30f
            typeface = monoBold
            setTextColor(Theme.YELLOW)
            setShadowLayer(12f, 0f, 0f, Theme.RED)
            letterSpacing = 0.05f
        })
        root.addView(TextView(act).apply {
            text = subtitle
            textSize = 14f
            typeface = mono
            setTextColor(Theme.CYAN)
            setPadding(0, px(4), 0, px(12))
        })
        root.addView(View(act).apply { setBackgroundColor(Theme.YELLOW) },
            LinearLayout.LayoutParams(full, px(2)).apply { bottomMargin = px(12) })
    }

    // 小さな見出し
    fun label(t: String) = TextView(act).apply {
        text = t
        textSize = 12f
        typeface = monoBold
        setTextColor(if (Theme.pop) Pop.INK else Theme.YELLOW)
        setPadding(0, px(18), 0, px(4))
    }

    // 大きなボタン
    fun button(t: String, fill: Int, textColor: Int, stroke: Int, size: Float = 24f, onTap: () -> Unit) =
        Button(act).apply {
            text = t
            textSize = size
            typeface = monoBold
            isAllCaps = false
            // ペルソナ4風では、いちばん目立たせるボタンを白い札にする
            val main = Theme.pop && fill == Theme.YELLOW
            setTextColor(if (main) Pop.ORANGE else textColor)
            background = if (main) box(Theme.WHITE, Theme.BG) else box(fill, stroke, 2)
            stateListAnimator = null
            setPadding(0, px(14), 0, px(14))
            setOnClickListener { onTap() }
        }

    // [■] / [  ] のチェックボックス風の切り替え
    fun toggle(onText: String, offText: String, get: () -> Boolean, set: (Boolean) -> Unit, size: Float = 15f) =
        TextView(act).apply {
            textSize = size
            typeface = monoBold
            setPadding(px(12), px(10), px(12), px(10))
            fun show() {
                val on = get()
                text = if (on) "[■] $onText" else "[  ] $offText"
                setTextColor(if (on) Theme.YELLOW else Theme.DIM3)
                background = box(Theme.PANEL, if (on) Theme.YELLOW else Theme.DIM2, 1)
            }
            show()
            setOnClickListener { set(!get()); show() }
        }

    // 選択肢のボタン(テーマ選択など)
    fun choice(title: String, selected: Boolean, onTap: () -> Unit) = TextView(act).apply {
        text = if (selected) "[■] $title" else "[  ] $title"
        textSize = 15f
        typeface = monoBold
        gravity = Gravity.CENTER
        setPadding(px(8), px(10), px(8), px(10))
        setTextColor(if (selected) Theme.YELLOW else Theme.DIM3)
        background = box(Theme.PANEL, if (selected) Theme.YELLOW else Theme.DIM2, 1)
        setOnClickListener { onTap() }
    }

    // 普通の入力欄(アドレスなど)
    fun textField(hint: String, value: String) = EditText(act).apply {
        this.hint = hint
        textSize = 16f
        typeface = mono
        setTextColor(Theme.WHITE)
        setHintTextColor(Theme.DIM)
        background = box(Theme.PANEL, Theme.RED, 1)
        setPadding(px(12), px(10), px(12), px(10))
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setText(value)
    }

    // APIキーの入力欄(入力した文字は「*」で隠す)
    fun secretField(hint: String, value: String) = EditText(act).apply {
        this.hint = hint
        textSize = 16f
        typeface = mono
        setTextColor(Theme.WHITE)
        setHintTextColor(Theme.DIM)
        background = box(Theme.PANEL, Theme.RED, 1)
        setPadding(px(12), px(10), px(12), px(10))
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        transformationMethod = AsteriskMask
        setText(value)
    }

    // スライダー(min〜max の値を選ぶ)
    fun slider(min: Int, max: Int, value: Int, onChange: (Int, Boolean) -> Unit) = SeekBar(act).apply {
        this.max = max - min
        progress = (value - min).coerceIn(0, max - min)
        progressTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else Theme.YELLOW)
        thumbTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else Theme.CYAN)
        progressBackgroundTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else Theme.RED)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = onChange(p + min, fromUser)
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    // プルダウン(選び直したときだけ、選んだ番号を onSelect に渡す)
    fun dropdown(items: List<String>, selected: Int, onSelect: (Int) -> Unit) = Spinner(act).apply {
        fun cell(text: String, drop: Boolean) = TextView(act).apply {
            this.text = if (drop) text else "▼ $text"
            textSize = 15f
            typeface = monoBold
            setTextColor(Theme.YELLOW)
            setBackgroundColor(if (drop) Theme.PANEL else Color.TRANSPARENT)
            setPadding(px(12), px(10), px(12), px(10))
        }
        adapter = object : ArrayAdapter<String>(act, 0, items) {
            override fun getView(pos: Int, convertView: View?, parent: android.view.ViewGroup) = cell(items[pos], false)
            override fun getDropDownView(pos: Int, convertView: View?, parent: android.view.ViewGroup) = cell(items[pos], true)
        }
        background = box(Theme.PANEL, Theme.YELLOW, 1)
        setPopupBackgroundDrawable(box(Theme.PANEL, Theme.YELLOW, 1))
        setSelection(selected, false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            var last = selected   // 今選ばれている番号(同じ番号の通知は無視する)
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != last) { last = pos; onSelect(pos) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    // 色を選ぶ丸いボタン
    fun swatch(color: Int, selected: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        if (selected) setStroke(px(3), Color.WHITE) else setStroke(px(1), Theme.DIM2)
    }

    // 画面の一番下の小さな文字
    fun footer() = TextView(act).apply {
        text = "SYS://LINGUA_CHIP  STATUS: ONLINE"
        textSize = 11f
        typeface = mono
        setTextColor(if (Theme.pop) Pop.INK else Theme.DIM)
        setPadding(0, px(24), 0, 0)
    }
}

// 入力した文字をすべて「*」で表示する
object AsteriskMask : PasswordTransformationMethod() {
    override fun getTransformation(source: CharSequence, view: View): CharSequence =
        object : CharSequence {
            override val length: Int get() = source.length
            override fun get(index: Int): Char = '*'
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                "*".repeat(endIndex - startIndex)
            override fun toString(): String = "*".repeat(length)
        }
}
