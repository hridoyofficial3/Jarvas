package com.jarvis.assistant.ui

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.R
import com.jarvis.assistant.ai.LlmClient
import com.jarvis.assistant.security.SecurePrefsManager
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisNotificationService
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: SecurePrefsManager
    private lateinit var apiListContainer: LinearLayout
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvNotificationStatus: TextView
    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvBadge: TextView
    private lateinit var tvStatApi: TextView
    private lateinit var tvStatPerm: TextView
    private lateinit var tvStatSteps: TextView
    private lateinit var tvRate: TextView
    private lateinit var tvPitch: TextView

    private var testTts: TextToSpeech? = null
    private var testTtsReady = false

    private val green = Color.parseColor("#4ADE80")
    private val cyan = Color.parseColor("#38BDF8")
    private val muted = Color.parseColor("#94A3B8")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = SecurePrefsManager(this)

        apiListContainer = findViewById(R.id.apiListContainer)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvNotificationStatus = findViewById(R.id.tvNotificationStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvBadge = findViewById(R.id.tvBadgeActive)
        tvStatApi = findViewById(R.id.tvStatApi)
        tvStatPerm = findViewById(R.id.tvStatPerm)
        tvStatSteps = findViewById(R.id.tvStatSteps)
        tvRate = findViewById(R.id.tvRate)
        tvPitch = findViewById(R.id.tvPitch)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        setupPermissionCards()
        setupApiSection()
        setupAgentSection()
        setupVoiceSection()
        setupAutomationSection()
        setupPersonalSection()
        setupSecuritySection()

        refreshApiList()
        refreshSummary()
    }

    // ───────────────────────── অনুমতি ─────────────────────────
    private fun setupPermissionCards() {
        findViewById<LinearLayout>(R.id.cardAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<LinearLayout>(R.id.cardNotification).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<LinearLayout>(R.id.cardOverlay).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }

    // ───────────────────────── API ─────────────────────────
    private fun setupApiSection() {
        val etKey = findViewById<EditText>(R.id.etNewApiKey)
        val etModel = findViewById<EditText>(R.id.etNewModelName)

        findViewById<Button>(R.id.btnAddApi).setOnClickListener {
            val key = etKey.text.toString().trim()
            val model = etModel.text.toString().trim()
            if (key.isEmpty()) {
                toast("API Key দিন (Model Name ঐচ্ছিক)")
                return@setOnClickListener
            }
            prefs.addApiEntry(key, model)
            etKey.setText("")
            etModel.setText("")
            refreshApiList()
            refreshSummary()
            toast("Encrypted API যোগ হয়েছে!")
        }

        val btnTest = findViewById<Button>(R.id.btnTestApi)
        btnTest.setOnClickListener {
            if (prefs.getApiEntries().isEmpty()) {
                toast("আগে একটি API Key যোগ করুন")
                return@setOnClickListener
            }
            btnTest.isEnabled = false
            btnTest.text = "পরীক্ষা চলছে…"
            lifecycleScope.launch {
                val result = try {
                    LlmClient(prefs).decideAction(
                        userCommand = "শুধু একটি ছোট বাক্যে হ্যালো বলো।",
                        screenContext = "",
                        recentNotifications = "",
                        keepHistory = false
                    ).reply
                } catch (e: Exception) {
                    "ব্যর্থ: ${e.message}"
                }
                btnTest.isEnabled = true
                btnTest.text = "সংযোগ পরীক্ষা করুন"
                toast(result.take(200), long = true)
            }
        }
    }

    // ───────────────────────── এজেন্ট ─────────────────────────
    private fun setupAgentSection() {
        val steps = listOf(5, 10, 15, 20)
        buildChips(
            findViewById(R.id.chipsSteps),
            steps.map { "$it ধাপ" to it.toString() },
            prefs.getMaxSteps().toString()
        ) { value ->
            prefs.setMaxSteps(value.toInt())
            refreshSummary()
        }

        findViewById<Switch>(R.id.switchConfirmSend).apply {
            isChecked = prefs.isConfirmSendEnabled()
            setOnCheckedChangeListener { _, c -> prefs.setConfirmSendEnabled(c) }
        }
    }

    // ───────────────────────── কণ্ঠ ─────────────────────────
    private fun setupVoiceSection() {
        findViewById<Switch>(R.id.switchTts).apply {
            isChecked = prefs.isTtsEnabled()
            setOnCheckedChangeListener { _, c -> prefs.setTtsEnabled(c) }
        }

        buildChips(
            findViewById(R.id.chipsTtsLang),
            listOf("বাংলা" to "bn", "English" to "en", "हिन्दी" to "hi"),
            prefs.getTtsLang()
        ) { prefs.setTtsLang(it) }

        buildChips(
            findViewById(R.id.chipsSttLang),
            listOf("বাংলা" to "bn-BD", "English" to "en-US", "हिन्दी" to "hi-IN"),
            prefs.getSttLang()
        ) { prefs.setSttLang(it) }

        // 0..15 -> 0.5x..2.0x
        val sbRate = findViewById<SeekBar>(R.id.sbRate)
        val sbPitch = findViewById<SeekBar>(R.id.sbPitch)
        sbRate.progress = ((prefs.getSpeechRate() - 0.5f) * 10f).toInt().coerceIn(0, 15)
        sbPitch.progress = ((prefs.getSpeechPitch() - 0.5f) * 10f).toInt().coerceIn(0, 15)
        tvRate.text = formatX(prefs.getSpeechRate())
        tvPitch.text = formatX(prefs.getSpeechPitch())

        sbRate.setOnSeekBarChangeListener(seekListener { v ->
            prefs.setSpeechRate(v); tvRate.text = formatX(v)
        })
        sbPitch.setOnSeekBarChangeListener(seekListener { v ->
            prefs.setSpeechPitch(v); tvPitch.text = formatX(v)
        })

        findViewById<Button>(R.id.btnTestVoice).setOnClickListener { speakSample() }
    }

    private fun seekListener(onValue: (Float) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onValue(0.5f + progress / 10f)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    private fun formatX(v: Float) = String.format(Locale.US, "%.1fx", v)

    private fun speakSample() {
        val sample = when (prefs.getTtsLang()) {
            "en" -> "Hello, I am Jarvis. How can I help you?"
            "hi" -> "नमस्ते, मैं जार्विस हूँ। मैं आपकी कैसे मदद कर सकता हूँ?"
            else -> "হ্যালো, আমি জার্ভিস। আপনাকে কীভাবে সাহায্য করতে পারি?"
        }
        val locale = when (prefs.getTtsLang()) {
            "en" -> Locale.US
            "hi" -> Locale("hi", "IN")
            else -> Locale("bn", "BD")
        }
        fun play() {
            testTts?.let {
                it.language = locale
                it.setSpeechRate(prefs.getSpeechRate())
                it.setPitch(prefs.getSpeechPitch())
                it.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "settings_test")
            }
        }
        if (testTts != null && testTtsReady) {
            play()
        } else {
            testTts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    testTtsReady = true
                    play()
                } else {
                    toast("এই ফোনে TTS চালু করা যায়নি")
                }
            }
        }
    }

    // ───────────────────────── স্বয়ংক্রিয়তা ─────────────────────────
    private fun setupAutomationSection() {
        findViewById<Switch>(R.id.switchAnnounce).apply {
            isChecked = prefs.isAnnounceEnabled()
            JarvisNotificationService.announceMode = isChecked
            setOnCheckedChangeListener { _, c ->
                prefs.setAnnounceEnabled(c)
                JarvisNotificationService.announceMode = c
            }
        }
        findViewById<Switch>(R.id.switchBusy).apply {
            isChecked = JarvisNotificationService.busyMode
            setOnCheckedChangeListener { _, c -> JarvisNotificationService.busyMode = c }
        }
    }

    // ───────────────────────── ব্যক্তিগতকরণ ─────────────────────────
    private fun setupPersonalSection() {
        findViewById<EditText>(R.id.etUserName).apply {
            setText(prefs.getUserName())
            doAfterTextChanged { prefs.setUserName(it?.toString().orEmpty()) }
        }
    }

    // ───────────────────────── নিরাপত্তা ─────────────────────────
    private fun setupSecuritySection() {
        findViewById<Switch>(R.id.switchKillSwitch).apply {
            isChecked = prefs.isKillSwitchEnabled()
            setOnCheckedChangeListener { _, c ->
                prefs.setKillSwitchEnabled(c)
                refreshSummary()
            }
        }

        findViewById<Button>(R.id.btnResetPermissions).setOnClickListener {
            prefs.resetAllPermissions()
            toast("সব অ্যাপ ও ফাইল পারমিশন রিসেট হয়েছে")
        }

        findViewById<Button>(R.id.btnResetSettings).setOnClickListener {
            prefs.resetPreferences()
            toast("সেটিংস ডিফল্টে ফিরেছে")
            recreate()
        }
    }

    // ───────────────────────── চিপ (সিলেক্টর) ─────────────────────────
    private fun buildChips(
        container: LinearLayout,
        options: List<Pair<String, String>>,
        selected: String,
        onSelect: (String) -> Unit
    ) {
        container.removeAllViews()
        val chips = mutableListOf<Pair<TextView, String>>()

        fun paint(current: String) {
            chips.forEach { (tv, value) ->
                val on = value == current
                tv.setBackgroundResource(if (on) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                tv.setTextColor(if (on) Color.parseColor("#67E8F9") else Color.parseColor("#CBD5E1"))
            }
        }

        options.forEachIndexed { i, (label, value) ->
            val tv = TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (i > 0) marginStart = dp(8)
                }
                setOnClickListener {
                    paint(value)
                    onSelect(value)
                }
            }
            chips.add(tv to value)
            container.addView(tv)
        }
        paint(selected)
    }

    // ───────────────────────── স্ট্যাটাস ও তালিকা ─────────────────────────
    override fun onResume() {
        super.onResume()

        val accOn = JarvisAccessibilityService.instance != null
        setStatus(tvAccessibilityStatus, accOn, "সক্রিয় • স্ক্রিন পড়তে পারে", "চালু করতে ট্যাপ করুন")

        val notifOn = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        setStatus(tvNotificationStatus, notifOn, "সক্রিয় • মেসেজ পড়তে ও উত্তর দিতে পারে", "চালু করতে ট্যাপ করুন")

        val overlayOn = Settings.canDrawOverlays(this)
        setStatus(tvOverlayStatus, overlayOn, "সক্রিয় • ভাসমান Jarvis চালু", "চালু করতে ট্যাপ করুন")

        val granted = listOf(accOn, notifOn, overlayOn).count { it }
        tvStatPerm.text = "$granted/3"
        tvStatPerm.setTextColor(if (granted == 3) green else Color.parseColor("#FBBF24"))
    }

    private fun setStatus(tv: TextView, on: Boolean, onText: String, offText: String) {
        tv.text = if (on) onText else offText
        tv.setTextColor(if (on) green else cyan)
    }

    private fun refreshSummary() {
        tvStatApi.text = prefs.getApiEntries().size.toString()
        tvStatSteps.text = prefs.getMaxSteps().toString()
        if (prefs.isKillSwitchEnabled()) {
            tvBadge.text = "● বন্ধ"
            tvBadge.setTextColor(Color.parseColor("#F87171"))
        } else {
            tvBadge.text = "● সক্রিয়"
            tvBadge.setTextColor(green)
        }
    }

    private fun refreshApiList() {
        apiListContainer.removeAllViews()
        val entries = prefs.getApiEntries()
        if (entries.isEmpty()) {
            apiListContainer.addView(TextView(this).apply {
                text = "কোনো API যোগ করা নেই।"
                setTextColor(Color.parseColor("#64748B"))
                textSize = 13f
            })
            return
        }

        entries.forEachIndexed { index, entry ->
            val (provider, _) = LlmClient.detectEndpoint(entry.apiKey)
            val maskedKey = if (entry.apiKey.length > 8) {
                "${entry.apiKey.take(5)}••••${entry.apiKey.takeLast(3)}"
            } else "••••••"

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_settings_input)
                setPadding(dp(14), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this).apply {
                text = "#${index + 1}  $provider"
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 14f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            })
            info.addView(TextView(this).apply {
                text = "${entry.modelName.ifBlank { "Auto" }} • $maskedKey"
                setTextColor(muted)
                textSize = 12f
            })

            val del = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#F87171"))
                textSize = 18f
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener {
                    prefs.removeApiEntry(entry.id)
                    refreshApiList()
                    refreshSummary()
                }
            }

            row.addView(info)
            row.addView(del)
            apiListContainer.addView(row)
        }
    }

    // ───────────────────────── সহায়ক ─────────────────────────
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        testTts?.stop()
        testTts?.shutdown()
        testTts = null
        super.onDestroy()
    }
}
