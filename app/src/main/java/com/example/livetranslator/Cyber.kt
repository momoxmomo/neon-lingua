package com.example.livetranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.PathParser
import kotlin.math.min
import kotlin.random.Random

// サイバーパンクのテーマの絵(夜の街・角を落としたパネル・色ずれする文字・タイル)
object Cyber {
    val HOT = Color.rgb(255, 64, 160)   // 看板や夕日の桃色
    private val bold: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    fun fade(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    // 左上と右下の角を落とした形
    fun cut(b: RectF, k: Float) = Path().apply {
        moveTo(b.left + k, b.top); lineTo(b.right, b.top); lineTo(b.right, b.bottom - k)
        lineTo(b.right - k, b.bottom); lineTo(b.left, b.bottom); lineTo(b.left, b.top + k); close()
    }

    // 黄と黒の斜めじま
    fun hazard(c: Canvas, p: Paint, b: RectF, color: Int) {
        val h = b.height()
        c.save(); c.clipRect(b)
        p.style = Paint.Style.FILL; p.color = color
        var x = b.left - h
        while (x < b.right) {
            c.drawPath(Path().apply { moveTo(x + h, b.top); lineTo(x + h * 2, b.top); lineTo(x + h, b.bottom); lineTo(x, b.bottom); close() }, p)
            x += h * 2
        }
        c.restore()
    }

    fun barcode(c: Canvas, p: Paint, b: RectF, color: Int) {
        val r = Random(7); var x = b.left; val u = b.width() / 40
        p.style = Paint.Style.FILL; p.color = color
        while (x < b.right) { val w = u * (1 + r.nextInt(3)); c.drawRect(x, b.top, min(x + w, b.right), b.bottom, p); x += w + u * (1 + r.nextInt(2)) }
    }

    // 2.8秒に1回、0.2秒だけ乱れる
    fun glitching(now: Long = SystemClock.uptimeMillis()) = now % 2800 < 200

    // 青と赤がずれて見える文字(x は左端、y は文字の下の線)
    fun text(c: Canvas, p: Paint, t: String, x: Float, y: Float, size: Float, color: Int, shift: Float) {
        p.style = Paint.Style.FILL; p.typeface = bold; p.textAlign = Paint.Align.LEFT; p.textSize = size
        val hard = glitching()
        val d = if (hard) shift * 2.2f else shift
        fun once(dx: Float) {
            p.color = fade(Theme.CYAN, 200); c.drawText(t, x + dx - d, y, p)
            p.color = fade(Theme.RED, 200); c.drawText(t, x + dx + d, y, p)
            p.color = color; c.drawText(t, x + dx, y, p)
        }
        if (!hard) { once(0f); return }
        // 横に3つに切って、まん中だけずらす
        val top = y - size
        for ((i, dx) in listOf(0f, shift * 5, -shift * 2).withIndex()) {
            c.save(); c.clipRect(x - size, top + size * 0.42f * i, x + p.measureText(t) + size, top + size * 0.42f * (i + 1))
            once(dx); c.restore()
        }
    }
}

// 角を落としたパネル。細い横線と、角の小さな飾りが入る
class CyberPanel(dp: Float, private val fill: Int, private val stroke: Int, private val strokeW: Float) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        val b = RectF(bounds).apply { inset(strokeW / 2, strokeW / 2) }
        val k = min(dp * 11, b.height() * 0.28f)
        val shape = Cyber.cut(b, k)
        paint.style = Paint.Style.FILL; paint.color = fill
        c.drawPath(shape, paint)
        c.save(); c.clipPath(shape)
        paint.color = Color.argb(14, 255, 255, 255)
        var y = b.top
        while (y < b.bottom) { c.drawRect(b.left, y, b.right, y + dp * 0.7f, paint); y += dp * 3 }
        c.restore()
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp * 4; paint.color = Cyber.fade(stroke, 40)   // にじむ光
        c.drawPath(shape, paint)
        paint.strokeWidth = strokeW; paint.color = stroke
        c.drawPath(shape, paint)
        paint.style = Paint.Style.FILL
        // 落とした右下の角に三角、左の辺に目印
        c.drawPath(Path().apply { moveTo(b.right, b.bottom - k * 0.55f); lineTo(b.right, b.bottom); lineTo(b.right - k * 0.55f, b.bottom); close() }, paint)
        c.drawRect(b.left, b.centerY() - k * 0.5f, b.left + dp * 3, b.centerY() + k * 0.5f, paint)
    }
}

