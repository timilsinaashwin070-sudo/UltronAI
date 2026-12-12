package com.ultron.ai

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class Store(c: Context) {
    private val p = EncryptedSharedPreferences.create(
        c, "ultron_secure",
        MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private fun g(k: String, d: String): String = p.getString(k, d) ?: d
    private fun s(k: String, v: String) { p.edit().putString(k, v).apply() }

    var apiKey: String
        get() = g("key", "")
        set(v) = s("key", v.trim())
    var model: String
        get() = g("model", "gemini-2.5-flash")
        set(v) = s("model", v)
    var lang: String
        get() = g("lang", "en-IN")
        set(v) = s("lang", v)
    var persona: String
        get() = g("persona", "")
        set(v) = s("persona", v)
    var memory: String
        get() = g("memory", "")
        set(v) = s("memory", v)
    var memoryOn: Boolean
        get() = p.getBoolean("memOn", true)
        set(v) { p.edit().putBoolean("memOn", v).apply() }
    var voiceReply: Boolean
        get() = p.getBoolean("voice", false)
        set(v) { p.edit().putBoolean("voice", v).apply() }

    fun loadHistory(): List<Pair<String, String>> = try {
        val a = JSONArray(g("hist", "[]"))
        List(a.length()) { a.getJSONArray(it).let { x -> x.getString(0) to x.getString(1) } }
    } catch (e: Exception) { emptyList() }

    fun saveHistory(h: List<Pair<String, String>>) {
        if (!memoryOn) return
        val a = JSONArray()
        h.takeLast(100).forEach { a.put(JSONArray().put(it.first).put(it.second)) }
        s("hist", a.toString())
    }
    fun clearHistory() { p.edit().remove("hist").apply() }
}

class Gemini(private val st: Store) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()

    fun stream(system: String, hist: List<Pair<String, String>>, search: Boolean = false, onToken: (String) -> Unit): Result<String> {
        if (st.apiKey.isBlank()) return Result.failure(Exception("API key missing. Settings me daalo."))
        try {
            val contents = JSONArray()
            hist.forEach { (r, t) ->
                contents.put(JSONObject().put("role", r).put("parts", JSONArray().put(JSONObject().put("text", t))))
            }
            val body = JSONObject().put("contents", contents)
            if (system.isNotBlank()) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/${st.model}:streamGenerateContent?alt=sse")
                .header("x-goog-api-key", st.apiKey)
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    val m = try { JSONObject(r.body?.string() ?: "").getJSONObject("error").getString("message") } catch (e: Exception) { "HTTP ${r.code}" }
                    return Result.failure(Exception("[${r.code}] $m"))
                }
                val sb = StringBuilder()
                val src = r.body!!.source()
                while (true) {
                    val line = src.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val parts = JSONObject(line.removePrefix("data:").trim()).optJSONArray("candidates")
                        ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (i in 0 until parts.length()) {
                        val tx = parts.getJSONObject(i).optString("text")
                        if (tx.isNotEmpty()) { sb.append(tx); onToken(tx) }
                    }
                }
                return Result.success(sb.toString())
            }
        } catch (e: Exception) {
            return Result.failure(Exception(e.message ?: "Network error"))
        }
    }
}

class Device(private val c: Context) {
    private fun go(i: Intent): Boolean = try { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(i); true } catch (e: Exception) { false }
    private fun pkg(p: String): Boolean = c.packageManager.getLaunchIntentForPackage(p)?.let { go(it) } ?: false

    fun youtube(q: String): Boolean {
        val u = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        return go(Intent(Intent.ACTION_VIEW, u).setPackage("com.google.android.youtube")) || go(Intent(Intent.ACTION_VIEW, u))
    }

    private fun flash(on: Boolean): String = try {
        val cm = c.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        cm.setTorchMode(id, on); if (on) "Flashlight ON." else "Flashlight OFF."
    } catch (e: Exception) { "Flashlight nahi chala: ${e.message}" }

    private fun vol(up: Boolean): String {
        val am = c.getSystemService(AudioManager::class.java)
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        return if (up) "Volume up." else "Volume down."
    }

    private fun byName(n: String): String? {
        val pm = c.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val hit = pm.queryIntentActivities(i, 0).firstOrNull { it.loadLabel(pm).toString().contains(n, true) } ?: return null
        return if (pkg(hit.activityInfo.packageName)) "${hit.loadLabel(pm)} khol diya." else null
    }

    fun handle(raw: String): String? {
        val t = raw.lowercase().replace(Regex("^(hey )?ultron[, ]*"), "").trim()
        return when {
            t == "open youtube" -> if (pkg("com.google.android.youtube")) "YouTube khul gaya." else "YouTube installed nahi hai."
            t.startsWith("play ") -> {
                val q = t.removePrefix("play ").trim().let { if (it == "music") "trending music" else it }
                if (youtube(q)) "YouTube me '$q' ke results khol diye. Official app autoplay allow nahi karta, video tap karo." else "YouTube nahi khula."
            }
            t.startsWith("youtube ") -> { youtube(t.removePrefix("youtube ")); "YouTube search khola." }
            t == "open chrome" -> if (pkg("com.android.chrome")) "Chrome khul gaya." else "Chrome nahi mila."
            t == "open whatsapp" -> if (pkg("com.whatsapp")) "WhatsApp khul gaya." else "WhatsApp nahi mila."
            t == "open settings" -> { go(Intent(Settings.ACTION_SETTINGS)); "Settings khul gayi." }
            t == "open camera" -> { go(Intent("android.media.action.STILL_IMAGE_CAMERA")); "Camera khul gaya." }
            t.startsWith("flashlight on") || t == "torch on" -> flash(true)
            t.startsWith("flashlight off") || t == "torch off" -> flash(false)
            t == "volume up" -> vol(true)
            t == "volume down" -> vol(false)
            t.startsWith("open ") -> byName(t.removePrefix("open ").trim()) ?: "Wo app nahi mila."
            else -> null
        }
    }
}

class Voice(ctx: Context) {
    private var ready = false
    private val tts: TextToSpeech = TextToSpeech(ctx) { ready = it == TextToSpeech.SUCCESS }
    fun speak(text: String, lang: String) {
        if (!ready) return
        val loc = Locale.forLanguageTag(lang)
        tts.language = loc
        tts.voices?.firstOrNull { it.locale == loc && it.name.contains("male", true) && !it.name.contains("female", true) }?.let { tts.voice = it }
        tts.speak(text.replace(Regex("[*#`]"), ""), TextToSpeech.QUEUE_FLUSH, null, "u")
    }
    fun stop() { tts.stop() }
}
