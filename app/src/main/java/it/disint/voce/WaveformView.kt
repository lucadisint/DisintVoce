package it.disint.voce

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Visualizzatore d'onda audio nativo a 60fps per il tema Studio Waveform.
 * - IDLE: barre basse e calme
 * - ACTIVE: onda animata fluida in tempo reale
 * - RESULT: silhouette audio nitida ferma
 */
class WaveformView(context: Context) : View(context) {
    enum class State { IDLE, ACTIVE, RESULT }

    private val barProfile = floatArrayOf(
        0.28f, 0.58f, 0.92f, 0.48f, 0.80f, 1.00f, 0.55f, 0.36f,
        0.86f, 0.72f, 0.42f, 0.94f, 0.66f, 0.34f, 0.78f, 0.52f,
        0.88f, 0.44f, 0.64f, 0.32f, 0.54f, 0.30f
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    private var state: State = State.IDLE
    private var accentColor: Int = Color.parseColor("#38BDF8")
    private var phase: Float = 0f

    private val animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 1200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setMode(newState: State, isOnlineTurbo: Boolean) {
        accentColor = if (isOnlineTurbo) Color.parseColor("#38BDF8") else Color.parseColor("#34D399")
        state = newState
        if (state == State.ACTIVE) {
            if (!animator.isStarted) animator.start()
        } else {
            if (animator.isStarted) animator.cancel()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val count = barProfile.size
        val slotW = w / count
        val barW = (slotW * 0.54f).coerceAtLeast(3f)
        val radius = barW / 2f
        val cy = h / 2f

        for (i in 0 until count) {
            val base = barProfile[i]
            val frac = when (state) {
                State.IDLE -> 0.18f + base * 0.14f
                State.RESULT -> 0.20f + base * 0.74f
                State.ACTIVE -> {
                    val wave = (sin(phase + i * 0.48) + 1.0).toFloat() * 0.5f
                    (0.22f + base * 0.45f + wave * 0.33f).coerceIn(0.18f, 1.0f)
                }
            }
            val barH = (h * frac).coerceAtLeast(barW)
            val cx = slotW * i + slotW / 2f
            paint.color = accentColor
            paint.alpha = when (state) {
                State.IDLE -> 115
                State.RESULT -> 225
                State.ACTIVE -> (165 + (frac * 90f).toInt()).coerceAtMost(255)
            }
            rect.set(cx - barW / 2f, cy - barH / 2f, cx + barW / 2f, cy + barH / 2f)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
