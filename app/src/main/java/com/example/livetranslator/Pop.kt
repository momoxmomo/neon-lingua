package com.example.livetranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.PathParser
import kotlin.math.min

// 「ペルソナ4風」テーマの絵:黄色の背景、斜めの虹、傾いた黒い札
object Pop {
    val INK = Color.rgb(22, 19, 12)
    val YELLOW = Color.rgb(255, 230, 0)
    val ORANGE = Color.rgb(255, 106, 0)
    val PINK = Color.rgb(255, 61, 127)
    val GREEN = Color.rgb(76, 207, 58)
    val BLUE = Color.rgb(34, 184, 240)
    val RAINBOW = intArrayOf(PINK, Color.rgb(255, 138, 0), Color.WHITE, GREEN, BLUE)
    val ROW_COLORS = intArrayOf(YELLOW, PINK, BLUE, GREEN, Color.rgb(255, 138, 0))   // 字幕の行ごとの色

    // 右上から左下へ走る虹の帯
    fun rainbow(c: Canvas, p: Paint, top: Float, bottom: Float, x: Float, band: Float, slant: Float, alpha: Int = 255) {
        RAINBOW.forEachIndexed { i, col ->
            p.color = Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col))
            val l = x + band * i
            c.drawPath(Path().apply {
                moveTo(l, top); lineTo(l + band + 1, top)
                lineTo(l + band + 1 - slant, bottom); lineTo(l - slant, bottom); close()
            }, p)
        }
    }

    fun dots(c: Canvas, p: Paint, w: Float, h: Float, step: Float, r: Float, color: Int) {
        p.color = color
        var y = step / 2
        while (y < h) {
            var x = step / 2
            while (x < w) { c.drawCircle(x, y, r, p); x += step }
            y += step
        }
    }
}

abstract class PopDrawable(protected val dp: Float) : Drawable() {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// アプリの画面の背景
// above:この部品より上にある部分の高さ(上の部品と絵柄をつなげるため)
class PopBackdrop(dp: Float, private val tiles: Boolean, private val above: () -> Int = { 0 }) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        c.save()
        c.clipRect(bounds)
        val up = above().toFloat()
        c.translate(0f, -up)
        val w = bounds.width().toFloat(); val h = bounds.height() + up
        c.drawColor(Pop.YELLOW)
        val k = w / 1080f
        fun ring(x: Float, y: Float, vararg a: Pair<Int, Int>) = a.forEach { (r, col) ->
            paint.color = col; c.drawCircle(x, y, r * k, paint)
        }
        ring(90 * k, h + 60 * k, 1000 to Color.rgb(255, 212, 0), 850 to Pop.YELLOW, 700 to Color.rgb(255, 200, 0),
            530 to Pop.YELLOW, 390 to Color.rgb(255, 180, 0))
        ring(1050 * k, -40 * k, 700 to Color.rgb(255, 190, 0), 530 to Pop.YELLOW, 390 to Color.rgb(255, 157, 0))
        // 説明文の多い長い画面では、帯が文字に重なりにくいよう右側に細く通す
        if (tiles) Pop.rainbow(c, paint, 0f, h, 640 * k, 74 * k, 760 * k)
        else Pop.rainbow(c, paint, 0f, h, w * 0.86f, w * 0.045f, w * 0.12f)
        Pop.dots(c, paint, w, h, 24 * k, 4.2f * k, Color.argb(110, 255, 150, 0))
        c.restore()
    }
}

// 傾いた札(影と縁つき)。seed ごとに傾き方が変わる
class PopCard(dp: Float, private val fill: Int, private val stroke: Int, private val seed: Int = 0) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        val b = RectF(bounds)
        val s = dp * 3
        val t = min(dp * 4, b.height() * 0.08f)
        val flip = seed % 2 == 0
        fun quad(inset: Float, dx: Float, dy: Float) = Path().apply {
            moveTo(b.left + inset + dx, b.top + inset + dy + if (flip) t else 0f)
            lineTo(b.right - s - inset + dx, b.top + inset + dy + if (flip) 0f else t)
            lineTo(b.right - s - inset - dp * 2 + dx, b.bottom - s - inset + dy - if (flip) t else 0f)
            lineTo(b.left + inset + dp * 2 + dx, b.bottom - s - inset + dy - if (flip) 0f else t)
            close()
        }
        paint.color = Color.argb(75, 60, 40, 0)
        c.drawPath(quad(0f, s, s), paint)
        paint.color = stroke
        c.drawPath(quad(0f, 0f, 0f), paint)
        paint.color = fill
        c.drawPath(quad(dp * 2.5f, 0f, 0f), paint)
    }
}

