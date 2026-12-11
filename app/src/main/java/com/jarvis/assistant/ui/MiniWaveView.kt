package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** স্ট্যাটাস টেক্সটের নিচের ছোট সোনালি ওয়েভ */
class MiniWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#FFD27A")
    }
    private val path = Path()

    private var state = OrbState.IDLE
    private var externalLevel = 0f
    private var amp = 0.07f
    private var time = 0.0
    private var lastFrame = 0L

    fun setState(newState: OrbState) {
        state = newState
        if (newState != OrbState.LISTENING) externalLevel = 0f
    }

    fun updateVoiceLevel(rmsDb: Float) {
        externalLevel = ((rmsDb + 2f) / 12f).coerceIn(0.05f, 1.0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0) return
        linePaint.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(Color.TRANSPARENT, Color.parseColor("#CCFFD27A"), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        if (lastFrame == 0L) lastFrame = now
        val dt = min(0.05f, (now - lastFrame) / 1000f)
        lastFrame = now
        time += dt.toDouble()
        val t = time.toFloat()

        externalLevel = max(0f, externalLevel - dt * 0.6f)
        val target = orbTargetAmplitude(state, t, externalLevel)
        amp += (target - amp) * min(1f, dt * 10f)

        val cx = w / 2f
        val cy = h / 2f
        linePaint.strokeWidth = 1.2f * density
        canvas.drawLine(0f, cy, w, cy, linePaint)

        val sigma = w * 0.12f
        val aMax = h * 0.46f * (0.18f + 0.82f * amp)
        val step = 3f * density
        wavePaint.strokeWidth = 1.4f * density

        for (k in 1..3) {
            val f = k / 3f
            wavePaint.alpha = (90 + 150 * f).toInt().coerceIn(0, 255)
            path.reset()
            var x = 0f
            var first = true
            while (x <= w) {
                val u = (x - cx) / (sigma * (0.7f + 0.3f * f))
                val env = exp(-u * u)
                val y = cy + aMax * f * env * sin((x - cx) * 0.09f / density - t * (6f + k * 1.7f))
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                x += step
            }
            canvas.drawPath(path, wavePaint)
        }

        postInvalidateOnAnimation()
    }
}
