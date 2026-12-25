package com.example.livetranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View

// broken:割れてずれ落ちた姿で描く(選ばれていないほうの切替ボタン)
// ペルソナ4風のボタン:横広で斜めの自作英字。字形は PopType
class PopWord(ctx: Context, private val word: String, private val on: Boolean, private val broken: Boolean = false,
              private val tall: Int = 56, private val color: Int = Color.WHITE) : View(ctx) {

    private val dp = ctx.resources.displayMetrics.density
    private val card = when {
        broken -> PopCard(dp, DEAD, DEAD_EDGE, 1)
        on -> PopCard(dp, Pop.YELLOW, Pop.INK, 0)
        else -> PopCard(dp, Pop.INK, Color.WHITE, 1)
    }
    private val born = SystemClock.uptimeMillis()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init { contentDescription = word; isSelected = on; isClickable = true }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(
            if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthSpec)
            else (PopType.width(word) * dp * minOf(1.6f, (tall - 16) / 20f) + dp * 28).toInt(),   // 文字に合う幅
            (dp * tall).toInt())

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    override fun onDraw(c: Canvas) {
        if (!broken) { face(c, height); return }
        // 破片ごとに切り抜いて、ずらして描く。出た直後に割れて落ちる
        val t = ((SystemClock.uptimeMillis() - born) / 380f).coerceAtMost(1f).let { it * it }
        val w = width.toFloat(); val h = height - dp * 8
        for (s in SHARDS) {
            val p = Path()
            for (i in s.shape.indices step 2)
                if (i == 0) p.moveTo(s.shape[0] * w, s.shape[1] * h) else p.lineTo(s.shape[i] * w, s.shape[i + 1] * h)
            p.close()
            c.save()
            c.translate(s.dx * dp * t, s.dy * dp * t)
            c.rotate(s.turn * t, s.shape[0] * w, h / 2)
            c.clipPath(p)
            face(c, h.toInt())
            // 割れ口と、ひび
            c.clipRect(dp, dp * 2, w - dp * 5, h - dp * 5)
            fill.style = Paint.Style.STROKE; fill.strokeWidth = dp * 1.6f; fill.color = DEAD_EDGE
            c.drawPath(p, fill)
            fill.strokeWidth = dp
            for (k in CRACKS) c.drawLine(k[0] * w, k[1] * h, k[2] * w, k[3] * h, fill)
            fill.style = Paint.Style.FILL
            c.restore()
        }
        // 下に散った欠けら
        for (b in BITS) {
            val x = b[0] * w; val y = h * 0.75f + (height - dp * 3 - h * 0.75f) * t; val r = b[1] * dp
            fill.color = if (b[2] > 0) DEAD else DEAD_EDGE
            c.drawPath(Talk.path(x - r, y, x + r * 0.4f, y - r * 1.1f, x + r, y + r * 0.6f), fill)
        }
        if (t < 1f) postInvalidateOnAnimation()
    }

    // 札と文字
    private fun face(c: Canvas, height: Int) {
        card.setBounds(0, 0, width, height)
        card.draw(c)
        val ink = if (broken) DEAD_INK else if (on) Pop.INK else color
        val u = minOf(dp * 1.6f, (height - dp * 16) / 20f) * if (isPressed) 0.93f else 1f
        val head = if (broken) DEAD_INK else if (on) Pop.YELLOW else color.takeIf { it != Color.WHITE } ?: Pop.YELLOW
        PopType.draw(c, word, (width - dp * 3) / 2, (height - dp * 3) / 2, width - dp * 26, u, ink, head,
            if (broken) DEAD_INK else Color.WHITE)
    }

    // 破片:形(札に対する割合。外へはみ出させて縁も含める)と、ずれ・傾き
    private class Shard(val dx: Float, val dy: Float, val turn: Float, vararg val shape: Float)

    private companion object {
        val DEAD = Color.rgb(66, 62, 54)
        val DEAD_EDGE = Color.rgb(168, 162, 146)
        val DEAD_INK = Color.rgb(148, 142, 126)
        val SHARDS = listOf(
            Shard(-1f, 2f, -1.6f, 0.33f, -0.1f, 0.29f, 0.34f, 0.35f, 0.56f, 0.28f, 1.1f, -0.1f, 1.1f, -0.1f, -0.1f),
            Shard(0f, 6f, 0.8f, 0.33f, -0.1f, 0.67f, -0.1f, 0.72f, 0.4f, 0.65f, 0.62f, 0.69f, 1.1f, 0.28f, 1.1f, 0.35f, 0.56f, 0.29f, 0.34f),
            Shard(2f, 0f, -1.4f, 0.67f, -0.1f, 1.1f, -0.1f, 1.1f, 0.3f, 0.86f, 0.52f, 0.72f, 0.4f),
            Shard(3f, 6f, 2.6f, 0.72f, 0.4f, 0.86f, 0.52f, 1.1f, 0.3f, 1.1f, 1.1f, 0.69f, 1.1f, 0.65f, 0.62f),
        )
        val CRACKS = arrayOf(floatArrayOf(0.35f, 0.56f, 0.43f, 0.3f), floatArrayOf(0.43f, 0.3f, 0.47f, 0.02f),
            floatArrayOf(0.35f, 0.56f, 0.47f, 0.8f), floatArrayOf(0.47f, 0.8f, 0.5f, 1f), floatArrayOf(0.29f, 0.34f, 0.16f, 0.2f),
            floatArrayOf(0.16f, 0.2f, 0.1f, 0f), floatArrayOf(0.86f, 0.52f, 0.9f, 1f), floatArrayOf(0.65f, 0.62f, 0.56f, 0.42f))
        val BITS = arrayOf(floatArrayOf(0.255f, 4.5f, 1f), floatArrayOf(0.31f, 3f, 0f), floatArrayOf(0.64f, 3.5f, 0f), floatArrayOf(0.7f, 5f, 1f), floatArrayOf(0.95f, 3f, 0f))
    }
}
