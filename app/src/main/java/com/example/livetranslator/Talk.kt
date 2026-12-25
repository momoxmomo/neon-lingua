package com.example.livetranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

// ペルソナ風テーマの字幕:会話シーンのように、最新の文は大きな吹き出し、前の文は互い違いの札
object Talk {
    val EN_ON_YELLOW = Color.rgb(184, 67, 0)
    val EN_ON_WHITE = Color.rgb(201, 79, 0)
    const val TYPE_MAX = 900L          // 1文を出しきるまでの時間の上限(ミリ秒)
    private const val TYPE_CHAR = 35L  // 1文字あたりの時間

    fun path(vararg p: Float) = Path().apply {
        moveTo(p[0], p[1])
        for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
        close()
    }

    // 前の文の札の形
    fun slip(w: Float, h: Float, dp: Float): Path {
        val t = min(h * 0.08f, dp * 4); val s = min(w * 0.015f, dp * 4)
        return path(0f, t, w, 0f, w - s, h - t * 0.75f, s, h)
    }

    // 1文字ずつ出す。残りも透明で置いておくので、途中で吹き出しの大きさや改行が変わらない
    // from:差し替え前の訳(同じ書き出しは出したままにする)
    fun typed(from: String, to: String, age: Long): CharSequence {
        val keep = from.commonPrefixWith(to).length
        val time = min(TYPE_MAX, (to.length - keep) * TYPE_CHAR)
        if (age >= time) return to
        var n = keep + ((to.length - keep) * age / time).toInt()
        if (n in 1 until to.length && to[n].isLowSurrogate()) n--
        return SpannableString(to).apply {
            setSpan(ForegroundColorSpan(Color.TRANSPARENT), n, to.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

// 字幕ウィンドウの背景:黄とオレンジの面に、斜めに走るテレビ色の帯
class TalkBackdrop(dp: Float) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        fun shape(color: Int, vararg p: Float) {
            paint.color = color
            c.drawPath(Talk.path(*FloatArray(p.size) { if (it % 2 == 0) p[it] * w else p[it] * h }), paint)
        }
        c.drawColor(Color.rgb(255, 157, 0))
        shape(Color.rgb(255, 196, 0), 0f, 0f, 0.41f, 0f, 0.13f, 1f, 0f, 1f)
        Pop.RAINBOW.forEachIndexed { i, col ->
            val x = 0.433f + i * 0.0476f; val y = 0.739f - i * 0.0716f
            shape(col, x, 0f, x + 0.0487f, 0f, 1f, y, 1f, y + 0.0716f)
        }
        shape(Pop.INK, 0.671f, 0f, 1f, 0f, 1f, 0.453f)
        shape(Color.rgb(255, 122, 0), 0f, 1f, 0f, 0.808f, 1f, 0.924f, 1f, 1f)
        Pop.dots(c, paint, w, h, dp * 11, dp * 2.4f, Color.argb(40, 0, 0, 0))
    }
}

// 最新の文の、とがった吹き出し
class TalkBalloon(dp: Float, private val fill: Int) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        val w = bounds.width() - dp * 4; val h = bounds.height() - dp * 5
        // e:内側へ縮める幅
        fun shape(e: Float) = Talk.path(
            dp * 14 + e, dp * 9 + e, w - e * 1.2f, e, w - dp * 6 - e, h - dp * 3 - e, dp * 23 + e, h - e,
            dp * 19 + e, h * 0.64f, e * 2.2f, h * 0.52f, dp * 17 + e, h * 0.46f)
        c.save()
        c.translate(dp * 4, dp * 5)
        paint.color = Pop.INK; c.drawPath(shape(0f), paint)
        c.restore()
        paint.color = Color.WHITE; c.drawPath(shape(0f), paint)
        val inner = shape(dp * 4)
        paint.color = fill; c.drawPath(inner, paint)
        c.save()
        c.clipPath(inner)
        paint.color = Pop.INK
        c.drawPath(Talk.path(w - dp * 88, h, w, h - dp * 44, w, h), paint)
        c.restore()
    }
}

// 前の文の札
class TalkSlip(dp: Float, private val fill: Int) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        paint.color = fill
        c.drawPath(Talk.slip(bounds.width().toFloat(), bounds.height().toFloat(), dp), paint)
    }
}

