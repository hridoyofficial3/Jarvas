package com.jarvis.assistant.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

data class ApiEntry(
    val id: String,
    val apiKey: String,
    val modelName: String
)

class SecurePrefsManager(context: Context) {

    private val sharedPreferences: SharedPreferences

    init {
        sharedPreferences = try {
            createEncrypted(context)
        } catch (e: Exception) {
            // Keystore/ডেটা করাপ্ট হলে পুরনো ফাইল মুছে নতুন করে বানানো হবে (ক্র্যাশ এড়াতে)
            try {
                context.deleteSharedPreferences("jarvis_secure_vault_v2")
                createEncrypted(context)
            } catch (e2: Exception) {
                context.getSharedPreferences("jarvis_fallback_prefs", Context.MODE_PRIVATE)
            }
        }
    }

    private fun createEncrypted(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            "jarvis_secure_vault_v2",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun getApiEntries(): List<ApiEntry> {
        val raw = sharedPreferences.getString("api_entries_json", "[]") ?: "[]"
        val list = mutableListOf<ApiEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ApiEntry(
                        id = obj.optString("id", System.nanoTime().toString()),
                        apiKey = obj.getString("apiKey"),
                        modelName = obj.getString("modelName")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun addApiEntry(apiKey: String, modelName: String) {
        val current = getApiEntries().toMutableList()
        current.add(
            ApiEntry(
                id = System.currentTimeMillis().toString(),
                apiKey = apiKey.trim(),
                modelName = modelName.trim()
            )
        )
        saveApiEntries(current)
    }

    fun removeApiEntry(id: String) {
        val updated = getApiEntries().filterNot { it.id == id }
        saveApiEntries(updated)
    }

    private fun saveApiEntries(entries: List<ApiEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            val obj = JSONObject().apply {
                put("id", entry.id)
                put("apiKey", entry.apiKey)
                put("modelName", entry.modelName)
            }
            arr.put(obj)
        }
        sharedPreferences.edit().putString("api_entries_json", arr.toString()).apply()
    }

    // TTS / Voice Output
    fun setTtsEnabled(enabled: Boolean) {
        sharedPreferences.edit().putBoolean("tts_enabled", enabled).apply()
    }

    fun isTtsEnabled(): Boolean = sharedPreferences.getBoolean("tts_enabled", true)

    fun isVoiceEnabled(): Boolean = isTtsEnabled()

    // Emergency Kill-Switch
    fun setKillSwitchEnabled(enabled: Boolean) {
        sharedPreferences.edit().putBoolean("kill_switch", enabled).apply()
    }

    fun isKillSwitchEnabled(): Boolean = sharedPreferences.getBoolean("kill_switch", false)

    // Permission Gate Management
    fun isTargetAuthorized(key: String): Boolean =
        sharedPreferences.getBoolean("perm_$key", false)

    fun authorizeTargetPermanently(key: String) {
        sharedPreferences.edit().putBoolean("perm_$key", true).apply()
    }

    fun resetAllPermissions() {
        val editor = sharedPreferences.edit()
        for (k in sharedPreferences.all.keys) {
            if (k.startsWith("perm_")) {
                editor.remove(k)
            }
        }
        editor.apply()
    }
}
