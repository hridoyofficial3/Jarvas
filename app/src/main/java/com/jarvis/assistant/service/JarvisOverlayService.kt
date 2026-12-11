package com.jarvis.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.jarvis.assistant.ai.AgentLoop
import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager
import ai.picovoice.porcupine.PorcupineManagerCallback
import com.jarvis.assistant.R
import com.jarvis.assistant.ai.LlmClient
import com.jarvis.assistant.security.SecurePrefsManager
import com.jarvis.assistant.ui.JarvisOrbView
import com.jarvis.assistant.ui.OrbState
import com.jarvis.assistant.voice.VoiceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ব্যাকগ্রাউন্ডে সবসময় শোনে।
 * "জারভিস" বললে উপরে ভাসা orb চালু হয়; "বাই" বললে orb বন্ধ হয়।
 * অন্য অ্যাপের ওপরে থাকে, তাই কোনো অ্যাপের কাজ আটকায় না (স্পর্শও পাস হয়)।
 */
class JarvisOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "jarvis_background"
        private const val NOTIF_ID = 4101
        private val WAKE_WORDS = listOf("জারভিস", "জার্ভিস", "জারবিস", "jarvis")
        private val BYE_WORDS = listOf("বাই", "bye", "অফ হও", "অফ হয়ে যাও")

        @Volatile var running = false

        // অ্যাপ খোলা থাকলে এটা true; তখন ব্যাকগ্রাউন্ড সার্ভিস শোনে না (একটাই recognizer চলে)
        @Volatile var appInForeground = false
        @Volatile private var current: JarvisOverlayService? = null

        fun setAppForeground(foreground: Boolean) {
            appInForeground = foreground
            current?.onForegroundChanged(foreground)
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, JarvisOverlayService::class.java))
        }
    }

    private lateinit var prefs: SecurePrefsManager
    private lateinit var voice: VoiceManager
    private lateinit var llm: LlmClient
    private lateinit var wm: WindowManager
    private lateinit var orb: JarvisOrbView
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private var overlayShown = false
    private var porcupine: PorcupineManager? = null
    private var busy = false

    private val restartListening = Runnable { listenNow() }

    /** একবারে একটাই mic ব্যবহার: ডাকের জন্য Porcupine, কথোপকথনের জন্য speech recognizer */
    private fun listenNow() {
        if (!running || busy || appInForeground) return
        val p = porcupine
        if (p == null || overlayShown) {
            try { p?.stop() } catch (_: Exception) {}
            voice.startListening()
        } else {
            voice.cancelListening()
            try { p.start() } catch (e: Exception) { Log.e("Jarvis", "Porcupine start ব্যর্থ", e) }
        }
    }

    private fun initWakeWord() {
        val key = getString(R.string.picovoice_access_key).trim()
        if (key.isEmpty() || key.startsWith("PASTE_")) {
            Log.w("Jarvis", "Picovoice key নেই, সাধারণ শোনা ব্যবহার হচ্ছে")
            return
        }
        try {
            porcupine = PorcupineManager.Builder()
                .setAccessKey(key)
                .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
                .setSensitivity(0.7f)
                .build(applicationContext, PorcupineManagerCallback { _ ->
                    handler.post { onWakeWord() }
                })
        } catch (e: Exception) {
            Log.e("Jarvis", "Porcupine তৈরি হয়নি", e)
            porcupine = null
        }
    }

    private fun onWakeWord() {
        if (!running || busy || overlayShown) return
        showOverlay()
        say("জি, বলুন")
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        current = this
        prefs = SecurePrefsManager(applicationContext)
        llm = LlmClient(prefs)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        orb = JarvisOrbView(this)

        startInForeground()

        initWakeWord()
        voice = VoiceManager(
            context = this,
            prefs = prefs,
            onSpeechResult = { text -> handleSpeech(text) },
            onListeningStateChanged = { listening ->
                if (!listening && running) handler.postDelayed(restartListening, 3000L)
            }
        )
        handler.postDelayed(restartListening, 800L)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        current = null
        handler.removeCallbacksAndMessages(null)
        try { porcupine?.delete() } catch (_: Exception) {}
        porcupine = null
        hideOverlay()
        voice.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Jarvis Background", NotificationManager.IMPORTANCE_MIN)
            )
        }
        val notif: Notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setContentTitle("Jarvis")
            .setContentText("জারভিস বলার জন্য অপেক্ষা করছে")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun handleSpeech(raw: String) {
        val text = raw.lowercase()

        if (!overlayShown) {
            if (WAKE_WORDS.any { text.contains(it) }) {
                showOverlay()
                say("জি, বলুন")
            }
            return
        }

        if (BYE_WORDS.any { text.contains(it) }) {
            say("ঠিক আছে, বাই")
            hideOverlay()
            return
        }

        busy = true
        orb.setState(OrbState.THINKING)
        scope.launch {
            val agent = AgentLoop(
                pm = packageManager,
                llm = llm,
                askAccess = { _, _ ->
                    say("এই কাজের জন্য Jarvis অ্যাপ খুলে একবার অনুমতি দিন।")
                    false
                },
                openPackage = { pkg ->
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        true
                    } else false
                },
                reply = { id, msg -> com.jarvis.assistant.service.JarvisNotificationService.replyTo(this@JarvisOverlayService, id, msg) },
                say = { say(it) },
                log = { Log.d("Jarvis", it) },
                maxSteps = prefs.getMaxSteps(),
                confirmBeforeSend = prefs.isConfirmSendEnabled(),
                userName = prefs.getUserName()
            )
            agent.run(raw)
            busy = false
            if (overlayShown) orb.setState(OrbState.LISTENING)
            handler.postDelayed(restartListening, 1500L)
        }
    }

    private fun say(text: String) {
        orb.setState(OrbState.SPEAKING)
        // কথা বলার সময় নিজের কথা শোনা বন্ধ
        handler.removeCallbacks(restartListening)
        voice.cancelListening()
        voice.speak(text)
        handler.postDelayed(restartListening, maxOf(2000L, text.length * 110L))
    }

    private fun onForegroundChanged(foreground: Boolean) {
        if (foreground) {
            handler.removeCallbacks(restartListening)
            try { porcupine?.stop() } catch (_: Exception) {}
            voice.cancelListening()
        } else if (running && !busy) {
            handler.postDelayed(restartListening, 1500L)
        }
    }

    private fun showOverlay() {
        if (overlayShown) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (180 * resources.displayMetrics.density).toInt(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = (36 * resources.displayMetrics.density).toInt()
        }
        wm.addView(orb, params)
        overlayShown = true
        orb.setState(OrbState.LISTENING)
    }

    private fun hideOverlay() {
        if (!overlayShown) return
        try {
            wm.removeView(orb)
        } catch (_: Exception) {
        }
        overlayShown = false
    }
}