// 字幕の動き:札が横から飛び込み、5色の帯が横切ると訳に変わる
object PopMotion {
    const val ENTER = 320L      // 飛び込む時間(ミリ秒)
    const val WIPE = 560L       // 帯が横切る時間
    private val over = OvershootInterpolator(2.2f)
    private val ease = AccelerateDecelerateInterpolator()

    fun slide(age: Long, width: Float): Float =
        if (age >= ENTER) 0f else -(1f - over.getInterpolation(age.toFloat() / ENTER)) * width * 0.6f

    // 帯は合わせて幅の1.3倍。ちょうど半分の時点で行全体が隠れるので、その裏で文字を差し替える
    fun wipe(c: Canvas, p: Paint, w: Float, h: Float, progress: Float) {
        val band = w * 0.26f
        val slant = min(h * 0.3f, w * 0.12f)
        val x = -band * 5 + (w + band * 5 + slant) * ease.getInterpolation(progress)
        Pop.rainbow(c, p, 0f, h, x, band, slant)
    }
}

// アプリ全体で使う英字:横広で斜めの自作の字形。頭文字だけ傾けた紙片に入れる
// (Echo のデッキ p4.js の NUM と同じ形。B・F・G だけはここで足した)
object PopType {
    private class Glyph(val width: Float, d: String) { val path: Path = PathParser.createPathFromPathData(d) }

    private const val WIDE = 1.4f
    private const val HEAD = 4f     // 頭文字の紙片がはみ出す幅
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.7f
        strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.MITER
    }

    // 字の位置(横は WIDE 倍する前の目盛り)。頭文字の紙片のあとは少し空ける
    private fun gap(i: Int) = if (i == 0) 0f else 3.4f + if (i == 1) 4.6f else 0f

    // 1目盛りを1としたときの全体の幅(高さは紙片を含めて約20)
    fun width(text: String): Float =
        HEAD + text.mapNotNull { SHAPES[it] }.withIndex().sumOf { (i, g) -> (gap(i) + g.width).toDouble() }.toFloat() * WIDE

    // cx・cy を中心に描く。maxU は1目盛りの大きさの上限
    fun draw(c: Canvas, text: String, cx: Float, cy: Float, maxW: Float, maxU: Float,
             ink: Int, head: Int, edge: Int = Color.WHITE) {
        val total = width(text)
        val u = min(maxU, maxW / total)
        c.save()
        c.translate(cx - total * u / 2, cy - 7 * u)
        c.scale(u, u)
        var at = 0f
        text.mapNotNull { SHAPES[it] }.forEachIndexed { i, g ->
            at += gap(i)
            c.save()
            c.translate(HEAD + at * WIDE, 0f)
            if (i == 0) c.rotate(-6f, g.width * WIDE / 2, 7f)
            else { c.concat(Matrix().apply { setSkew(-0.2126f, 0f) }); c.translate(1.5f, 0f) }
            c.scale(WIDE, 1f)
            if (i == 0) {
                val r = g.width
                fun chip(e: Float) = Path().apply {
                    moveTo(-2.9f - e, -3.4f - e); lineTo(r + 3f + e, -2.8f - e)
                    lineTo(r + 2.5f + e, 17.4f + e); lineTo(-2.5f - e, 16.9f + e); close()
                }
                fill.color = edge; c.drawPath(chip(1.1f), fill)
                fill.color = Pop.INK; c.drawPath(chip(0f), fill)
            }
            line.color = if (i == 0) head else ink
            c.drawPath(g.path, line)
            c.restore()
            at += g.width
        }
        c.restore()
    }

    private val SHAPES = mapOf(
        'A' to Glyph(8f, "M-.2 15.2L3.2 0L4.8 0L8.2 15.2M1.6 10L6.4 10"),
        'D' to Glyph(7f, "M0 0L2.8 0C5.6 0 7 2.8 7 7C7 11.2 5.6 14 2.8 14L0 14Z"),
        'E' to Glyph(6.2f, "M6.2 0L0 0L0 14L6.4 14M0 7L5.4 7"),
        'H' to Glyph(6.8f, "M0 -1.2L0 15.2M6.8 -1.2L6.8 15.2M0 7L6.8 7"),
        'N' to Glyph(7.2f, "M0 15.2L0 0L1 0L6.2 14L7.2 14L7.2 -1.2"),
        'C' to Glyph(7f, "M7 2.8C6.2 .9 5 0 3.7 0C1.3 0 0 3.2 0 7C0 10.8 1.3 14 3.7 14C5 14 6.2 13.1 7 11.2"),
        'I' to Glyph(0f, "M0 -1.2L0 15.2"),
        'L' to Glyph(6f, "M0 -1.2L0 14L6 14"),
        'M' to Glyph(8.8f, "M0 15.2L0 0L1 0L4.4 9L7.8 0L8.8 0L8.8 15.2"),
        'O' to Glyph(7.8f, "M3.9 0C6.4 0 7.8 3 7.8 7C7.8 11 6.4 14 3.9 14C1.4 14 0 11 0 7C0 3 1.4 0 3.9 0Z"),
        'R' to Glyph(7f, "M0 15.2L0 0L3.6 0C5.8 0 6.9 1.6 6.9 4C6.9 6.4 5.8 8 3.6 8L0 8M3.2 8L7.2 15.2"),
        'S' to Glyph(6.9f, "M6.6 2.6C5.9 .8 4.8 0 3.4 0C1.6 0 .4 1.3 .4 3.4C.4 7.4 6.9 6.2 6.9 10.4C6.9 12.7 5.5 14 3.5 14C1.8 14 .6 13.1 0 11.2"),
        'T' to Glyph(6.4f, "M-.8 0L7.2 0M3.2 0L3.2 15.2"),
        'V' to Glyph(7.6f, "M-.3 -1.2L3.3 14L4.3 14L7.9 -1.2"),
        'B' to Glyph(6.8f, "M0 0L3.4 0C5.4 0 6.3 1.4 6.3 3.4C6.3 5.4 5.4 6.8 3.4 6.8L0 6.8M0 0L0 14L3.6 14C5.8 14 6.8 12.6 6.8 10.4C6.8 8.2 5.8 6.8 3.6 6.8"),
        'F' to Glyph(6.2f, "M6.2 0L0 0L0 15.2M0 7L5.4 7"),
        'G' to Glyph(7f, "M7 2.8C6.2 .9 5 0 3.7 0C1.3 0 0 3.2 0 7C0 10.8 1.3 14 3.7 14C5.6 14 7 12.6 7 10.6L7 7.8L4 7.8"),
        'K' to Glyph(7f, "M0 -1.2L0 15.2M6.8 -1.2L.8 8M2.8 5.6L7.2 15.2"),
        'P' to Glyph(6.9f, "M0 15.2L0 0L3.6 0C5.8 0 6.9 1.6 6.9 4C6.9 6.4 5.8 8 3.6 8L0 8"),
        'U' to Glyph(7f, "M0 -1.2L0 9.2C0 12.4 1.3 14 3.5 14C5.7 14 7 12.4 7 9.2L7 -1.2"),
        'X' to Glyph(7.2f, "M0 -1.2L7.2 15.2M7.2 -1.2L0 15.2"),
        '/' to Glyph(3f, "M0 15.2L3 -1.2"),
    )
}