// 吹き出しの右下で上下に動く▼
class TalkArrow(ctx: Context) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp * 1.8f; strokeJoin = Paint.Join.MITER }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(c: Canvas) {
        c.translate(0f, dp * 4 * abs(sin(SystemClock.uptimeMillis() % 1400 / 1400.0 * Math.PI)).toFloat())
        val v = Talk.path(dp * 2, dp * 4, dp * 22, dp * 1.5f, dp * 13, dp * 16)
        p.style = Paint.Style.FILL; p.color = Pop.PINK; c.drawPath(v, p)
        p.style = Paint.Style.STROKE; p.color = Color.WHITE; c.drawPath(v, p)
        postInvalidateOnAnimation()
    }
}

// 切り貼り文字の名札。幅に入りきらない分は「…」にする
class TalkName(ctx: Context, private val chip: Float) : View(ctx) {
    private class Letter(val s: String, val x: Float, val w: Float)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL); textSize = chip * 0.76f; textAlign = Paint.Align.CENTER
    }
    private var letters = listOf<Letter>()
    var text = ""
        set(v) { if (field != v) { field = v; contentDescription = v; requestLayout(); invalidate() } }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val max = MeasureSpec.getSize(widthSpec) - chip
        val it = BreakIterator.getCharacterInstance().also { b -> b.setText(text) }
        val out = mutableListOf<Letter>()
        var x = chip * 0.3f
        var from = it.first(); var to = it.next()
        while (to != BreakIterator.DONE) {
            var s = text.substring(from, to)
            if (s.isBlank()) x += chip * 0.3f
            else {
                if (out.size % 5 == 3) s = s.lowercase()
                fun wide(t: String) = maxOf(chip * 0.8f, ink.measureText(t) + chip * 0.34f)
                val last = x + wide(s) + chip > max && to < text.length
                if (last) s = "…"
                out.add(Letter(s, x, wide(s)))
                x += wide(s) + chip * 0.08f
                if (last) break
            }
            from = to; to = it.next()
        }
        letters = out
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (chip * 1.45f + x * RISE).toInt())
    }

    override fun onDraw(c: Canvas) {
        val base = height - chip * 1.2f
        letters.forEachIndexed { i, l ->
            c.save()
            c.translate(l.x + l.w / 2, base - l.x * RISE + chip / 2 + chip * floatArrayOf(0f, -0.09f, 0.06f)[i % 3])
            c.rotate(floatArrayOf(-7f, 2f, -4f, 4f, -6f)[i % 5])
            val k = floatArrayOf(1.1f, 0.94f, 1f)[i % 3]
            c.scale(k, k)
            val w = l.w / 2; val h = chip / 2; val s = chip * 0.09f
            fill.color = Color.argb(130, 0, 0, 0); c.drawRect(-w + s, -h + s, w + s, h + s, fill)
            fill.color = BACK[i % 4]; c.drawRect(-w, -h, w, h, fill)
            ink.color = FRONT[i % 4]
            c.drawText(l.s, 0f, -(ink.ascent() + ink.descent()) / 2, ink)
            c.restore()
        }
    }

    private companion object {
        const val RISE = 0.05f   // 右へ行くほど上がる傾き
        val BACK = intArrayOf(Color.WHITE, Pop.INK, Pop.PINK, Pop.YELLOW)
        val FRONT = intArrayOf(Pop.INK, Pop.YELLOW, Color.WHITE, Pop.INK)
    }
}

// 字幕を縦に並べる枠。ペルソナ風では、下に入りきらない札を途中で切らずに隠す
class CaptionColumn(ctx: Context) : LinearLayout(ctx) {
    var always: View? = null   // 入りきらなくても出す行(最新の文)

    init { orientation = VERTICAL }

    override fun measureChildWithMargins(child: View, wSpec: Int, wUsed: Int, hSpec: Int, hUsed: Int) =
        if (Theme.pop) super.measureChildWithMargins(child, wSpec, wUsed, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), 0)
        else super.measureChildWithMargins(child, wSpec, wUsed, hSpec, hUsed)

    override fun drawChild(c: Canvas, child: View, time: Long) =
        if (Theme.pop && child !== always && child.bottom > height) false else super.drawChild(c, child, time)
}
