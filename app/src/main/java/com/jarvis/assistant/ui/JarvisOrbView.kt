package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

private const val TWO_PI = (2.0 * PI).toFloat()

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
 * কোড দিয়ে আঁকা জীবন্ত Jarvis orb। কোনো ছবি ঘোরানো হয় না।
 * রিং, রিংয়ের খণ্ড, চিপ, কণা, স্ফুলিঙ্গ, উপগ্রহ আর কেন্দ্র প্রত্যেকে নিজের গতিতে চলে।
 * কণ্ঠের জোর (amp) বাড়লে সব কিছু জোরে ও বড় হয়।
 */
class JarvisOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private class Ring(val frac: Float, val speed: Float, val phase: Float, val arcs: List<FloatArray>)
    private class Particle(var angle: Float, val dist: Float, val speed: Float, val phase: Float, val size: Float, val bright: Float)
    private class Spark(var angle: Float, var dist: Float, var life: Float)
    private class Block(val angle: Float, val w: Float, val h: Float, val phase: Float, val speed: Float)
    private class Satellite(val tilt: Float, val rx: Float, val ry: Float, val speed: Float, val phase: Float)

    private val density = resources.displayMetrics.density
    private val rng = Random(7)

    private val rings: List<Ring>
    private val particles: List<Particle>
    private val blocks: List<Block>
    private val satellites: List<Satellite>
    private val sparks = ArrayList<Spark>()

    private val arcRect = RectF()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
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
    private var time = 0f
    private var spin = 0f
    private var lastFrame = 0L

    /** ছোট orb-এ ওয়েভ লাগে না; বড় ভয়েস orb-এ লাগে */
    var showWaves = true
        private set

    private var cx = 0f
    private var cy = 0f
    private var radius = 100f

    init {
        rings = (0 until 6).map { i ->
            val arcs = ArrayList<FloatArray>()
            var a = rng.nextFloat() * 0.5f
            while (a < TWO_PI) {
                val sweep = 0.25f + rng.nextFloat() * 0.9f
                arcs.add(floatArrayOf(a, sweep))
                a += sweep + 0.08f + rng.nextFloat() * 0.35f
            }
            Ring(
                frac = 0.5f + i * 0.085f,
                speed = (if (i % 2 == 0) 0.35f else -0.22f) * (1f + i * 0.12f),
                phase = rng.nextFloat() * TWO_PI,
                arcs = arcs
            )
        }
        particles = (0 until 140).map {
            Particle(
                angle = rng.nextFloat() * TWO_PI,
                dist = 0.45f + rng.nextFloat() * 0.5f,
                speed = (0.15f + rng.nextFloat() * 0.6f) * (if (rng.nextBoolean()) 1f else -1f),
                phase = rng.nextFloat() * TWO_PI,
                size = 0.8f + rng.nextFloat() * 1.4f,
                bright = 0.3f + rng.nextFloat() * 0.7f
            )
        }
        blocks = (0 until 90).map { i ->
            Block(
                angle = i * TWO_PI / 90f + rng.nextFloat() * 0.05f,
                w = 3f + rng.nextFloat() * 4f,
                h = 2f + rng.nextFloat() * 2f,
                phase = rng.nextFloat() * TWO_PI,
                speed = 0.5f + rng.nextFloat() * 1.5f
            )
        }
        satellites = (0 until 3).map {
            Satellite(
                tilt = rng.nextFloat() * PI.toFloat(),
                rx = 0.92f,
                ry = 0.35f + rng.nextFloat() * 0.2f,
                speed = 0.6f + rng.nextFloat() * 0.5f,
                phase = rng.nextFloat() * TWO_PI
            )
        }
    }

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

    fun setWaves(enabled: Boolean) {
        showWaves = enabled
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        cx = w / 2f
        cy = h * 0.5f
        val orbSize = if (showWaves) min(w * 0.55f, h * 0.62f) else min(w, h) * 0.92f
        radius = orbSize / 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || radius <= 0f) return

        val now = SystemClock.uptimeMillis()
        if (lastFrame == 0L) lastFrame = now
        val dt = min(0.05f, (now - lastFrame) / 1000f)
        lastFrame = now
        time += dt
        if (time > 10000f) time = 0f
        val t = time

        externalLevel = max(0f, externalLevel - dt * 0.6f)
        val target = orbTargetAmplitude(state, t, externalLevel)
        amp += (target - amp) * min(1f, dt * 10f)
        spin += dt * (0.25f + amp * 0.9f)

        if (showWaves) drawWaves(canvas, w, t)
        drawGlow(canvas)
        drawRings(canvas, t)
        drawBlocks(canvas, t)
        drawParticles(canvas, t, dt)
        drawSparks(canvas, dt)
        drawSatellites(canvas, t)
        drawCore(canvas, t)

        postInvalidateOnAnimation()
    }

    private fun alphaOf(v: Float): Int = (v.coerceIn(0f, 1f) * 255f).toInt()

    private fun tint(a: Float, r: Int, g: Int, b: Int): Int = Color.argb(alphaOf(a), r, g, b)

    private fun drawGlow(canvas: Canvas) {
        val steps = 5
        for (i in 0 until steps) {
            val f = i / steps.toFloat()
            val r = radius * (1.35f - f * 0.45f)
            fillPaint.color = tint((0.10f + 0.12f * amp) * (1f - f * 0.6f), 0xFF, 0xB7, 0x03)
            canvas.drawCircle(cx, cy, r, fillPaint)
        }
    }

    private fun drawRings(canvas: Canvas, t: Float) {
        for ((idx, ring) in rings.withIndex()) {
            val breathe = 1f + 0.025f * sin(t * (0.8f + idx * 0.2f) + ring.phase) * (0.4f + amp)
            val r = radius * ring.frac * breathe
            val rot = spin * ring.speed + ring.phase
            val pulse = 0.5f + 0.5f * sin(t * (1.2f + idx * 0.37f) + ring.phase)
            ringPaint.strokeWidth = (1.0f + 1.4f * amp) * density * (1f - idx * 0.08f)
            ringPaint.color = tint(0.35f + 0.5f * pulse + 0.25f * amp, 0xFF, 0xD2, 0x7A)
            arcRect.set(cx - r, cy - r, cx + r, cy + r)
            for (arc in ring.arcs) {
                val startDeg = Math.toDegrees((rot + arc[0]).toDouble()).toFloat()
                val sweepDeg = Math.toDegrees(arc[1].toDouble()).toFloat()
                canvas.drawArc(arcRect, startDeg, sweepDeg, false, ringPaint)
            }
        }
    }

    private fun drawBlocks(canvas: Canvas, t: Float) {
        for (b in blocks) {
            val a = b.angle + spin * 0.5f
            val x = cx + cos(a) * radius * 0.96f
            val y = cy + sin(a) * radius * 0.96f
            val flick = 0.5f + 0.5f * sin(t * b.speed + b.phase)
            fillPaint.color = tint((0.15f + 0.5f * flick) * (0.6f + 0.8f * amp), 0xFF, 0xE0, 0x9A)
            val hw = b.w * density / 2f
            val hh = b.h * density / 2f
            canvas.save()
            canvas.rotate(Math.toDegrees(a.toDouble()).toFloat() + 90f, x, y)
            canvas.drawRect(x - hw, y - hh, x + hw, y + hh, fillPaint)
            canvas.restore()
        }
    }

    private fun drawParticles(canvas: Canvas, t: Float, dt: Float) {
        for (p in particles) {
            p.angle += p.speed * dt * (1f + amp * 2f)
            val dist = radius * p.dist *
                (1f + 0.04f * sin(t * 1.3f + p.phase) + amp * 0.12f * sin(t * 6f + p.phase))
            val x = cx + cos(p.angle) * dist
            val y = cy + sin(p.angle) * dist
            val a = (0.35f + 0.65f * p.bright * (0.5f + 0.5f * sin(t * 2f + p.phase))) * (0.7f + 0.3f * amp)
            fillPaint.color = tint(a, 0xFF, 0xE7, 0xA0)
            canvas.drawCircle(x, y, p.size * density * (0.8f + 0.5f * amp), fillPaint)
        }
    }

    private fun drawSparks(canvas: Canvas, dt: Float) {
        if (amp > 0.35f && sparks.size < 40 && rng.nextFloat() < dt * amp * 14f) {
            sparks.add(Spark(rng.nextFloat() * TWO_PI, 0.9f, 1f))
        }
        val it = sparks.iterator()
        while (it.hasNext()) {
            val s = it.next()
            s.dist += dt * 0.5f * (0.4f + amp)
            s.life -= dt * 1.1f
            if (s.life <= 0f) {
                it.remove()
                continue
            }
            val x = cx + cos(s.angle) * radius * s.dist
            val y = cy + sin(s.angle) * radius * s.dist
            fillPaint.color = tint(s.life, 0xFF, 0xF3, 0xC4)
            canvas.drawCircle(x, y, (2f * s.life + 0.5f) * density, fillPaint)
        }
    }

    private fun drawSatellites(canvas: Canvas, t: Float) {
        val cosT: (Float) -> Float = { cos(it) }
        for (s in satellites) {
            val ct = cos(s.tilt)
            val st = sin(s.tilt)
            for (k in 4 downTo 0) {
                val th = t * s.speed + s.phase - k * 0.08f * s.speed
                val ex = cos(th) * s.rx
                val ey = sin(th) * s.ry
                val px = cx + (ex * ct - ey * st) * radius
                val py = cy + (ex * st + ey * ct) * radius
                val a = (1f - k / 5f) * (0.6f + 0.4f * amp)
                fillPaint.color = tint(a, 0xFF, 0xF6, 0xDC)
                canvas.drawCircle(px, py, (3f - k * 0.45f) * density, fillPaint)
            }
        }
    }

    private fun drawCore(canvas: Canvas, t: Float) {
        val pulse = 1f + 0.12f * sin(t * 2.2f) + amp * 0.35f
        fillPaint.color = tint(0.35f + 0.2f * amp, 0xFF, 0xB7, 0x03)
        canvas.drawCircle(cx, cy, radius * 0.55f * pulse, fillPaint)
        fillPaint.color = tint(0.55f + 0.2f * amp, 0xFF, 0xC8, 0x5A)
        canvas.drawCircle(cx, cy, radius * 0.38f * pulse, fillPaint)
        fillPaint.color = tint(0.8f, 0xFF, 0xE9, 0xB0)
        canvas.drawCircle(cx, cy, radius * 0.24f * pulse, fillPaint)
        fillPaint.color = tint(0.95f, 0xFF, 0xFF, 0xFF)
        canvas.drawCircle(cx, cy, radius * 0.12f * pulse, fillPaint)

        linePaint.strokeWidth = 1.5f * density
        linePaint.color = tint(0.6f + 0.3f * amp, 0xFF, 0xF6, 0xDC)
        val len = radius * (0.35f + 0.35f * amp)
        for (k in 0 until 3) {
            val a = spin * 1.4f + k * PI.toFloat() / 3f
            canvas.drawLine(cx - cos(a) * len, cy - sin(a) * len, cx + cos(a) * len, cy + sin(a) * len, linePaint)
        }
    }

    private fun drawWaves(canvas: Canvas, w: Float, t: Float) {
        val d = density
        val off = radius * 1.55f
        val sigma = radius * 0.42f
        val hMax = radius * (0.14f + 0.85f * amp)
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
