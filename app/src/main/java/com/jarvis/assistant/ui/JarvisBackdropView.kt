package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.min
import kotlin.math.sin

/**
 * Gemini-র মতো চলমান রঙের ব্যাকগ্রাউন্ড।
 * রঙের আলোর ছোপগুলো ধীরে ভাসে; Jarvis কথা বললে বা আপনি বললে উজ্জ্বল ও দ্রুত হয়।
 */
class JarvisBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private class Blob(
        val rgb: Int,
        val bx: Float, val ax: Float, val fx: Float, val px: Float,
        val by: Float, val ay: Float, val fy: Float, val py: Float,
        val radiusFrac: Float
    ) {
        var shader: RadialGradient? = null
        var radius = 0f
    }

    private val blobs = listOf(
        Blob(0xC2409B, 0.10f, 0.20f, 0.31f, 0.0f, 0.10f, 0.08f, 0.43f, 1.0f, 0.80f),
        Blob(0xF2A03A, 0.92f, 0.16f, 0.27f, 2.0f, 0.12f, 0.09f, 0.37f, 0.5f, 0.85f),
        Blob(0x3B64D6, 0.12f, 0.22f, 0.23f, 4.0f, 0.38f, 0.10f, 0.33f, 2.5f, 0.75f),
        Blob(0x6B2FA8, 0.50f, 0.28f, 0.19f, 1.0f, 0.26f, 0.12f, 0.29f, 3.5f, 0.85f),
        Blob(0x8A1F4F, 0.62f, 0.22f, 0.35f, 5.0f, 0.44f, 0.08f, 0.41f, 0.2f, 0.65f)
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fadePaint = Paint()
    private var time = 0.0
    private var lastFrame = 0L

    // অবস্থা অনুযায়ী শক্তি (০..১) এবং কণ্ঠের জোর
    private var energy = 0.6f
    private var targetEnergy = 0.6f
    private var voice = 0f

    fun setState(state: com.jarvis.assistant.ui.OrbState) {
        targetEnergy = when (state) {
            com.jarvis.assistant.ui.OrbState.IDLE -> 0.6f
            com.jarvis.assistant.ui.OrbState.LISTENING -> 0.9f
            com.jarvis.assistant.ui.OrbState.THINKING -> 0.75f
            com.jarvis.assistant.ui.OrbState.SPEAKING -> 1.0f
        }
    }

    fun updateVoiceLevel(rmsDb: Float) {
        voice = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    private fun argb(alpha: Int, rgb: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (rgb and 0x00FFFFFF)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        for (b in blobs) {
            b.radius = wf * b.radiusFrac
            b.shader = RadialGradient(
                0f, 0f, b.radius,
                intArrayOf(argb(235, b.rgb), argb(130, b.rgb), argb(40, b.rgb), argb(0, b.rgb)),
                floatArrayOf(0f, 0.35f, 0.7f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        fadePaint.shader = LinearGradient(
            0f, hf * 0.42f, 0f, hf * 0.78f,
            intArrayOf(Color.TRANSPARENT, Color.BLACK),
            null,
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

        energy += (targetEnergy - energy) * min(1f, dt * 2f)
        voice = kotlin.math.max(0f, voice - dt * 1.5f)
        val speed = 0.6f + 0.8f * energy

        canvas.drawColor(Color.BLACK)
        for (b in blobs) {
            val shader = b.shader ?: continue
            val bx = w * (b.bx + b.ax * sin(t * b.fx * speed + b.px))
            val by = h * (b.by + b.ay * sin(t * b.fy * speed + b.py))
            val scale = 1f + 0.06f * sin(t * 0.7f + b.px) + voice * 0.18f * energy
            canvas.save()
            canvas.translate(bx, by)
            canvas.scale(scale, scale)
            paint.shader = shader
            paint.alpha = (255 * (0.55f + 0.45f * energy)).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, b.radius, paint)
            canvas.restore()
        }
        canvas.drawRect(0f, 0f, w, h, fadePaint)

        postInvalidateOnAnimation()
    }
}
