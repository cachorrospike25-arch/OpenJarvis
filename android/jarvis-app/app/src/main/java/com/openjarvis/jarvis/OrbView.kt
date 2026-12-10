package com.openjarvis.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The animated Jarvis orb: its color and motion show what Jarvis is doing. */
class OrbView(context: Context) : View(context) {

    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    var state = State.IDLE
        set(value) {
            field = value
            invalidate()
        }

    private var level = 0f
    private var target = 0f
    private val born = System.nanoTime()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val box = RectF()

    /** Microphone loudness from the recognizer (about -2 to 10 dB). */
    fun setLevel(rmsDb: Float) {
        target = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    private fun colorFor(s: State) = when (s) {
        State.IDLE -> Color.rgb(34, 211, 238)
        State.LISTENING -> Color.rgb(56, 189, 248)
        State.THINKING -> Color.rgb(167, 139, 250)
        State.SPEAKING -> Color.rgb(45, 212, 191)
    }

    private fun alpha(color: Int, a: Int) = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        val t = (System.nanoTime() - born) / 1e9f
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * 0.24f
        if (r <= 0f) return
        level += (target - level) * 0.25f
        val color = colorFor(state)
        val pulse = when (state) {
            State.IDLE -> 0.03f * sin(t * 1.6f)
            State.LISTENING -> 0.05f + 0.28f * level
            State.THINKING -> 0.04f * sin(t * 7f)
            State.SPEAKING -> 0.07f * abs(sin(t * 7.5f)) + 0.03f * sin(t * 13f)
        }
        val radius = r * (1f + pulse)

        glow.shader = RadialGradient(cx, cy, r * 2.3f, intArrayOf(alpha(color, 110), alpha(color, 0)), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r * 2.3f, glow)

        core.shader = RadialGradient(
            cx - radius * 0.3f, cy - radius * 0.35f, radius * 1.5f,
            intArrayOf(Color.WHITE, color, Color.rgb(8, 30, 60)),
            floatArrayOf(0f, 0.4f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, core)

        val speed = when (state) {
            State.THINKING -> 260f
            State.LISTENING -> 90f
            else -> 35f
        }
        for (i in 0..2) {
            val rr = r * (1.38f + 0.2f * i)
            box.set(cx - rr, cy - rr, cx + rr, cy + rr)
            ring.color = alpha(color, 220 - 55 * i)
            ring.strokeWidth = r * (0.05f - 0.012f * i)
            val dir = if (i % 2 == 0) 1f else -1f
            val sweep = 95f + 35f * i
            val start = t * speed * dir * (1f + 0.3f * i) + i * 70f
            canvas.drawArc(box, start, sweep, false, ring)
            canvas.drawArc(box, start + 180f, sweep * 0.6f, false, ring)
        }

        val ticks = 72
        val outer = r * 2.05f
        tick.strokeWidth = r * 0.018f
        for (i in 0 until ticks) {
            val angle = (i * 360f / ticks + t * 6f) * (Math.PI.toFloat() / 180f)
            val lit = state == State.LISTENING && i % 2 == 0 && (i / 2) < (level * ticks / 2).toInt()
            tick.color = alpha(color, if (lit) 230 else 70)
            val inner = outer - r * (if (i % 6 == 0) 0.14f else 0.07f)
            canvas.drawLine(
                cx + cos(angle) * inner, cy + sin(angle) * inner,
                cx + cos(angle) * outer, cy + sin(angle) * outer,
                tick,
            )
        }
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) invalidate()
    }
}
