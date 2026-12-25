package com.example.livetranslator

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.PopupWindow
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

    val mono: Typeface = if (Theme.pop) Typeface.DEFAULT_BOLD else if (Theme.fx) Typeface.MONOSPACE else Typeface.DEFAULT
    val monoBold: Typeface = if (Theme.fx) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.DEFAULT_BOLD
    private var cards = 0   // 札の傾きを交互に変えるための番号
    var evenCards = false   // 札の傾きをそろえる(表のように並べる画面用)
    val full = LinearLayout.LayoutParams.MATCH_PARENT
    val wrap = LinearLayout.LayoutParams.WRAP_CONTENT

    // 枠付きの背景
    fun box(fill: Int, stroke: Int, strokeW: Int = 2): Drawable {
        if (Theme.pop) {
            val edge = if (stroke == Theme.YELLOW || stroke == Theme.DIM2 || stroke == Theme.BG) stroke else Theme.WHITE
            return PopCard(dp, if (Color.alpha(fill) == 0) Theme.BG else fill, edge, if (evenCards) 0 else cards++)
        }
        if (Theme.fx) return CyberPanel(dp, fill, stroke, dp * strokeW)
        return GradientDrawable().apply { setColor(fill); setStroke(px(strokeW), stroke); if (!Theme.fx) cornerRadius = dp * 6 }
    }

    // 見出しの小さな札(背景が明るいテーマで文字を読めるようにする)
    private fun tag(v: TextView, color: Int) = v.apply {
        if (Theme.fx) { background = CyberLine(dp, Theme.CYAN); setPadding(0, 0, 0, px(6)) }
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
        // 上のアプリ名のバーは出さない(見出しと重なるため)
        (act as? AppCompatActivity)?.supportActionBar?.hide()
        act.window.statusBarColor = Theme.BG   // 時計などが読めるよう、どのテーマでも暗い色
        act.window.navigationBarColor = Theme.BG
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(40), px(24), px(24))
        }
        val scroll = ScrollView(act).apply {
            background = if (Theme.pop) PopBackdrop(dp, tiles) else if (Theme.fx) CyberBackdrop(dp, if (tiles) 1f else 0.45f)
                else android.graphics.drawable.ColorDrawable(Theme.BG)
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
        if (Theme.fx) {
            root.addView(CyberTitle(act, title, subtitle), LinearLayout.LayoutParams(full, wrap).apply { bottomMargin = px(12) })
            return
        }
        root.addView(TextView(act).apply {
            text = title
            textSize = 30f
            typeface = monoBold
            setTextColor(Theme.YELLOW)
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

    // 画面を移るボタン(HOME・BACK・END など)。言葉はどのテーマでも同じ
    fun word(t: String, color: Int, tall: Int = 46, onTap: () -> Unit): View =
        (if (Theme.pop) PopWord(act, t, false, tall = tall, color = color) else TextView(act).apply {
            text = t; textSize = 16f; typeface = monoBold; setTextColor(color)
            gravity = Gravity.CENTER
            minHeight = px(tall)
            background = box(Theme.PANEL, color, 1)
            setPadding(px(14), px(6), px(14), px(6))
        }).apply { setOnClickListener { onTap() } }

    // 部品の右端に「i」の丸いアイコンを付ける。押すと、その場に説明の札が出る(外側を押すと消える)
    fun withInfo(v: View, note: String) = FrameLayout(act).apply {
        v.setPadding(v.paddingLeft, v.paddingTop, px(34), v.paddingBottom)
        addView(v, FrameLayout.LayoutParams(full, full))
        val onCard = v.background != null   // 札の上は明るい色、背景に直接置くときは濃い色
        addView(object : View(act) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            // 高さは隣の部品に合わせる(自分からは広がらない)
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w),
                if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 0)
            override fun onDraw(c: Canvas) {
                val x = width - px(20).toFloat()
                val y = height / 2f - if (Theme.pop) dp * 1.5f else 0f
                p.color = if (onCard || !Theme.pop) Theme.CYAN else Pop.INK
                c.drawCircle(x, y, dp * 9, p)
                p.color = if (onCard || !Theme.pop) Theme.BG else Theme.YELLOW
                c.drawCircle(x, y - dp * 4.4f, dp * 1.6f, p)
                c.drawRect(x - dp * 1.4f, y - dp * 1.6f, x + dp * 1.4f, y + dp * 5.6f, p)
            }
        }.apply {
            contentDescription = "説明"
            elevation = dp * 8   // ボタンより手前に置く
            outlineProvider = null
            setOnClickListener { showNote(it, note) }
        }, FrameLayout.LayoutParams(px(38), full, Gravity.END))
    }

    // 大きいボタンの右上に「i」を付ける。印だけが説明を開き、ほかの場所はボタンのまま
    fun withDot(v: View, note: String, dot: Int, mark: Int) = FrameLayout(act).apply {
        addView(v, FrameLayout.LayoutParams(full, wrap))
        addView(object : View(act) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                val x = width / 2f; val y = height / 2f
                p.color = dot; c.drawCircle(x, y, dp * 10, p)
                p.color = mark; c.drawCircle(x, y - dp * 5.4f, dp * 1.9f, p)
                c.drawRect(x - dp * 1.7f, y - dp * 2, x + dp * 1.7f, y + dp * 6.8f, p)
            }
        }.apply {
            contentDescription = "説明"
            setOnClickListener { showNote(it, note) }
        }, FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP or Gravity.END))
    }

    private fun showNote(anchor: View, note: String) {
        val text = TextView(act).apply {
            this.text = note
            textSize = 14f
            typeface = mono
            setTextColor(Theme.WHITE)
            setLineSpacing(0f, 1.2f)
            maxWidth = px(320)
            background = box(Theme.PANEL, Theme.CYAN, 2)
            setPadding(px(16), px(12), px(18), px(16))
        }
        PopupWindow(text, wrap, wrap, true).apply {
            setBackgroundDrawable(GradientDrawable())
            isOutsideTouchable = true
            showAsDropDown(anchor, 0, 0, Gravity.END)
        }
    }

    // 普通の入力欄(アドレスなど)
    fun textField(hint: String, value: String) = EditText(act).apply {
        this.hint = hint
        textSize = 16f
        typeface = mono
        setTextColor(Theme.WHITE)
        setHintTextColor(Theme.DIM)
        background = box(Theme.PANEL, if (Theme.fx) Theme.RED else Theme.DIM, 1)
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
        background = box(Theme.PANEL, if (Theme.fx) Theme.RED else Theme.DIM, 1)
        setPadding(px(12), px(10), px(12), px(10))
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        typeface = mono   // パスワード用の入力欄にすると、書体が変わるため
        transformationMethod = AsteriskMask
        setText(value)
    }

    // スライダー(min〜max の値を選ぶ)
    fun slider(min: Int, max: Int, value: Int, onChange: (Int, Boolean) -> Unit) = SeekBar(act).apply {
        this.max = max - min
        progress = (value - min).coerceIn(0, max - min)
        progressTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else Theme.YELLOW)
        thumbTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else Theme.CYAN)
        progressBackgroundTintList = ColorStateList.valueOf(if (Theme.pop) Pop.INK else if (Theme.fx) Theme.RED else Theme.DIM)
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