// 見出しの下に引く、右へ消えていく線
class CyberLine(dp: Float, private val color: Int) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat(); val y = bounds.bottom.toFloat()
        paint.shader = LinearGradient(0f, 0f, w, 0f, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        paint.color = color
        c.drawRect(0f, y - dp, w, y, paint)
        paint.shader = null
        c.drawRect(0f, y - dp * 3, dp * 26, y, paint)
    }
}

class CyberHazard(dp: Float, private val color: Int) : PopDrawable(dp) {
    override fun draw(c: Canvas) = Cyber.hazard(c, paint, RectF(bounds), color)
}

// 背景:夜の街と、奥へ続く格子の床。city を下げるほど控えめになる(0なら街なし)
class CyberBackdrop(dp: Float, private val city: Float, private val above: () -> Int = { 0 }) : PopDrawable(dp) {
    override fun draw(c: Canvas) {
        c.save(); c.clipRect(bounds)
        val up = above().toFloat()
        c.translate(0f, -up)
        val w = bounds.width().toFloat(); val h = bounds.height() + up
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK   // 前に描いた色の透明度が残っていると、背景が透ける
        paint.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(Theme.BG, Color.rgb(16, 12, 34), Color.rgb(12, 9, 24)), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        if (city > 0f) town(c, w, h)
        // 画面全体の細い横線
        paint.style = Paint.Style.FILL; paint.color = Color.argb(10, 255, 255, 255)
        var y = 0f
        while (y < h) { c.drawRect(0f, y, w, y + dp, paint); y += dp * 4 }
        // 四隅の照準(字幕の画面では文字に重なるので出さない)
        paint.color = Cyber.fade(Theme.CYAN, 150)
        val m = dp * 5; val l = dp * 20; val t = dp * 1.5f
        if (city > 0f) for (sx in 0..1) for (sy in 0..1) {
            c.save(); c.scale(if (sx == 0) 1f else -1f, if (sy == 0) 1f else -1f, w / 2, h / 2)
            c.drawRect(m, m, m + l, m + t, paint); c.drawRect(m, m, m + t, m + l, paint)
            c.restore()
        }
        c.restore()
    }

    private fun a(v: Int) = (v * city).toInt()

