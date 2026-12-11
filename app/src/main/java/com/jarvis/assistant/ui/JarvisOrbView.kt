package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.jarvis.assistant.R
import kotlin.math.abs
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
 * আপনার স্ক্রিনশট থেকে কাটা orb + ওয়েভ দৃশ্য।
 * কথা বলার সময় হালকাভাবে বড়ো-ছোটো হয়।
 */
class JarvisOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val sceneBitmap: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.jarvis_scene)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()

    private var state = OrbState.IDLE
    private var externalLevel = 0f
    private var amp = 0.07f
    private var time = 0.0
    private var lastFrame = 0L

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

        val pulse = 1f + amp * 0.04f
        val bw = sceneBitmap.width.toFloat()
        val bh = sceneBitmap.height.toFloat()
        val s = min(w / bw, h / bh) * pulse
        matrix.reset()
        matrix.postTranslate(-bw / 2f, -bh / 2f)
        matrix.postScale(s, s)
        matrix.postTranslate(w / 2f, h / 2f)
        canvas.drawBitmap(sceneBitmap, matrix, paint)

        postInvalidateOnAnimation()
    }
}