// P4 HOME と同じ大きいタイル:番号・絵・角文字・色の帯に日本語(横幅いっぱいの正方形)
class PopTile(ctx: Context, private val number: Int, private val title: String, private val label: String,
              private val icon: Icon, private val color: Int, private val solid: Boolean = false) : View(ctx) {

    // fill:塗る / line:線で描く / hole:札の色で抜く(120×80 の座標。線の太さは width)
    class Icon(val fill: String = "", val line: String = "", val hole: String = "",
               val holeLine: String = "", val width: Float = 8f)

    companion object {
        val TALK = Icon(fill = "M24 14H96V56H62L46 71V56H24Z", holeLine = "M36 28H84M36 42H68", width = 6f)
        val TUBE = Icon(fill = "M36 15H84A14 14 0 0 1 98 29V53A14 14 0 0 1 84 67H36A14 14 0 0 1 22 53V29A14 14 0 0 1 36 15Z",
            hole = "M51 28L75 41L51 54Z")
        val POWER = Icon(line = "M60 10V36M43 19A27 27 0 1 0 77 19", width = 10f)
        val SCREEN = Icon(line = "M50 6L60 16L74 5M26 18H94V64H26Z", fill = "M52 30L74 41L52 52Z", width = 7f)
        val GEAR = Icon(fill = (0 until 4).joinToString("") { i ->
            val a = Math.toRadians(45.0 * i); val s = Math.sin(a); val k = Math.cos(a)
            fun p(x: Double, y: Double) = "${60 + x * k - y * s} ${40 + x * s + y * k}"
            "M${p(-7.5, -31.0)}L${p(7.5, -31.0)}L${p(7.5, 31.0)}L${p(-7.5, 31.0)}Z"
        } + "M38 40A22 22 0 1 1 82 40A22 22 0 1 1 38 40Z", hole = "M50 40A10 10 0 1 1 70 40A10 10 0 1 1 50 40Z")
    }

    private val base = if (solid) Color.WHITE else Pop.INK
    private val edge = if (solid) Pop.INK else Color.WHITE
    private val ink = if (solid) Pop.INK else color
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paths = listOf(icon.fill, icon.line, icon.hole, icon.holeLine)
        .map { if (it.isBlank()) null else PathParser.createPathFromPathData(it) }

    init {
        contentDescription = label
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        // 横向きのときに大きくなりすぎないようにする
        val w = min(MeasureSpec.getSize(widthSpec), (resources.displayMetrics.heightPixels * 0.42f).toInt())
        setMeasuredDimension(w, w)
    }

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    private fun quad(c: Canvas, col: Int, vararg v: Float) {
        p.style = Paint.Style.FILL
        p.color = col
        c.drawPath(Path().apply {
            moveTo(v[0], v[1]); for (i in 2 until v.size step 2) lineTo(v[i], v[i + 1]); close()
        }, p)
    }

    private fun shape(c: Canvas, path: Path?, col: Int, stroke: Float) {
        if (path == null) return
        p.color = col
        p.style = if (stroke > 0) Paint.Style.STROKE else Paint.Style.FILL
        p.strokeWidth = stroke
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, p)
    }

    override fun onDraw(c: Canvas) {
        c.save()
        c.scale(width / 120f, height / 120f)
        val zoom = if (isPressed) 0.90f else 0.95f      // 押している間は少し縮む
        c.scale(zoom, zoom, 60f, 60f)
        c.rotate(floatArrayOf(-2f, 1.4f, -1f, 2f, -1.6f)[number % 5], 60f, 60f)
        quad(c, Color.argb(115, 120, 60, 0), 8f, 6f, 122f, 8f, 118f, 122f, 4f, 118f)
        quad(c, edge, 3.6f, 1.2f, 118f, 3.6f, 114.5f, 118f, 0f, 114.5f)
        quad(c, base, 6.2f, 3.8f, 115.3f, 6.1f, 112f, 115.3f, 2.7f, 112f)
        p.style = Paint.Style.FILL
        p.color = ink
        p.textAlign = Paint.Align.LEFT
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
        p.textSize = 7.5f
        c.drawText("CH %02d".format(number), 9f, 14f, p)
        c.save()
        c.translate(8f, 7f); c.scale(0.86f, 0.86f)
        shape(c, paths[0], ink, 0f)
        shape(c, paths[1], ink, icon.width)
        shape(c, paths[2], base, 0f)
        shape(c, paths[3], base, icon.width)
        c.restore()
        PopType.draw(c, title, 58f, 82f, 92f, 1.2f, if (solid) Pop.ORANGE else Color.WHITE, if (solid) Pop.YELLOW else color,
            if (solid) Pop.INK else Color.WHITE)
        quad(c, if (solid) Pop.YELLOW else color, 10f, 96f, 108f, 94f, 106f, 109.5f, 8f, 111.5f)
        p.style = Paint.Style.FILL
        p.color = Pop.INK
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 10.5f
        val fit = 90f / p.measureText(label)
        if (fit < 1f) p.textSize *= fit
        c.drawText(label, 58f, 106.5f, p)
        c.restore()
    }
}