    private fun town(c: Canvas, w: Float, h: Float) {
        val base = h * 0.80f
        // しま模様の夕日
        val r = min(w, h) * 0.30f; val cx = w * 0.70f; val cy = base - r * 0.75f
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, cy - r, 0f, cy + r, Cyber.fade(Theme.YELLOW, a(150)), Cyber.fade(Cyber.HOT, a(200)), Shader.TileMode.CLAMP)
        c.save()
        for (i in 0 until 7) {
            val y0 = cy - r * 0.1f + i * r * 0.17f
            c.clipRect(0f, y0, w, y0 + r * (0.02f + i * 0.012f), android.graphics.Region.Op.DIFFERENCE)
        }
        c.drawCircle(cx, cy, r, paint); c.restore()
        paint.shader = null
        // 奥と手前のビル
        for (layer in 0..1) {
            val rnd = Random(21 + layer * 5)
            var x = -w * 0.02f
            while (x < w) {
                val bw = w * (0.07f + rnd.nextFloat() * 0.08f)
                val bh = h * (if (layer == 0) 0.16f + rnd.nextFloat() * 0.22f else 0.06f + rnd.nextFloat() * 0.17f)
                paint.color = if (layer == 0) Color.rgb(24, 18, 50) else Color.rgb(11, 9, 25)
                c.drawRect(x, base - bh, x + bw, base, paint)
                paint.color = Cyber.fade(if (layer == 0) Cyber.HOT else Theme.CYAN, a(130))
                c.drawRect(x, base - bh, x + bw, base - bh + dp * 1.2f, paint)
                if (rnd.nextFloat() < 0.4f) c.drawRect(x + bw * 0.6f, base - bh - h * 0.025f, x + bw * 0.6f + dp, base - bh, paint)
                val s = bw / 7
                for (row in 1 until (bh / (s * 1.7f)).toInt()) for (col in 1..5) if (rnd.nextFloat() < 0.24f) {
                    paint.color = Cyber.fade(listOf(Theme.CYAN, Theme.YELLOW, Cyber.HOT)[rnd.nextInt(3)], a(if (layer == 0) 90 else 150))
                    c.drawRect(x + col * s, base - bh + row * s * 1.7f, x + col * s + s * 0.6f, base - bh + row * s * 1.7f + s * 0.7f, paint)
                }
                x += bw + w * 0.006f
            }
        }
        // 縦のネオン看板
        sign(c, "翻訳", w * 0.08f, base - h * 0.055f, w * 0.045f, Theme.CYAN)
        sign(c, "字幕", w * 0.92f, base - h * 0.065f, w * 0.045f, Cyber.HOT)
        // 格子の床
        paint.color = Color.BLACK
        paint.shader = LinearGradient(0f, base, 0f, h, Color.rgb(34, 12, 48), Theme.BG, Shader.TileMode.CLAMP)
        c.drawRect(0f, base, w, h, paint); paint.shader = null
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp; paint.color = Cyber.fade(Theme.CYAN, a(110))
        for (i in -14..14) c.drawLine(w / 2 + i * w * 0.05f, base, w / 2 + i * w * 0.24f, h, paint)
        for (i in 0..7) { val y = base + (h - base) * (i / 7f) * (i / 7f); c.drawLine(0f, y, w, y, paint) }
        paint.style = Paint.Style.FILL
    }

    private fun sign(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int) {
        val b = RectF(x - size * 0.75f, y - size * 1.2f, x + size * 0.75f, y + size * (t.length * 1.1f - 0.6f))
        paint.style = Paint.Style.FILL; paint.color = Color.rgb(10, 8, 22); c.drawRect(b, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp * 5; paint.color = Cyber.fade(color, a(50)); c.drawRect(b, paint)
        paint.strokeWidth = dp * 1.5f; paint.color = Cyber.fade(color, a(230)); c.drawRect(b, paint)
        paint.style = Paint.Style.FILL; paint.textAlign = Paint.Align.CENTER; paint.typeface = Typeface.DEFAULT_BOLD; paint.textSize = size
        t.forEachIndexed { i, ch -> c.drawText(ch.toString(), x, y + i * size * 1.1f, paint) }
    }
}

// ときどき乱れる部品のもと。見えている間だけ描き直す
abstract class GlitchView(ctx: Context) : View(ctx) {
    protected val dp = ctx.resources.displayMetrics.density
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            val at = SystemClock.uptimeMillis() % 2800
            postDelayed(this, if (at < 200) 210 - at else 2805 - at)
        }
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(tick)
        if (isVisible) post(tick)
    }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
}

// 画面の見出し
class CyberTitle(ctx: Context, private val title: String, private val subtitle: String) : GlitchView(ctx) {
    init { contentDescription = "$title $subtitle".trim() }
    private val big = subtitle.isNotBlank()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (dp * if (big) 116 else 46).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        CyberPanel(dp, Cyber.fade(Theme.PANEL, 235), Theme.YELLOW, dp * 1.5f).apply { setBounds(0, 0, width, height) }.draw(c)
        val x = dp * 18
        p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); p.textSize = 100f
        val size = min(dp * if (big) 46 else 26, (w - x * 2 - if (big) 0f else dp * 90) / p.measureText(title) * 100f)
        val base = if (big) dp * 58 else h / 2 + size * 0.35f
        Cyber.text(c, p, title, x, base, size, Theme.YELLOW, dp * 1.8f)
        if (big) {
            p.typeface = Typeface.MONOSPACE; p.textSize = dp * 14; p.color = Theme.CYAN
            c.drawText(subtitle, x, dp * 82, p)
            Cyber.hazard(c, p, RectF(x, h - dp * 18, w * 0.62f, h - dp * 10), Theme.YELLOW)
            Cyber.barcode(c, p, RectF(w - dp * 92, h - dp * 34, w - dp * 22, h - dp * 12), Theme.RED)
        } else Cyber.barcode(c, p, RectF(w - dp * 80, h * 0.3f, w - dp * 20, h * 0.7f), Theme.RED)
    }
}

