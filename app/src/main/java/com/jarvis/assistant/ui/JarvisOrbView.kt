package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.jarvis.assistant.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

/** অবস্থা অনুযায়ী অরব/ওয়েভের টার্গেট ভলিউম (০..১)। মিনি-ওয়েভও এটা ব্যবহার করে। */
internal fun orbTargetAmplitude(state: OrbState, t: Float, external: Float): Float {
    return when (state) {
        OrbState.LISTENING -> max(0.12f, external)
        OrbState.SPEAKING -> {
            val s = abs(sin(t * 9.1f)) * 0.5f +
                abs(sin(t * 5.3f + 1f)) * 0.3f +
                abs(sin(t * 13.7f + 2f)) * 0.2f
            val word = 0.65f + 0.35f * sin(t * 1.9f)
            (0.22f + 0.7f * s * word).coerceIn(0f, 1f)
        }
        OrbState.THINKING -> 0.16f + 0.08f * sin(t * 4f)
        OrbState.IDLE -> 0.07f + 0.02f * sin(t * 1.5f)
    }
}

/**
 * Jarvis orb: ঘূর্ণায়মান আলোর গোলক + দুই পাশের চলমান সাইন ওয়েভ।
 * অবস্থা অনুযায়ী (শোনা, ভাবা, কথা বলা) গতি ও উজ্জ্বলতা বদলায়।
 */
class JarvisOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val orbBitmap: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.jarvis_orb)

    private val matrix = Matrix()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFD27A")
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#FFD27A")
    }
    private val wavePath = Path()

    private var state = OrbState.IDLE
    private var externalLevel = 0f
    private var amp = 0.07f
    private var time = 0.0
    private var spin = 0f
    private var lastFrame = 0L

    /** ছোট হেডার orb-এ ওয়েভ লাগে না; বড় ভয়েস orb-এ লাগে */
    var showWaves = true
        private set

    fun setWaves(enabled: Boolean) {
        showWaves = enabled
        requestLayout()
        invalidate()
    }

    private var cx = 0f
    private var cy = 0f
    private var orbSize = 0f
    private var baseR = 100f
    private var glowR = 100f

    fun setState(newState: OrbState) {
        state = newState
        if (newState != OrbState.LISTENING) externalLevel = 0f
    }

    /** SpeechRecognizer.onRmsChanged থেকে আসা ভলিউম */
    fun updateVoiceLevel(rmsDb: Float) {
        externalLevel = ((rmsDb + 2f) / 12f).coerceIn(0.05f, 1.0f)
    }

    fun resetVoiceLevel() {
        externalLevel = 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        cx = w / 2f
        cy = h * 0.5f
        orbSize = if (showWaves) min(w * 0.55f, h * 0.62f) else min(w, h) * 0.92f
        baseR = orbSize * 0.5f
        glowR = orbSize * 0.9f
        glowPaint.shader = RadialGradient(
            cx, cy, glowR,
            intArrayOf(0x66FFB703, 0x33FB8500, 0x00000000),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || orbSize <= 0f) return

        val now = SystemClock.uptimeMillis()
        if (lastFrame == 0L) lastFrame = now
        val dt = min(0.05f, (now - lastFrame) / 1000f)
        lastFrame = now
        time += dt.toDouble()
        val t = time.toFloat()

        externalLevel = max(0f, externalLevel - dt * 0.6f)
        val target = orbTargetAmplitude(state, t, externalLevel)
        amp += (target - amp) * min(1f, dt * 10f)
        spin += dt * (8f + amp * 40f)

        glowPaint.alpha = (110 + 130 * amp).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, glowR, glowPaint)

        if (showWaves) drawWaves(canvas, w, t)
        drawOrb(canvas, t)

        postInvalidateOnAnimation()
    }

    private fun drawOrb(canvas: Canvas, t: Float) {
        val pulse = 1f + amp * 0.10f + 0.015f * sin(t * 1.6f)
        val scale = pulse * orbSize / orbBitmap.width
        matrix.reset()
        matrix.postTranslate(-orbBitmap.width / 2f, -orbBitmap.height / 2f)
        matrix.postRotate(spin)
        matrix.postScale(scale, scale)
        matrix.postTranslate(cx, cy)
        canvas.drawBitmap(orbBitmap, matrix, bitmapPaint)
    }

    private fun drawWaves(canvas: Canvas, w: Float, t: Float) {
        val d = density
        linePaint.strokeWidth = 1.6f * d
        linePaint.alpha = 235
        canvas.drawLine(0f, cy, w, cy, linePaint)

        val off = baseR * 1.55f
        val sigma = baseR * 0.42f
        val hMax = baseR * (0.14f + 0.85f * amp)
        val step = 5f * d
        val layers = 12
        wavePaint.strokeWidth = 1.1f * d

        for (k in 1..layers) {
            val f = k / layers.toFloat()
            val a = hMax * (0.25f + 0.75f * f)
            val widthScale = 0.75f + 0.45f * f
            val freq = 0.035f / d * (1f + 0.06f * k)
            val phase = t * (2.2f + 0.18f * k) + k * 0.5f
            wavePaint.alpha = (40 + 120 * (1f - f) + 60 * amp).toInt().coerceIn(30, 230)

            for (side in 0..1) {
                val sgn = if (side == 0) 1f else -1f
                wavePath.reset()
                var x = 0f
                var first = true
                while (x <= w) {
                    val dist = abs(x - cx)
                    val u = (dist - off) / (sigma * widthScale)
                    val env = exp(-u * u)
                    val y = cy + sgn * a * env * cos((dist - off) * freq - phase)
                    if (first) {
                        wavePath.moveTo(x, y)
                        first = false
                    } else {
                        wavePath.lineTo(x, y)
                    }
                    x += step
                }
                canvas.drawPath(wavePath, wavePaint)
            }
        }
    }
}
