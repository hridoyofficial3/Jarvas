package com.jarvis.assistant.ui

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.R
import com.jarvis.assistant.ai.AgentLoop
import com.jarvis.assistant.ai.AttachedImage
import com.jarvis.assistant.ai.draftBusyReply
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import com.jarvis.assistant.ai.LlmClient
import com.jarvis.assistant.security.PermissionGateManager
import com.jarvis.assistant.security.SecurePrefsManager
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisNotificationService
import com.jarvis.assistant.voice.VoiceManager
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SecurePrefsManager
    private lateinit var gate: PermissionGateManager
    private lateinit var llmClient: LlmClient
    private lateinit var voiceManager: VoiceManager

    private lateinit var jarvisOrbView: JarvisOrbView
    private lateinit var miniWave: MiniWaveView
    private lateinit var chatScroll: ScrollView
    private lateinit var chatContainer: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var tvOrbState: TextView
    private lateinit var backdrop: JarvisBackdropView
    private lateinit var rootFrame: FrameLayout
    private lateinit var header: View
    private lateinit var inputBar: View
    private lateinit var orbDockSlot: View
    private lateinit var captionGroup: View
    private lateinit var tvCaption: TextView
    private lateinit var headerScrim: View
    private lateinit var etCommand: EditText
    private lateinit var btnMic: ImageButton
    private lateinit var btnSend: ImageButton
    private lateinit var btnVoiceToggle: ImageButton

    private var orbState = OrbState.IDLE
    private val uiHandler = Handler(Looper.getMainLooper())
    private var idleRunnable: Runnable? = null
    private var lastUserBubble: View? = null
    private var pendingImage: AttachedImage? = null

    // ভয়েস মোড (ডিফল্ট) / চ্যাট মোড
    private var chatMode = false
    private var dockProgress = 0f
    private var lastAppliedDock = -1f
    private var dockAnim: ValueAnimator? = null
    private var systemBottom = 0
    private var gestureConsumed = false
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            exitChatMode()
        }
    }

    // স্ট্রিমিং টেক্সট (শব্দ ধরে ধরে, কণ্ঠের সঙ্গে তাল মিলিয়ে)
    private var streamTv: TextView? = null
    private var streamFull = ""
    private var streamShown = 0
    private var streamStartAt = 0L
    private var lastRangeAt = 0L
    private var rangeSeen = false
    private var captionClear: Runnable? = null
    private val streamTick = object : Runnable {
        override fun run() {
            stepStream()
            if (streamTv != null) uiHandler.postDelayed(this, 33L)
        }
    }

    private val pickMedia = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) attachMedia(uri)
    }

    /** ছবি বা ভিডিওর (প্রথম ফ্রেম) ছোট JPEG বানিয়ে পরের কমান্ডের সঙ্গে পাঠানোর জন্য রাখে */
    private fun attachMedia(uri: Uri) {
        val mime = contentResolver.getType(uri) ?: "image/jpeg"
        val bitmap: Bitmap? = try {
            if (mime.startsWith("video/")) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(this, uri)
                    mmr.getFrameAtTime(0)
                } finally {
                    mmr.release()
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        } catch (e: Exception) {
            null
        }

        if (bitmap == null) {
            appendLog("[Error] ফাইলটি পড়া যায়নি বা প্রথম ফ্রেম পাওয়া যায়নি")
            return
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        pendingImage = AttachedImage(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), "image/jpeg")
        appendLog(if (mime.startsWith("video/")) "📎 ভিডিওর প্রথম ফ্রেম যুক্ত হয়েছে। এখন কী করতে হবে বলুন।"
                  else "📎 ছবি যুক্ত হয়েছে। এখন কী করতে হবে বলুন।")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!android.provider.Settings.canDrawOverlays(this)) {
            startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        }
        JarvisNotificationService.onNewNotification = { msg ->
            runOnUiThread { speakReply(msg) }
        }
        JarvisNotificationService.onBusyMessage = { id, sender, text ->
            lifecycleScope.launch {
                val reply = llmClient.draftBusyReply(sender, text)
                if (reply.isNotBlank()) {
                    val sent = JarvisNotificationService.replyTo(this@MainActivity, id, reply)
                    appendLog(if (sent) "[Busy] $sender-কে উত্তর দেওয়া হয়েছে" else "[Busy] $sender-কে উত্তর পাঠানো যায়নি")
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK

        setContentView(R.layout.activity_main)

        prefs = SecurePrefsManager(this)
        gate = PermissionGateManager(prefs)
        llmClient = LlmClient(prefs)

        jarvisOrbView = findViewById(R.id.jarvisOrbView)
        miniWave = findViewById(R.id.miniWave)
        chatScroll = findViewById(R.id.chatScroll)
        chatContainer = findViewById(R.id.chatContainer)
        tvStatus = findViewById(R.id.tvStatus)
        tvOrbState = findViewById(R.id.tvOrbState)
        backdrop = findViewById(R.id.bgImage)
        rootFrame = findViewById(R.id.rootFrame)
        header = findViewById(R.id.topHeader)
        inputBar = findViewById(R.id.bottomInputBar)
        orbDockSlot = findViewById(R.id.orbDockSlot)
        captionGroup = findViewById(R.id.captionGroup)
        tvCaption = findViewById(R.id.tvCaption)
        headerScrim = findViewById(R.id.headerScrim)
        jarvisOrbView.setWaves(true)
        setupAdaptiveLayout()
        etCommand = findViewById(R.id.etCommand)
        btnMic = findViewById(R.id.btnMic)
        btnSend = findViewById(R.id.btnSend)
        btnVoiceToggle = findViewById(R.id.btnVoiceToggle)

        voiceManager = VoiceManager(
            context = this,
            prefs = prefs,
            onSpeechResult = { recognizedText ->
                etCommand.setText("")
                executeUserDirective(recognizedText)
            },
            onRmsChanged = { rmsDb ->
                jarvisOrbView.updateVoiceLevel(rmsDb)
                backdrop.updateVoiceLevel(rmsDb)
                miniWave.updateVoiceLevel(rmsDb)
            },
            onListeningStateChanged = { isListening ->
                runOnUiThread {
                    if (isListening) {
                        setOrbState(OrbState.LISTENING)
                    } else if (orbState == OrbState.LISTENING) {
                        setOrbState(OrbState.IDLE)
                    }
                }
            },
            onSpeakingStateChanged = { speaking ->
                runOnUiThread {
                    cancelIdleTimer()
                    if (speaking) {
                        setOrbState(OrbState.SPEAKING)
                    } else if (orbState == OrbState.SPEAKING) {
                        setOrbState(OrbState.IDLE)
                    }
                }
            },
            onSpeakingRange = { _, end ->
                runOnUiThread {
                    // প্রতিটি শব্দে অরব স্পন্দিত হয় এবং টেক্সট সেই শব্দ পর্যন্ত খোলে
                    jarvisOrbView.pulse(0.9f)
                    if (streamTv != null) {
                        rangeSeen = true
                        lastRangeAt = SystemClock.uptimeMillis()
                        revealTo(end)
                    }
                }
            }
        )

        addMessage("হাই! কেমন আছো?", isUser = false)
        setOrbState(OrbState.IDLE)
        updateStatusText()
        updateVoiceToggleIcon()
        updateSendButton()

        val openSettings = View.OnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener(openSettings)
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener(openSettings)

        btnVoiceToggle.setOnClickListener {
            val next = !prefs.isTtsEnabled()
            prefs.setTtsEnabled(next)
            if (!next) {
                voiceManager.stopSpeaking()
                cancelIdleTimer()
                if (orbState == OrbState.SPEAKING) setOrbState(OrbState.IDLE)
            }
            updateVoiceToggleIcon()
            Toast.makeText(this, if (next) "ভয়েস আউটপুট চালু" else "ভয়েস আউটপুট মিউট", Toast.LENGTH_SHORT).show()
        }

        findViewById<ImageButton>(R.id.btnAdd).setOnClickListener {
            pickMedia.launch(arrayOf("image/*", "video/*"))
        }

        tvStatus.setOnClickListener {
            if (JarvisAccessibilityService.instance == null) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val triggerVoice = View.OnClickListener { startVoiceInputWithPermission() }
        btnMic.setOnClickListener(triggerVoice)
        jarvisOrbView.setOnClickListener {
            // চ্যাট মোডে ডকড অরবে ট্যাপ = ভয়েস মোডে ফেরা; ভয়েস মোডে ট্যাপ = কথা বলা শুরু
            if (chatMode) exitChatMode() else startVoiceInputWithPermission()
        }
        tvOrbState.setOnClickListener(triggerVoice)

        btnSend.setOnClickListener { sendTypedMessage() }

        etCommand.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateSendButton()
            }
        })

        etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTypedMessage()
                true
            } else {
                false
            }
        }

        setupChatVoiceModes()
    }

    override fun onPause() {
        super.onPause()
        com.jarvis.assistant.service.JarvisOverlayService.setAppForeground(false)
    }

    override fun onResume() {
        super.onResume()
        com.jarvis.assistant.service.JarvisOverlayService.setAppForeground(true)
        updateStatusText()
        updateVoiceToggleIcon()
        if (android.provider.Settings.canDrawOverlays(this) &&
            !com.jarvis.assistant.service.JarvisOverlayService.running
        ) {
            com.jarvis.assistant.service.JarvisOverlayService.start(this)
        }
    }

    // ---------- UI হেল্পার ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun sendTypedMessage() {
        val cmd = etCommand.text.toString().trim()
        if (cmd.isNotEmpty()) {
            etCommand.setText("")
            executeUserDirective(cmd)
        }
    }

    private fun updateSendButton() {
        val hasText = etCommand.text.toString().isNotBlank()
        btnSend.visibility = if (hasText) View.VISIBLE else View.GONE
        btnMic.visibility = if (hasText) View.GONE else View.VISIBLE
    }

    private fun updateVoiceToggleIcon() {
        btnVoiceToggle.alpha = if (prefs.isTtsEnabled()) 1.0f else 0.4f
    }

    private fun setOrbState(state: OrbState) {
        orbState = state
        jarvisOrbView.setState(state)
        backdrop.setState(state)
        miniWave.setState(state)
        // কথা বলা শেষ (বা বাধাপ্রাপ্ত) হলে বাকি লেখা একবারে দেখিয়ে দেওয়া হয়
        if (state != OrbState.SPEAKING) finishStream()
        if (state == OrbState.LISTENING) clearCaption()
        when (state) {
            OrbState.IDLE -> {
                tvOrbState.text = "জারভিস সক্রিয় • কথা বলতে অরব বা মাইক চাপুন"
                tvOrbState.setTextColor(Color.parseColor("#9CA3AF"))
            }
            OrbState.LISTENING -> {
                tvOrbState.text = "জারভিস সক্রিয় • শুনছে"
                tvOrbState.setTextColor(Color.parseColor("#FFD166"))
            }
            OrbState.THINKING -> {
                tvOrbState.text = "জারভিস ভাবছে..."
                tvOrbState.setTextColor(Color.parseColor("#C4B5FD"))
            }
            OrbState.SPEAKING -> {
                tvOrbState.text = "জারভিস বলছে..."
                tvOrbState.setTextColor(Color.parseColor("#FFD166"))
            }
        }
    }

    private fun setStatus(dotColor: Int, label: String) {
        val s = SpannableString("● $label")
        s.setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(Color.parseColor("#A7B0BE")), 1, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        tvStatus.text = s
    }

    private fun updateStatusText() {
        when {
            prefs.isKillSwitchEnabled() -> setStatus(Color.parseColor("#F87171"), "Kill-Switch Active")
            JarvisAccessibilityService.instance == null -> setStatus(Color.parseColor("#FBBF24"), "Enable Accessibility")
            else -> setStatus(Color.parseColor("#4ADE80"), "Active")
        }
    }

    private fun addMessage(text: String, isUser: Boolean, isLog: Boolean = false, stream: Boolean = false) {
        val tv = TextView(this)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(14)

        if (isUser) {
            lp.gravity = Gravity.END
            lp.marginStart = dp(56)
            tv.setBackgroundResource(R.drawable.bg_user_bubble)
            tv.setPadding(dp(24), dp(14), dp(24), dp(14))
            tv.textSize = 19f
            tv.setTextColor(Color.WHITE)
        } else {
            lp.gravity = Gravity.START
            lp.marginEnd = dp(16)
            if (isLog) {
                tv.textSize = 14f
                tv.setTextColor(Color.parseColor("#B6BDCB"))
            } else {
                tv.textSize = 20f
                tv.setTextColor(Color.WHITE)
            }
        }

        val streaming = stream && !isUser && !isLog
        tv.setLineSpacing(dp(4).toFloat(), 1f)
        tv.text = if (streaming) "" else text
        tv.layoutParams = lp
        chatContainer.addView(tv)

        if (chatContainer.childCount > 60) {
            chatContainer.removeViewAt(0)
        }
        // Gemini-র মতো: সর্বশেষ প্রশ্ন উপরে থাকবে, উত্তর তার নিচে আসবে
        if (isUser) lastUserBubble = tv
        chatScroll.post {
            val anchor = lastUserBubble ?: tv
            chatScroll.smoothScrollTo(0, (anchor.top - dp(12)).coerceAtLeast(0))
        }

        // ভয়েস মোডের ভাসমান ক্যাপশন
        if (streaming) {
            beginStream(tv, text)
        } else if (isUser) {
            if (!chatMode) showCaption("› $text", dim = true)
            scheduleCaptionClear(12000L)
        } else if (isLog && !chatMode) {
            showCaption(text, dim = true)
            scheduleCaptionClear(7000L)
        }
    }

    private fun appendLog(line: String) {
        addMessage(line, isUser = false, isLog = true)
    }

    // ---------- ভয়েস অবস্থা ----------

    private fun cancelIdleTimer() {
        idleRunnable?.let { uiHandler.removeCallbacks(it) }
        idleRunnable = null
    }

    private fun scheduleIdle(ms: Long) {
        cancelIdleTimer()
        val r = Runnable {
            if (orbState == OrbState.SPEAKING) setOrbState(OrbState.IDLE)
        }
        idleRunnable = r
        uiHandler.postDelayed(r, ms)
    }

    /**
     * কীবোর্ড ও সিস্টেম বার হ্যান্ডেল করে (100dvh-এর নেটিভ সমতুল্য):
     * - রুট লেআউট কীবোর্ডে ছোট হয় না (adjustNothing); তাই orb স্থির থাকে
     * - ইনপুট বার কীবোর্ডের ঠিক ওপরে উঠে আসে, লেখা বাড়লে বারটি ওপরের দিকে বাড়ে
     * - চ্যাট এলাকা হেডার ও ইনপুট বারের মাঝে সংকুচিত হয়, কিছু ঢাকা পড়ে না
     */
    private fun setupAdaptiveLayout() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val inputLp = inputBar.layoutParams as FrameLayout.LayoutParams

        fun updateChatPadding() {
            val topPad = header.height
            val bottomPad = inputBar.height + inputLp.bottomMargin + dp(16)
            chatScroll.setPadding(chatScroll.paddingLeft, topPad, chatScroll.paddingRight, bottomPad)
        }

        header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateChatPadding()
            applyOrbLayout()
        }
        inputBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateChatPadding()
            if (chatMode) scrollChatToLatestIfNearEnd()
        }
        rootFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyOrbLayout() }

        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            systemBottom = bars.bottom
            header.setPadding(header.paddingLeft, bars.top + dp(8), header.paddingRight, header.paddingBottom)
            inputLp.bottomMargin = maxOf(bars.bottom, ime.bottom) + dp(12)
            inputBar.layoutParams = inputLp
            inputBar.post {
                updateChatPadding()
                applyOrbLayout()
            }
            insets
        }
        ViewCompat.requestApplyInsets(rootFrame)
    }

    // ---------- ভয়েস মোড ⇄ চ্যাট মোড ----------

    private fun lerp(a: Float, b: Float, p: Float): Float = a + (b - a) * p

    private fun setIfChanged(v: View, w: Int, h: Int, left: Int, top: Int) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = w
            lp.height = h
            lp.leftMargin = left
            lp.topMargin = top
            v.layoutParams = lp
        }
    }

    /**
     * orb-এর আকার ও জায়গা ঠিক করে। dockProgress: ০ = কেন্দ্রে বড় (ভয়েস মোড), ১ = হেডারে ডকড (চ্যাট মোড)।
     * কীবোর্ড ছাড়া স্থির সীমা ধরা হয়, তাই কীবোর্ড উঠলেও orb নড়ে না।
     */
    private fun applyOrbLayout() {
        val rootW = rootFrame.width
        val rootH = rootFrame.height
        if (rootW == 0 || rootH == 0 || header.height == 0) return
        val p = dockProgress

        val headerBottom = header.bottom
        val barTop = rootH - systemBottom - dp(12) - dp(72) - dp(16)
        val availH = (barTop - headerBottom).coerceAtLeast(dp(200))
        val orbH0 = minOf(dp(380), (availH * 0.72f).toInt())
        val stackH = orbH0 + dp(110)
        val orbTop0 = headerBottom + ((availH - stackH) / 2).coerceAtLeast(0)

        val slotSize = if (orbDockSlot.width > 0) orbDockSlot.width else dp(52)
        val slotLeft = header.left + orbDockSlot.left
        val slotTop = header.top + orbDockSlot.top

        val w = lerp(rootW.toFloat(), slotSize.toFloat(), p).toInt()
        val h = lerp(orbH0.toFloat(), slotSize.toFloat(), p).toInt()
        val left = lerp(0f, slotLeft.toFloat(), p).toInt()
        val top = lerp(orbTop0.toFloat(), slotTop.toFloat(), p).toInt()
        setIfChanged(jarvisOrbView, w, h, left, top)
        if (lastAppliedDock != p) {
            lastAppliedDock = p
            jarvisOrbView.setDock(p)
        }

        val capTop = orbTop0 + orbH0 - dp(30)
        val capLp = captionGroup.layoutParams as FrameLayout.LayoutParams
        if (capLp.topMargin != capTop) {
            capLp.topMargin = capTop
            captionGroup.layoutParams = capLp
        }
        captionGroup.alpha = (1f - p * 1.6f).coerceIn(0f, 1f)
        captionGroup.visibility = if (p >= 0.99f) View.GONE else View.VISIBLE

        chatScroll.alpha = p
        chatScroll.visibility = if (p <= 0.01f) View.INVISIBLE else View.VISIBLE
        headerScrim.alpha = p
    }

    private fun setChatMode(on: Boolean) {
        if (chatMode == on) return
        chatMode = on
        backCallback.isEnabled = on
        dockAnim?.cancel()
        val anim = ValueAnimator.ofFloat(dockProgress, if (on) 1f else 0f)
        anim.duration = 380L
        anim.interpolator = DecelerateInterpolator(1.6f)
        anim.addUpdateListener {
            dockProgress = it.animatedValue as Float
            applyOrbLayout()
        }
        dockAnim = anim
        anim.start()

        if (on) {
            scrollChatToAnchor()
        } else {
            hideKeyboard()
            etCommand.clearFocus()
            rootFrame.requestFocus()
        }
    }

    private fun enterChatMode() = setChatMode(true)

    private fun exitChatMode() = setChatMode(false)

    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etCommand.windowToken, 0)
    }

    private fun scrollChatToAnchor() {
        chatScroll.post {
            val anchor = lastUserBubble
            val y = if (anchor != null) (anchor.top - dp(12)).coerceAtLeast(0) else 0
            chatScroll.scrollTo(0, y)
        }
    }

    /** কীবোর্ড উঠলে বা ইনপুট বার বাড়লে চ্যাটের শেষ অংশ যেন ঢাকা না পড়ে */
    private fun scrollChatToLatestIfNearEnd() {
        chatScroll.post {
            val child = chatScroll.getChildAt(0) ?: return@post
            val maxScroll = (child.height + chatScroll.paddingBottom - chatScroll.height).coerceAtLeast(0)
            if (maxScroll - chatScroll.scrollY < dp(160)) chatScroll.scrollTo(0, maxScroll)
        }
    }

    private fun setupChatVoiceModes() {
        onBackPressedDispatcher.addCallback(this, backCallback)

        // ইনপুট বারে ট্যাপ বা ফোকাস = চ্যাট মোড
        etCommand.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) enterChatMode() }
        etCommand.setOnClickListener { enterChatMode() }

        // ভয়েস মোডে ওপরে সোয়াইপ (মেসেজ স্ক্রল করার ভঙ্গি) = চ্যাট মোড
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (!chatMode && e1 != null && e1.y - e2.y > dp(60) && velocityY < -500f) {
                    gestureConsumed = true
                    enterChatMode()
                    return true
                }
                return false
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!chatMode && e1 != null && e1.y - e2.y > dp(110)) {
                    gestureConsumed = true
                    enterChatMode()
                    return true
                }
                return false
            }
        })

        // orb-এর ওপর: ক্লিক যেমন ছিল তেমন থাকে; সোয়াইপ হলে ক্লিকটি খেয়ে ফেলা হয়
        jarvisOrbView.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) gestureConsumed = false
            detector.onTouchEvent(ev)
            gestureConsumed &&
                (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        }
        // ফাঁকা জায়গার ওপর সোয়াইপ
        rootFrame.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) gestureConsumed = false
            detector.onTouchEvent(ev)
            ev.actionMasked == MotionEvent.ACTION_DOWN && !chatMode
        }

        rootFrame.requestFocus()
        applyOrbLayout()
    }

    // ---------- ভাসমান ক্যাপশন ----------

    private fun showCaption(text: String, dim: Boolean) {
        captionClear?.let { uiHandler.removeCallbacks(it) }
        var t = text.trim()
        if (t.length > 160) {
            val tail = t.takeLast(160)
            t = "…" + tail.substringAfter(' ', tail)
        }
        tvCaption.animate().cancel()
        tvCaption.alpha = 1f
        tvCaption.setTextColor(Color.parseColor(if (dim) "#A9B1C0" else "#FFF3D6"))
        tvCaption.text = t
    }

    private fun scheduleCaptionClear(ms: Long) {
        captionClear?.let { uiHandler.removeCallbacks(it) }
        val r = Runnable {
            tvCaption.animate().alpha(0f).setDuration(500L).withEndAction { tvCaption.text = "" }.start()
        }
        captionClear = r
        uiHandler.postDelayed(r, ms)
    }

    private fun clearCaption() {
        captionClear?.let { uiHandler.removeCallbacks(it) }
        tvCaption.animate().cancel()
        tvCaption.alpha = 1f
        tvCaption.text = ""
    }

    // ---------- স্ট্রিমিং টেক্সট (শব্দ ধরে ধরে) ----------

    /**
     * উত্তর শব্দ ধরে ধরে খোলে। TTS শব্দের সীমানা জানালে (onRangeStart) ঠিক সেই শব্দে খোলে;
     * না জানালে বলার গতি (speech rate) থেকে হিসাব করা সময়-ভিত্তিক গতিতে চলে।
     */
    private fun beginStream(tv: TextView, text: String) {
        finishStream()
        streamTv = tv
        streamFull = text
        streamShown = 0
        rangeSeen = false
        lastRangeAt = 0L
        val ttsOn = prefs.isTtsEnabled() && !prefs.isKillSwitchEnabled()
        // কণ্ঠ শুরু হতে একটু সময় লাগে, তাই সময়-ভিত্তিক ঘড়ি সামান্য দেরিতে চালু হয়
        streamStartAt = SystemClock.uptimeMillis() + (if (ttsOn) 600L else 0L)
        uiHandler.post(streamTick)
    }

    private fun charsPerSecond(): Float {
        val ttsOn = prefs.isTtsEnabled() && !prefs.isKillSwitchEnabled()
        return if (ttsOn) 13f * prefs.getSpeechRate() else 32f
    }

    private fun stepStream() {
        if (streamTv == null) return
        val now = SystemClock.uptimeMillis()
        val useTimer = !rangeSeen || now - lastRangeAt > 1200L
        if (useTimer) {
            val elapsed = (now - streamStartAt).coerceAtLeast(0L)
            val target = (elapsed / 1000f * charsPerSecond()).toInt()
            if (target > streamShown) revealTo(target)
        }
        if (streamTv != null && streamShown >= streamFull.length) finishStream()
    }

    private fun revealTo(rawTarget: Int) {
        val tv = streamTv ?: return
        var end = rawTarget.coerceIn(0, streamFull.length)
        // শব্দের মাঝখানে না থেমে শব্দের শেষ পর্যন্ত খোলা হয়
        while (end < streamFull.length && !streamFull[end].isWhitespace()) end++
        if (end <= streamShown) return
        streamShown = end
        val shown = streamFull.substring(0, end)
        tv.text = shown
        if (!chatMode) showCaption(shown, dim = false)
    }

    private fun finishStream() {
        val tv = streamTv ?: return
        streamTv = null
        uiHandler.removeCallbacks(streamTick)
        tv.text = streamFull
        if (!chatMode) showCaption(streamFull, dim = false)
        scheduleCaptionClear((3500L + streamFull.length * 25L).coerceAtMost(12000L))
    }

    private fun speakReply(text: String) {
        cancelIdleTimer()
        setOrbState(OrbState.SPEAKING)
        if (prefs.isTtsEnabled() && !prefs.isKillSwitchEnabled()) {
            voiceManager.speak(text)
            // TTS থেকে কোনো সাড়া না এলে অরব যেন আটকে না থাকে
            scheduleIdle((text.length * 150L).coerceIn(4000L, 60000L))
        } else {
            // ভয়েস বন্ধ থাকলেও উত্তর দেওয়ার সময় অরব নড়বে
            scheduleIdle((text.length * 45L).coerceIn(1200L, 7000L))
        }
    }

    private fun startVoiceInputWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        } else {
            cancelIdleTimer()
            voiceManager.stopSpeaking()
            voiceManager.startListening()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            voiceManager.startListening()
        }
    }

    // ---------- কমান্ড চালানো ----------

    private fun executeUserDirective(userCommand: String) {
        if (prefs.isKillSwitchEnabled()) {
            appendLog("[Blocked] Kill-Switch চালু আছে।")
            return
        }

        addMessage(userCommand, isUser = true)
        cancelIdleTimer()
        voiceManager.stopSpeaking()
        setOrbState(OrbState.THINKING)

        lifecycleScope.launch {
            val agent = AgentLoop(
                pm = packageManager,
                llm = llmClient,
                reply = { id, text -> JarvisNotificationService.replyTo(this@MainActivity, id, text) },
                askAccess = { type, target ->
                    gate.requestAccess(
                        activity = this@MainActivity,
                        hasExplicitUserDirective = true,
                        type = if (type == "FILE") PermissionGateManager.TargetType.FILE
                        else PermissionGateManager.TargetType.APP,
                        targetIdentifier = target
                    )
                },
                openPackage = { pkg ->
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        true
                    } else false
                },
                say = { text ->
                    addMessage(text, isUser = false, stream = true)
                    speakReply(text)
                },
                log = { line -> appendLog(line) },
                maxSteps = prefs.getMaxSteps(),
                confirmBeforeSend = prefs.isConfirmSendEnabled(),
                userName = prefs.getUserName()
            )
            val img = pendingImage
            pendingImage = null
            agent.run(userCommand, img)
        }
    }

    override fun onDestroy() {
        cancelIdleTimer()
        dockAnim?.cancel()
        uiHandler.removeCallbacks(streamTick)
        captionClear?.let { uiHandler.removeCallbacks(it) }
        voiceManager.shutdown()
        super.onDestroy()
    }
}
