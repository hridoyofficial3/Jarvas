package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.assistant.security.SecurePrefsManager
import java.util.Locale

class VoiceManager(
    private val context: Context,
    private val prefs: SecurePrefsManager,
    private val onSpeechResult: (String) -> Unit,
    private val onRmsChanged: ((Float) -> Unit)? = null,
    private val onListeningStateChanged: ((Boolean) -> Unit)? = null,
    private val onSpeakingStateChanged: ((Boolean) -> Unit)? = null,
    private val onSpeakingRange: ((start: Int, end: Int) -> Unit)? = null
) {
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("bn", "BD")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(true)
                    }

                    // প্রতিটি শব্দ বলার মুহূর্তে ডাকা হয় (API 26+): স্ট্রিমিং টেক্সট ও অরব স্পন্দন এর সঙ্গে মেলে
                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        onSpeakingRange?.invoke(start, end)
                    }

                    override fun onDone(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(false)
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        onSpeakingStateChanged?.invoke(false)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        onSpeakingStateChanged?.invoke(false)
                    }
                })
            }
        }
    }

    fun speak(text: String) {
        if (prefs.isKillSwitchEnabled() || !prefs.isVoiceEnabled()) return
        tts?.let {
            // সেটিংসে বদলানো ভাষা/গতি/সুর প্রতিবার প্রয়োগ হয়
            it.language = when (prefs.getTtsLang()) {
                "en" -> Locale.US
                "hi" -> Locale("hi", "IN")
                else -> Locale("bn", "BD")
            }
            it.setSpeechRate(prefs.getSpeechRate())
            it.setPitch(prefs.getSpeechPitch())
            it.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_tts")
        }
    }

    fun stopSpeaking() {
        tts?.stop()
    }

    fun startListening() {
        if (prefs.isKillSwitchEnabled()) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return

        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    onListeningStateChanged?.invoke(true)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    onRmsChanged?.invoke(rmsdB)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    onListeningStateChanged?.invoke(false)
                }
                override fun onError(error: Int) {
                    onListeningStateChanged?.invoke(false)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onResults(results: Bundle?) {
                    onListeningStateChanged?.invoke(false)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()
                    if (!text.isNullOrBlank()) onSpeechResult(text)
                }
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.getSttLang())
        }
        speechRecognizer?.startListening(intent)
    }

    /** শোনা বন্ধ করে; অন্য কোনো recognizer চালু হওয়ার আগে এটা ডাকতে হবে */
    fun cancelListening() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        speechRecognizer?.destroy()
    }
}
