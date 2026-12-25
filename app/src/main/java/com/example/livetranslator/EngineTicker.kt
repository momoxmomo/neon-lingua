package com.example.livetranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

// 字幕の一番下で、今使っている音声認識や翻訳を、ニュースのように右から左へ流す帯
// parts:流す項目(見出し, 内容)。画面の右端に入るときに聞くので、切り替わりがそのまま流れてくる
class EngineTicker(ctx: Context, private val parts: () -> List<Pair<String, String>>) : View(ctx) {

    private class Item(val index: Int, val label: String, val value: String, var x: Float, val width: Float)

    private val dp = ctx.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp * 14; typeface = Typeface.DEFAULT_BOLD }
    private val items = ArrayDeque<Item>()
    private var next = 0
    private var last = 0L
    private var moving = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (dp * 30).toInt())

    // 見えていない間(最小化中など)は止める
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        moving = isVisible
        last = 0L
        if (isVisible) invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val now = SystemClock.uptimeMillis()
        val step = if (last == 0L) 0f else dp * 60 * (now - last).coerceAtMost(100) / 1000f   // 1秒に60dp
        last = now
        items.forEach { it.x -= step }
        while (items.isNotEmpty() && items.first().run { x + width } < 0) items.removeFirst()
        // 右端が空いたら、次の項目を今の内容で足す
        while (items.isEmpty() || items.last().run { x + width } < w) {
            val list = parts()
            if (list.isEmpty()) break
            val (label, value) = list[next % list.size]
            val x = items.lastOrNull()?.run { x + width } ?: w
            items.add(Item(next % list.size, label, value, x, text.measureText(label) + text.measureText(value) + dp * 62))
            next = (next + 1) % list.size
        }

        val pop = Theme.pop
        fill.color = if (pop) Pop.INK else Theme.PANEL
        c.drawRect(0f, 0f, w, h, fill)
        val base = h / 2 - (text.ascent() + text.descent()) / 2
        items.forEach {
            val color = if (pop) Pop.ROW_COLORS[it.index % Pop.ROW_COLORS.size] else Theme.accent
            val lw = text.measureText(it.label)
            tag(c, it.x + dp * 8, dp * 5, lw + dp * 18, h - dp * 10, color)
            text.color = if (pop) Pop.INK else Theme.BG
            c.drawText(it.label, it.x + dp * 17, base, text)
            text.color = Color.WHITE
            c.drawText(it.value, it.x + dp * 34 + lw, base, text)
        }
        fill.color = if (pop) Pop.YELLOW else Theme.accent
        if (Theme.fx) Cyber.hazard(c, fill, android.graphics.RectF(0f, 0f, w, dp * 3), Theme.accent) else c.drawRect(0f, 0f, w, dp * 2, fill)
        if (moving) postInvalidateOnAnimation()
    }

    // 見出しの、斜めの札
    private fun tag(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        val s = if (Theme.pop) dp * 5 else 0f
        fill.color = color
        if (Theme.fx) { c.drawPath(Cyber.cut(android.graphics.RectF(x, y, x + w, y + h), dp * 5), fill); return }
        c.drawPath(Path().apply { moveTo(x + s, y); lineTo(x + w, y); lineTo(x + w - s, y + h); lineTo(x, y + h); close() }, fill)
    }
}