// ホームの大きいボタン:番号・光る絵・色ずれする英字・色の帯に日本語
class CyberTile(ctx: Context, private val number: Int, private val title: String, private val label: String,
                private val icon: PopTile.Icon, private val color: Int, private val solid: Boolean = false) : GlitchView(ctx) {
    private val paths = listOf(icon.fill, icon.line, icon.hole, icon.holeLine)
        .map { if (it.isBlank()) null else PathParser.createPathFromPathData(it) }

    init { contentDescription = label; isClickable = true; isFocusable = true }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        setMeasuredDimension(w, min((w * 0.92f).toInt(), (resources.displayMetrics.heightPixels * 0.24f).toInt()))
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    private fun shape(c: Canvas, path: Path?, col: Int, line: Float) {
        if (path == null) return
        p.color = col; p.strokeWidth = line
        p.style = if (line > 0) Paint.Style.STROKE else Paint.Style.FILL
        p.strokeCap = Paint.Cap.SQUARE; p.strokeJoin = Paint.Join.MITER
        c.drawPath(path, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val u = h / 100f
        val back = if (solid) color else if (isPressed) Cyber.fade(color, 70) else Cyber.fade(Theme.PANEL, 240)
        val ink = if (solid) Theme.BG else color
        if (isPressed) c.scale(0.97f, 0.97f, w / 2, h / 2)
        CyberPanel(dp, back, color, dp * 2).apply { setBounds(0, 0, width, height) }.draw(c)
        p.style = Paint.Style.FILL; p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); p.textAlign = Paint.Align.LEFT
        p.color = ink; p.textSize = u * 8
        c.drawText("%02d".format(number), u * 10, u * 13, p)
        c.drawRect(u * 22, u * 9.5f, w * 0.55f, u * 10.3f, p)
        if (number > 2) Cyber.barcode(c, p, RectF(w - u * 30, u * 6, w - u * 7, u * 13), Cyber.fade(ink, 200))
        // 絵(まわりに太く薄い線を重ねて光らせる)
        c.save()
        val s = u * 0.52f
        c.translate(w / 2 - 60 * s, u * 15); c.scale(s, s)
        if (!solid) { shape(c, paths[0], Cyber.fade(color, 50), 9f); shape(c, paths[1], Cyber.fade(color, 50), icon.width + 9f) }
        shape(c, paths[0], ink, 0f); shape(c, paths[1], ink, icon.width)
        val hole = if (solid) color else Theme.PANEL
        shape(c, paths[2], hole, 0f); shape(c, paths[3], hole, icon.width)
        c.restore()
        p.style = Paint.Style.FILL; p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); p.textSize = 100f
        val size = min(u * 24, (w - u * 20) / p.measureText(title) * 100f)
        p.textSize = size
        Cyber.text(c, p, title, (w - p.measureText(title)) / 2, u * 75, size, if (solid) Theme.BG else Theme.WHITE, if (solid) u * 0.5f else u * 0.9f)
        // 日本語の帯
        val b = RectF(u * 9, u * 80, w - u * 9, u * 93)
        p.color = ink; c.drawPath(Cyber.cut(b, u * 4), p)
        p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER; p.textSize = u * 9
        val fit = b.width() * 0.92f / p.measureText(label); if (fit < 1f) p.textSize *= fit
        p.color = if (solid) color else Theme.BG
        c.drawText(label, w / 2, b.centerY() - (p.ascent() + p.descent()) / 2, p)
    }
}