// 見出し:角ばった文字を描いた黒い札と、その下の黄色い帯
class PopTitle(ctx: Context, private val title: String, private val subtitle: String) : View(ctx) {

    private val dp = ctx.resources.displayMetrics.density
    private val card = PopCard(dp, Pop.INK, Color.WHITE)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hasBand = subtitle.isNotBlank()

    init { contentDescription = "$title $subtitle".trim() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), ((if (hasBand) 124 else 58) * dp).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        card.setBounds(0, 0, width, height)
        card.draw(c)
        c.save()
        c.rotate(-0.8f, w / 2, h / 2)
        val band = if (hasBand) dp * 30 else 0f
        val room = h - band - dp * (if (hasBand) 44 else 32)
        PopType.draw(c, title, w / 2, dp * 14 + room / 2, w - dp * 50, room / 17f, Color.WHITE, Pop.YELLOW)
        if (hasBand) {
            val b = h - dp * 14
            fill.color = Pop.YELLOW
            c.drawPath(Path().apply {
                moveTo(dp * 16, b - band); lineTo(w - dp * 16, b - band)
                lineTo(w - dp * 20, b); lineTo(dp * 12, b); close()
            }, fill)
            fill.color = Pop.INK
            fill.typeface = Typeface.DEFAULT_BOLD
            fill.textAlign = Paint.Align.CENTER
            fill.textSize = dp * 14
            val fit = (w - dp * 48) / fill.measureText(subtitle)
            if (fit < 1f) fill.textSize *= fit
            c.drawText(subtitle, w / 2, b - band / 2 - (fill.ascent() + fill.descent()) / 2, fill)
        }
        c.restore()
    }
}
