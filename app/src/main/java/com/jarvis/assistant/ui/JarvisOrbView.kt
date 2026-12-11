package com.jarvis.assistant.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

private const val TWO_PI = (2.0 * PI).toFloat()

/** বৃত্তের নমুনা-বিন্দু সংখ্যা (সব রিং ও গোলকের রেখা এই টেবিল থেকে আসে) */
private const val N = 48

/** অবস্থা অনুযায়ী অরব/ওয়েভের টার্গেট ভলিউম (০..১)। মিনি-ওয়েভ ও ব্যাকড্রপও এটা ব্যবহার করে। */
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
 * Avengers: Age of Ultron স্টাইলের সোনালি (#FFB800) হলোগ্রাফিক ৩D গোলক।
 *
 * - ৩D তারের (wireframe) গোলক + একাধিক ঘূর্ণায়মান সার্কিট রিং
 * - ভাসমান মাইক্রো-কণা, উজ্জ্বল কোর, কোরের ভেতরে ছোট জাইরো রিং
 * - দুই পাশে স্ক্রিনের কিনারা পর্যন্ত অডিও ওয়েভফর্ম
 * - ৪ অবস্থা: IDLE (ধীর ঘূর্ণন + শ্বাস), LISTENING (রিং প্রসারণ + ওয়েভ স্পাইক),
 *   THINKING (দ্রুত কোর ঘূর্ণন + রিং বরাবর আলোর স্পন্দন), SPEAKING (কথার তালে কোর ও রিং স্পন্দন)
 *
 * পারফরম্যান্স: onDraw-এ কোনো অবজেক্ট তৈরি হয় না; সব জ্যামিতি আগে থেকে বরাদ্দ করা অ্যারেতে,
 * আর রেখাগুলো ব্যাচ করে মাত্র কয়েকটি drawLines/drawPoints কলে আঁকা হয়।
 */
class JarvisOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private class Ring(
        val rad: Float,
        val tiltX: Float,
        val tiltZ: Float,
        val spin: Float,
        val phase: Float,
        val arcs: IntArray,
        val ticks: Boolean,
        val nodes: Int
    )

    private val density = resources.displayMetrics.density
    private val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    private val rng = Random(11)

    // ---------- জ্যামিতির টেবিল ----------
    private val cosT = FloatArray(N + 1)
    private val sinT = FloatArray(N + 1)

    /** গোলকের ৯টি রেখা (৫ অক্ষাংশ + ৪ দ্রাঘিমা) × (N+1) বিন্দু × xyz */
    private val sph = FloatArray(9 * (N + 1) * 3)

    private val rings: Array<Ring>

    // কণা: (কোণ, উচ্চতা-কোণ, ব্যাসার্ধ, গতি, ঝিকমিক-ফেজ)
    private val pCount = if (lowRam) 36 else 64
    private val pTheta = FloatArray(pCount)
    private val pPhi = FloatArray(pCount)
    private val pRad = FloatArray(pCount)
    private val pSpd = FloatArray(pCount)
    private val pPh = FloatArray(pCount)

    // ---------- ব্যাচ বাফার ----------
    private val front = FloatArray(4400)
    private val back = FloatArray(4400)
    private val pulseBuf = FloatArray(512)
    private val nodeBuf = FloatArray(128)
    private val nearBuf = FloatArray(pCount * 2)
    private val midBuf = FloatArray(pCount * 2)
    private val farBuf = FloatArray(pCount * 2)
    private val heads = FloatArray(32)
    private var fc = 0
    private var bc = 0
    private var pc = 0
    private var nc = 0
    private var nearC = 0
    private var midC = 0
    private var farC = 0
    private var headC = 0

    // ম্যাট্রিক্স স্ক্র্যাচ
    private val mA = FloatArray(9)
    private val mB = FloatArray(9)
    private val mC = FloatArray(9)
    private val mD = FloatArray(9)
    private val mE = FloatArray(9)
    private val mF = FloatArray(9)
    private val mSph = FloatArray(9)
    private val mRing = FloatArray(9)

    // ---------- Paint ----------
    private val gold = Color.parseColor("#FFB800")
    private val goldLight = Color.parseColor("#FFD76A")
    private val hot = Color.parseColor("#FFF4CC")

    private val backPaint = linePaint(gold)
    private val frontPaint = linePaint(goldLight)
    private val glowPaint = linePaint(gold)
    private val pulsePaint = linePaint(hot)
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = goldLight
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wavePath = Path()
    private val waveMatrix = Matrix()

    private fun linePaint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = c
    }

    // ইউনিট-ব্যাসার্ধ (১০০) গ্র্যাডিয়েন্ট: canvas.scale দিয়ে বড়-ছোট করা হয়, তাই আকার বদলালে নতুন করে বানাতে হয় না
    private val haloShader = RadialGradient(
        0f, 0f, 100f,
        intArrayOf(Color.argb(150, 255, 184, 0), Color.argb(60, 255, 150, 0), Color.argb(0, 255, 140, 0)),
        floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
    )
    private val bodyShader = RadialGradient(
        0f, 0f, 100f,
        intArrayOf(Color.argb(0, 255, 184, 0), Color.argb(26, 255, 184, 0), Color.argb(90, 255, 200, 60)),
        floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP
    )
    private val coreShader = RadialGradient(
        0f, 0f, 100f,
        intArrayOf(
            Color.argb(255, 255, 255, 240),
            Color.argb(255, 255, 233, 150),
            Color.argb(210, 255, 184, 0),
            Color.argb(0, 255, 150, 0)
        ),
        floatArrayOf(0f, 0.22f, 0.55f, 1f), Shader.TileMode.CLAMP
    )
    private val waveShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(
            Color.argb(110, 255, 184, 0), Color.argb(230, 255, 200, 60), Color.argb(255, 255, 232, 150),
            Color.argb(230, 255, 200, 60), Color.argb(110, 255, 184, 0)
        ),
        floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.CLAMP
    )

    // ---------- অবস্থা ----------
    private var state = OrbState.IDLE
    private var externalLevel = 0f
    private var prevExt = 0f
    private var pitch = 0f
    private var kick = 0f
    private var amp = 0.07f
    private var time = 0f
    private var lastFrame = 0L

    private var rotY = 0f
    private var ringT = 0f
    private var coreRot = 0f
    private var pulseT = 0f
    private var sSpin = 0.18f
    private var sCore = 0.7f
    private var sPulseSpd = 0.5f
    private var sPulseGain = 0.3f

    /** হেডারে ডকড অবস্থার অগ্রগতি: ০ = বড় কেন্দ্রীয়, ১ = ছোট হেডার-অরব */
    private var dock = 0f

    /** ছোট orb-এ ওয়েভ লাগে না; বড় ভয়েস orb-এ লাগে */
    var showWaves = true
        private set

    private var cx = 0f
    private var cy = 0f
    private var radius = 100f

    // ওয়েভ বাফার
    private val waveLayers = 7
    private var waveEnv = Array(waveLayers) { FloatArray(0) }
    private var waveY = FloatArray(0)
    private var waveN = 0
    private val waveStep = 4f * density

    init {
        for (i in 0..N) {
            val a = i * TWO_PI / N
            cosT[i] = cos(a)
            sinT[i] = sin(a)
        }
        // গোলকের রেখা
        val lats = floatArrayOf(-60f, -30f, 0f, 30f, 60f)
        for (c in 0 until 5) {
            val phi = Math.toRadians(lats[c].toDouble()).toFloat()
            val r = cos(phi)
            val y = sin(phi)
            for (i in 0..N) {
                val b = (c * (N + 1) + i) * 3
                sph[b] = r * cosT[i]
                sph[b + 1] = y
                sph[b + 2] = r * sinT[i]
            }
        }
        for (m in 0 until 4) {
            val lam = m * PI.toFloat() / 4f
            val cl = cos(lam)
            val sl = sin(lam)
            for (i in 0..N) {
                val b = ((5 + m) * (N + 1) + i) * 3
                sph[b] = cosT[i] * cl
                sph[b + 1] = sinT[i]
                sph[b + 2] = cosT[i] * sl
            }
        }
        // সার্কিট রিং
        fun arcsFor(): IntArray {
            val list = ArrayList<Int>()
            var i = rng.nextInt(N)
            var used = 0
            while (used < N) {
                val len = 4 + rng.nextInt(9)
                val gap = 1 + rng.nextInt(3)
                list.add(i % N)
                list.add(len)
                i += len + gap
                used += len + gap
            }
            return list.toIntArray()
        }
        fun deg(d: Float) = Math.toRadians(d.toDouble()).toFloat()
        rings = arrayOf(
            Ring(0.66f, deg(72f), deg(0f), 0.55f, 0.4f, arcsFor(), false, 5),
            Ring(0.79f, deg(22f), deg(38f), -0.38f, 1.9f, arcsFor(), true, 6),
            Ring(0.91f, deg(56f), deg(-42f), 0.27f, 3.3f, arcsFor(), false, 7),
            Ring(1.00f, deg(64f), deg(72f), -0.18f, 5.0f, intArrayOf(0, N), true, 8)
        )
        // কণা
        for (i in 0 until pCount) {
            pTheta[i] = rng.nextFloat() * TWO_PI
            pPhi[i] = (rng.nextFloat() - 0.5f) * PI.toFloat() * 0.9f
            pRad[i] = 0.3f + rng.nextFloat() * 0.95f
            pSpd[i] = (0.15f + rng.nextFloat() * 0.5f) * (if (rng.nextBoolean()) 1f else -1f)
            pPh[i] = rng.nextFloat() * TWO_PI
        }
    }

    // ---------- পাবলিক API (আগের মতোই) ----------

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

    /** কথার প্রতিটি শব্দে ডাকলে কোর ও রিং এক ঝলক স্পন্দিত হয় (TTS-এর সঙ্গে তাল মেলাতে) */
    fun pulse(strength: Float = 1f) {
        kick = max(kick, strength.coerceIn(0f, 1f))
    }

    /** ০ = কেন্দ্রে বড় (ওয়েভসহ), ১ = হেডারে ছোট ডকড */
    fun setDock(progress: Float) {
        dock = progress.coerceIn(0f, 1f)
        updateGeometry()
    }

    // ---------- সাইজ ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        cx = w / 2f
        cy = h / 2f
        updateGeometry()
    }

    private fun updateGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rVoice = min(h * 0.47f, w * 0.30f)
        val rDock = min(w, h) * 0.46f
        radius = rVoice + (rDock - rVoice) * dock
        rebuildWaveEnvelope(w)
    }

    private fun rebuildWaveEnvelope(w: Float) {
        val half = w / 2f
        val n = (half / waveStep).toInt() + 2
        if (waveEnv[0].size < n) {
            waveEnv = Array(waveLayers) { FloatArray(n) }
            waveY = FloatArray(n)
        }
        waveN = n
        val off = radius * 1.04f
        for (k in 0 until waveLayers) {
            val widthScale = 0.8f + 0.5f * (k / (waveLayers - 1f))
            val env = waveEnv[k]
            for (i in 0 until n) {
                val d = i * waveStep
                if (d <= off) {
                    env[i] = 0f
                } else {
                    val u = ((d - off) / max(1f, (half - off))).coerceIn(0f, 1f)
                    val rise = (u / (0.16f * widthScale)).coerceIn(0f, 1f)
                    val smooth = rise * rise * (3f - 2f * rise)
                    env[i] = smooth * (1f - 0.62f * u * u)
                }
            }
        }
        waveMatrix.reset()
        waveMatrix.setScale(w, 1f)
        waveShader.setLocalMatrix(waveMatrix)
    }

    // ---------- ম্যাট্রিক্স হেল্পার ----------

    private fun mkRotX(a: Float, o: FloatArray) {
        val c = cos(a); val s = sin(a)
        o[0] = 1f; o[1] = 0f; o[2] = 0f
        o[3] = 0f; o[4] = c; o[5] = -s
        o[6] = 0f; o[7] = s; o[8] = c
    }

    private fun mkRotY(a: Float, o: FloatArray) {
        val c = cos(a); val s = sin(a)
        o[0] = c; o[1] = 0f; o[2] = s
        o[3] = 0f; o[4] = 1f; o[5] = 0f
        o[6] = -s; o[7] = 0f; o[8] = c
    }

    private fun mkRotZ(a: Float, o: FloatArray) {
        val c = cos(a); val s = sin(a)
        o[0] = c; o[1] = -s; o[2] = 0f
        o[3] = s; o[4] = c; o[5] = 0f
        o[6] = 0f; o[7] = 0f; o[8] = 1f
    }

    /** o = a × b (o অবশ্যই a বা b থেকে আলাদা অ্যারে হতে হবে) */
    private fun mul(a: FloatArray, b: FloatArray, o: FloatArray) {
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                o[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
            }
        }
    }

    // ---------- ব্যাচে রেখা যোগ ----------

    private fun addSeg(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        val f0 = 1f + z0 * 0.12f
        val f1 = 1f + z1 * 0.12f
        val ax = cx + x0 * radius * f0
        val ay = cy + y0 * radius * f0
        val bx = cx + x1 * radius * f1
        val by = cy + y1 * radius * f1
        if (z0 + z1 >= 0f) {
            if (fc + 4 <= front.size) {
                front[fc++] = ax; front[fc++] = ay; front[fc++] = bx; front[fc++] = by
            }
        } else {
            if (bc + 4 <= back.size) {
                back[bc++] = ax; back[bc++] = ay; back[bc++] = bx; back[bc++] = by
            }
        }
    }

    private fun addPulseSeg(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        if (pc + 4 > pulseBuf.size) return
        val f0 = 1f + z0 * 0.12f
        val f1 = 1f + z1 * 0.12f
        pulseBuf[pc++] = cx + x0 * radius * f0
        pulseBuf[pc++] = cy + y0 * radius * f0
        pulseBuf[pc++] = cx + x1 * radius * f1
        pulseBuf[pc++] = cy + y1 * radius * f1
    }

    /** রিং-তলের একটি খণ্ড (টেবিল-ইনডেক্স from থেকে len ধাপ) */
    private fun ringArc(m: FloatArray, rad: Float, rot: Float, from: Int, len: Int) {
        val ca = cos(rot)
        val sa = sin(rot)
        var lx = 0f; var ly = 0f; var lz = 0f
        for (k in 0..len) {
            val idx = (from + k) % N
            val c = cosT[idx]
            val s = sinT[idx]
            val a = rad * (c * ca - s * sa)
            val b = rad * (s * ca + c * sa)
            val x = m[0] * a + m[1] * b
            val y = m[3] * a + m[4] * b
            val z = m[6] * a + m[7] * b
            if (k > 0) addSeg(lx, ly, lz, x, y, z)
            lx = x; ly = y; lz = z
        }
    }

    private fun ringTicks(m: FloatArray, rad: Float, rot: Float) {
        val ca = cos(rot)
        val sa = sin(rot)
        var i = 0
        while (i < N) {
            val c = cosT[i]
            val s = sinT[i]
            val dx = c * ca - s * sa
            val dy = s * ca + c * sa
            val a0 = rad * dx; val b0 = rad * dy
            val a1 = rad * 1.07f * dx; val b1 = rad * 1.07f * dy
            addSeg(
                m[0] * a0 + m[1] * b0, m[3] * a0 + m[4] * b0, m[6] * a0 + m[7] * b0,
                m[0] * a1 + m[1] * b1, m[3] * a1 + m[4] * b1, m[6] * a1 + m[7] * b1
            )
            i += 4
        }
    }

    private fun ringNodes(m: FloatArray, rad: Float, rot: Float, count: Int) {
        val ca = cos(rot)
        val sa = sin(rot)
        for (j in 0 until count) {
            val idx = (j * N / count) % N
            val c = cosT[idx]
            val s = sinT[idx]
            val a = rad * (c * ca - s * sa)
            val b = rad * (s * ca + c * sa)
            val z = m[6] * a + m[7] * b
            if (z < -0.35f || nc + 2 > nodeBuf.size) continue
            val x = m[0] * a + m[1] * b
            val y = m[3] * a + m[4] * b
            val f = 1f + z * 0.12f
            nodeBuf[nc++] = cx + x * radius * f
            nodeBuf[nc++] = cy + y * radius * f
        }
    }

    /** রিং বরাবর ছুটে চলা আলোর ঝলক: angEnd হলো মাথা, span হলো লেজের দৈর্ঘ্য */
    private fun pulseArc(m: FloatArray, rad: Float, angEnd: Float, span: Float) {
        val steps = 7
        var lx = 0f; var ly = 0f; var lz = 0f
        for (k in 0..steps) {
            val ang = angEnd - span * (1f - k / steps.toFloat())
            val a = rad * cos(ang)
            val b = rad * sin(ang)
            val x = m[0] * a + m[1] * b
            val y = m[3] * a + m[4] * b
            val z = m[6] * a + m[7] * b
            if (k > 0) addPulseSeg(lx, ly, lz, x, y, z)
            lx = x; ly = y; lz = z
            if (k == steps && headC + 2 <= heads.size) {
                val f = 1f + z * 0.12f
                heads[headC++] = cx + x * radius * f
                heads[headC++] = cy + y * radius * f
            }
        }
    }

    // ---------- ফ্রেম ----------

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
        if (time > 5000f) time = 0f
        val t = time

        stepState(dt, t)
        buildGeometry(t)
        render(canvas, w, t)

        postInvalidateOnAnimation()
    }

    private fun stepState(dt: Float, t: Float) {
        externalLevel = max(0f, externalLevel - dt * 0.6f)
        kick = max(0f, kick - dt * 3.2f)

        // "পিচ" না পেলেও ভলিউমের দ্রুত ওঠানামা থেকে কণ্ঠের তীক্ষ্ণতার আন্দাজ নেওয়া হয়
        val dExt = abs(externalLevel - prevExt)
        prevExt = externalLevel
        pitch += (min(1f, dExt * 10f) - pitch) * min(1f, dt * 6f)

        val base = orbTargetAmplitude(state, t, externalLevel)
        val target = if (state == OrbState.SPEAKING) max(base, 0.25f + 0.7f * kick) else base
        amp += (target - amp) * min(1f, dt * (if (target > amp) 16f else 6f))

        val tSpin: Float
        val tCore: Float
        val tPulseSpd: Float
        val tPulseGain: Float
        when (state) {
            OrbState.IDLE -> { tSpin = 0.18f; tCore = 0.7f; tPulseSpd = 0.5f; tPulseGain = 0.3f }
            OrbState.LISTENING -> { tSpin = 0.36f; tCore = 1.4f; tPulseSpd = 1.0f; tPulseGain = 0.25f }
            OrbState.THINKING -> { tSpin = 1.0f; tCore = 9.0f; tPulseSpd = 7.5f; tPulseGain = 1.0f }
            OrbState.SPEAKING -> { tSpin = 0.5f; tCore = 2.6f; tPulseSpd = 1.6f; tPulseGain = 0.4f }
        }
        val a = min(1f, dt * 3f)
        sSpin += (tSpin - sSpin) * a
        sCore += (tCore - sCore) * a
        sPulseSpd += (tPulseSpd - sPulseSpd) * a
        sPulseGain += (tPulseGain - sPulseGain) * a

        rotY += dt * sSpin * (1f + amp * 0.5f)
        ringT += dt * (0.6f + sSpin * 1.8f)
        coreRot += dt * sCore
        pulseT += dt * sPulseSpd
        if (rotY > 1000f) rotY = 0f
        if (ringT > 1000f) ringT = 0f
        if (coreRot > 1000f) coreRot = 0f
        if (pulseT > 1000f) pulseT = 0f
    }

    private fun buildGeometry(t: Float) {
        fc = 0; bc = 0; pc = 0; nc = 0; headC = 0
        nearC = 0; midC = 0; farC = 0

        val tilt = 0.32f + 0.07f * sin(t * 0.37f)
        val breath = sin(t * 0.9f)
        val s0 = 1f + 0.014f * breath + amp * 0.02f
        val small = radius < 26f * density   // ডকড ছোট অরবে ভারী অংশ বাদ

        mkRotX(tilt, mA)

        // ১) তারের গোলক
        mkRotY(rotY, mB)
        mul(mA, mB, mSph)
        val rs = 0.5f * s0 * (1f + amp * 0.05f)
        for (c in 0 until 9) {
            var lx = 0f; var ly = 0f; var lz = 0f
            for (i in 0..N) {
                val b = (c * (N + 1) + i) * 3
                val ux = sph[b]; val uy = sph[b + 1]; val uz = sph[b + 2]
                val x = (mSph[0] * ux + mSph[1] * uy + mSph[2] * uz) * rs
                val y = (mSph[3] * ux + mSph[4] * uy + mSph[5] * uz) * rs
                val z = (mSph[6] * ux + mSph[7] * uy + mSph[8] * uz) * rs
                if (i > 0) addSeg(lx, ly, lz, x, y, z)
                lx = x; ly = y; lz = z
            }
        }

        // ২) সার্কিট রিং
        mkRotY(rotY * 0.35f, mB)
        for (k in rings.indices) {
            val ring = rings[k]
            mkRotZ(ring.tiltZ, mC)
            mkRotX(ring.tiltX, mD)
            mul(mC, mD, mE)
            mul(mB, mE, mF)
            mul(mA, mF, mRing)

            val grow = (if (state == OrbState.LISTENING) 0.20f else 0.07f) * amp * (0.35f + 0.25f * k)
            val osc = if (state == OrbState.SPEAKING) 0.03f * amp * sin(t * 9f + k * 1.4f) else 0f
            val rad = ring.rad * (s0 + grow + osc)
            val rot = ring.phase + ringT * ring.spin

            var a = 0
            while (a < ring.arcs.size) {
                ringArc(mRing, rad, rot, ring.arcs[a], ring.arcs[a + 1])
                a += 2
            }
            if (ring.ticks) ringTicks(mRing, rad, rot)
            ringNodes(mRing, rad, rot, ring.nodes)

            if (sPulseGain > 0.03f) {
                val dir = if (ring.spin >= 0f) 1f else -1f
                val head1 = pulseT * dir + ring.phase * 3f
                pulseArc(mRing, rad, head1, 0.55f)
                if (state == OrbState.THINKING) pulseArc(mRing, rad, head1 + PI.toFloat(), 0.55f)
            }
        }

        // ৩) কোরের জাইরো রিং (THINKING-এ দ্রুত ঘোরে)
        if (!small) {
            val coreR = 0.17f * s0
            mkRotY(coreRot, mB)
            mkRotX(deg70, mD)
            mul(mB, mD, mE)
            mul(mA, mE, mRing)
            ringArc(mRing, coreR, 0f, 0, N)

            mkRotY(-coreRot * 1.3f, mB)
            mkRotZ(1.05f, mC)
            mul(mB, mC, mE)
            mul(mA, mE, mRing)
            ringArc(mRing, coreR * 1.35f, 0f, 0, N)
        }

        // ৪) মাইক্রো-কণা
        if (!small) {
            val ct = cos(tilt)
            val st = sin(tilt)
            for (i in 0 until pCount) {
                val th = pTheta[i] + rotY * pSpd[i] * 1.6f
                val phi = pPhi[i] + sin(t * 0.5f + pPh[i]) * 0.04f
                val r = pRad[i] * (s0 + amp * 0.10f * sin(t * 5f + pPh[i]))
                val cp = cos(phi)
                val x = r * cp * cos(th)
                val y0 = r * sin(phi)
                val z0 = r * cp * sin(th)
                val y = y0 * ct - z0 * st
                val z = y0 * st + z0 * ct
                val f = 1f + z * 0.12f
                val sx = cx + x * radius * f
                val sy = cy + y * radius * f
                when {
                    z > 0.35f -> { nearBuf[nearC++] = sx; nearBuf[nearC++] = sy }
                    z > -0.2f -> { midBuf[midC++] = sx; midBuf[midC++] = sy }
                    else -> { farBuf[farC++] = sx; farBuf[farC++] = sy }
                }
            }
        }
    }

    private val deg70 = Math.toRadians(70.0).toFloat()

    private fun render(canvas: Canvas, w: Float, t: Float) {
        val base = max(radius * 0.0085f, 0.55f * density)
        val breath = 0.5f + 0.5f * sin(t * 0.9f)
        val thinkFlicker = if (state == OrbState.THINKING) 0.5f + 0.5f * sin(t * 21f) else 0f

        // 1) ঝাপসা হ্যালো
        val haloS = radius * (1.25f + 0.10f * amp + 0.04f * breath) / 100f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(haloS, haloS)
        fillPaint.shader = haloShader
        fillPaint.alpha = ((0.45f + 0.3f * breath * (1f - amp) + 0.45f * amp + 0.15f * thinkFlicker).coerceIn(0f, 1f) * 255f).toInt()
        canvas.drawCircle(0f, 0f, 100f, fillPaint)
        canvas.restore()

        // 2) দুই পাশের অডিও ওয়েভফর্ম (স্ক্রিনের কিনারা পর্যন্ত)
        val waveVis = if (showWaves) (1f - dock) * (1f - dock) else 0f
        if (waveVis > 0.02f) drawWaves(canvas, t, waveVis)

        // 3) পেছনের রেখা (ম্লান)
        backPaint.strokeWidth = base * 0.8f
        backPaint.alpha = (70 + 50 * amp).toInt().coerceAtMost(140)
        if (bc > 0) canvas.drawLines(back, 0, bc, backPaint)

        // 4) দূরের ও মাঝের কণা
        if (farC > 0) {
            pointPaint.strokeWidth = base * 1.6f
            pointPaint.alpha = 70
            canvas.drawPoints(farBuf, 0, farC, pointPaint)
        }
        if (midC > 0) {
            pointPaint.strokeWidth = base * 2.2f
            pointPaint.alpha = 140
            canvas.drawPoints(midBuf, 0, midC, pointPaint)
        }

        // 5) গোলকের কাচের মতো শরীর
        val bodyS = radius * 0.5f * (1f + 0.014f * (breath * 2f - 1f) + amp * 0.05f) / 100f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(bodyS, bodyS)
        fillPaint.shader = bodyShader
        fillPaint.alpha = 255
        canvas.drawCircle(0f, 0f, 100f, fillPaint)
        canvas.restore()

        // 6) উজ্জ্বল কোর
        val pulseK = 1f + 0.08f * (breath * 2f - 1f) + amp * 0.45f + 0.06f * thinkFlicker
        val coreS = radius * 0.34f * pulseK / 100f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(coreS, coreS)
        fillPaint.shader = coreShader
        fillPaint.alpha = ((0.75f + 0.25f * amp + 0.2f * thinkFlicker).coerceIn(0f, 1f) * 255f).toInt()
        canvas.drawCircle(0f, 0f, 100f, fillPaint)
        canvas.restore()
        fillPaint.shader = null

        // 7) সামনের রেখা: প্রথমে চওড়া ম্লান "গ্লো", তারপর পাতলা উজ্জ্বল রেখা
        if (fc > 0) {
            glowPaint.strokeWidth = base * 3.4f
            glowPaint.alpha = (22 + 30 * amp).toInt()
            canvas.drawLines(front, 0, fc, glowPaint)
            frontPaint.strokeWidth = base * 1.1f
            frontPaint.alpha = (185 + 70 * amp).toInt().coerceAtMost(255)
            canvas.drawLines(front, 0, fc, frontPaint)
        }

        // 8) সার্কিট নোড
        if (nc > 0) {
            pointPaint.strokeWidth = base * 3.6f
            pointPaint.alpha = 230
            canvas.drawPoints(nodeBuf, 0, nc, pointPaint)
        }

        // 9) রিং বরাবর আলোর স্পন্দন
        if (pc > 0) {
            pulsePaint.strokeWidth = base * 2.4f
            pulsePaint.alpha = (sPulseGain.coerceIn(0f, 1f) * 255f).toInt()
            canvas.drawLines(pulseBuf, 0, pc, pulsePaint)
            fillPaint.color = hot
            fillPaint.alpha = (sPulseGain.coerceIn(0f, 1f) * 255f).toInt()
            var i = 0
            while (i < headC) {
                canvas.drawCircle(heads[i], heads[i + 1], base * 2.4f, fillPaint)
                i += 2
            }
        }

        // 10) কাছের কণা
        if (nearC > 0) {
            pointPaint.strokeWidth = base * 3.0f
            pointPaint.alpha = 235
            canvas.drawPoints(nearBuf, 0, nearC, pointPaint)
        }
    }

    private fun drawWaves(canvas: Canvas, t: Float, vis: Float) {
        val n = waveN
        if (n < 2) return
        val off = radius * 1.04f
        val first = max(0, ((off * 0.92f) / waveStep).toInt())
        val hMax = radius * (0.10f + 0.78f * amp)
        val pitchMul = 1f + 0.5f * pitch
        val dp = density

        wavePaint.shader = waveShader
        for (k in 0 until waveLayers) {
            val f = k / (waveLayers - 1f)
            val aK = hMax * (0.35f + 0.65f * (k + 1f) / waveLayers) * (if (k % 2 == 0) 1f else -1f)
            val freq = (0.085f + 0.024f * k) * pitchMul
            val ph1 = t * (1.8f + 0.35f * k) * (if (k % 2 == 0) 1f else -1f)
            val ph2 = t * (2.9f + 0.2f * k) + k
            val env = waveEnv[k]
            for (i in first until n) {
                val d = i * waveStep
                val u = (d / dp)
                val wv = 0.65f * cos(u * freq - ph1) + 0.35f * cos(u * freq * 2.3f + ph2)
                waveY[i] = cy + aK * env[i] * wv
            }
            wavePath.reset()
            wavePath.moveTo(cx + first * waveStep, waveY[first])
            for (i in first + 1 until n) wavePath.lineTo(cx + i * waveStep, waveY[i])
            wavePath.moveTo(cx - first * waveStep, waveY[first])
            for (i in first + 1 until n) wavePath.lineTo(cx - i * waveStep, waveY[i])

            wavePaint.strokeWidth = (1.0f + 0.9f * (1f - f)) * dp
            wavePaint.alpha = (255f * vis * (0.30f + 0.55f * (1f - f)) * (0.6f + 0.4f * amp)).toInt().coerceIn(0, 255)
            canvas.drawPath(wavePath, wavePaint)
        }
        wavePaint.shader = null
        // কিনারা পর্যন্ত যাওয়া মাঝের পাতলা অক্ষরেখা
        wavePaint.color = hot
        wavePaint.alpha = (60f * vis).toInt()
        wavePaint.strokeWidth = 0.8f * dp
        canvas.drawLine(0f, cy, cx - off, cy, wavePaint)
        canvas.drawLine(cx + off, cy, width.toFloat(), cy, wavePaint)
    }
}
