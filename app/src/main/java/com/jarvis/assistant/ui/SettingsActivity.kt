package com.jarvis.assistant.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.ai.LlmClient
import com.jarvis.assistant.security.SecurePrefsManager
import com.jarvis.assistant.service.JarvisAccessibilityService

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: SecurePrefsManager
    private lateinit var apiListContainer: LinearLayout
    private lateinit var tvAccessibilityStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = SecurePrefsManager(this)

        val etNewApiKey = findViewById<EditText>(R.id.etNewApiKey)
        val etNewModelName = findViewById<EditText>(R.id.etNewModelName)
        val btnAddApi = findViewById<Button>(R.id.btnAddApi)
        val switchTts = findViewById<Switch>(R.id.switchTts)
        val switchKillSwitch = findViewById<Switch>(R.id.switchKillSwitch)
        apiListContainer = findViewById(R.id.apiListContainer)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<LinearLayout>(R.id.cardAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<LinearLayout>(R.id.cardNotification).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        switchTts.isChecked = prefs.isTtsEnabled()
        switchTts.setOnCheckedChangeListener { _, isChecked ->
            prefs.setTtsEnabled(isChecked)
        }

        switchKillSwitch.isChecked = prefs.isKillSwitchEnabled()
        switchKillSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.setKillSwitchEnabled(isChecked)
        }

        btnAddApi.setOnClickListener {
            val key = etNewApiKey.text.toString().trim()
            val model = etNewModelName.text.toString().trim()
            if (key.isEmpty()) {
                Toast.makeText(this, "API Key দিন (Model Name ঐচ্ছিক)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.addApiEntry(key, model)
            etNewApiKey.setText("")
            etNewModelName.setText("")
            refreshApiList()
            Toast.makeText(this, "Encrypted API যোগ হয়েছে!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnResetPermissions).setOnClickListener {
            prefs.resetAllPermissions()
            Toast.makeText(this, "সব অ্যাপ ও ফাইল পারমিশন রিসেট হয়েছে", Toast.LENGTH_SHORT).show()
        }

        refreshApiList()
    }

    override fun onResume() {
        super.onResume()
        if (JarvisAccessibilityService.instance != null) {
            tvAccessibilityStatus.text = "Active • Screen Context Reader"
            tvAccessibilityStatus.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            tvAccessibilityStatus.text = "Tap to enable Screen Context Reader"
            tvAccessibilityStatus.setTextColor(Color.parseColor("#38BDF8"))
        }
    }

    private fun refreshApiList() {
        apiListContainer.removeAllViews()
        val entries = prefs.getApiEntries()
        if (entries.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "কোনো API যোগ করা নেই।"
                setTextColor(Color.parseColor("#64748B"))
                textSize = 13f
            }
            apiListContainer.addView(emptyTv)
            return
        }

        entries.forEachIndexed { index, entry ->
            val (provider, _) = LlmClient.detectEndpoint(entry.apiKey)
            val maskedKey = if (entry.apiKey.length > 8) {
                "${entry.apiKey.take(5)}••••${entry.apiKey.takeLast(3)}"
            } else {
                "••••••"
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#1E293B"))
                setPadding(24, 18, 18, 18)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.bottomMargin = 14
                layoutParams = params
            }

            val infoTv = TextView(this).apply {
                text = "#${index + 1} $provider • ${entry.modelName.ifBlank { "Auto" }}\nKey: $maskedKey"
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val delBtn = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#F87171"))
                textSize = 18f
                setPadding(20, 8, 20, 8)
                setOnClickListener {
                    prefs.removeApiEntry(entry.id)
                    refreshApiList()
                }
            }

            row.addView(infoTv)
            row.addView(delBtn)
            apiListContainer.addView(row)
        }
    }
}
