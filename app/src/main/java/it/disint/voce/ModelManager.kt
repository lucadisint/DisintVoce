package it.disint.voce

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class EngineMode { AUTO, OFFLINE, ONLINE }

data class WhisperModelSpec(
    val id: String,
    val label: String,
    val sizeLabel: String,
    val fileName: String,
    val url: String
)

object ModelManager {
    private const val PREFS = "disint_voce_model_prefs"
    private const val KEY_LANG = "selected_lang"
    private const val KEY_ONLINE = "use_online_turbo"
    private const val KEY_ENGINE_MODE = "engine_mode_v2"
    private const val KEY_LAST_TEXT = "last_transcript_text"
    private const val KEY_LAST_META = "last_transcript_meta"
    private const val KEY_LAST_DURATION = "last_transcript_dur"
    private const val KEY_ONLINE_CONSENT = "online_privacy_consent_v1"

    const val PRIVACY_POLICY_URL = "https://www.disint.it/voce/privacy.html"

    // Modello Offline di riferimento unico: Alta qualità (Small Q5_1 ~181 MB)
    val OFFLINE_MODEL = WhisperModelSpec(
        id = "small_q5",
        label = "Alta qualità",
        sizeLabel = "181 MB",
        fileName = "ggml-small-q5_1.bin",
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
    )

    fun getSelectedModel(@Suppress("UNUSED_PARAMETER") ctx: Context): WhisperModelSpec = OFFLINE_MODEL

    fun getLanguage(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, "it") ?: "it"

    fun setLanguage(ctx: Context, lang: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LANG, lang).apply()
    }

    fun getEngineMode(ctx: Context): EngineMode {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ENGINE_MODE, null)
        if (raw != null) {
            return runCatching { EngineMode.valueOf(raw) }.getOrDefault(EngineMode.AUTO)
        }
        return EngineMode.AUTO
    }

    fun setEngineMode(ctx: Context, mode: EngineMode) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ENGINE_MODE, mode.name)
            .putBoolean(KEY_ONLINE, mode == EngineMode.ONLINE)
            .apply()
    }

    fun isOnlineTurbo(ctx: Context): Boolean = getEngineMode(ctx) == EngineMode.ONLINE

    fun setOnlineTurbo(ctx: Context, enabled: Boolean) {
        setEngineMode(ctx, if (enabled) EngineMode.ONLINE else EngineMode.OFFLINE)
    }

    fun getLastTranscript(ctx: Context): Triple<String, String, String> {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val txt = sp.getString(KEY_LAST_TEXT, "") ?: ""
        val meta = sp.getString(KEY_LAST_META, "") ?: ""
        val dur = sp.getString(KEY_LAST_DURATION, "") ?: ""
        return Triple(txt, meta, dur)
    }

    fun saveLastTranscript(ctx: Context, text: String, meta: String, durationLabel: String = "") {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_TEXT, text)
            .putString(KEY_LAST_META, meta)
            .putString(KEY_LAST_DURATION, durationLabel)
            .apply()
    }

    fun clearLastTranscript(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_LAST_TEXT)
            .remove(KEY_LAST_META)
            .remove(KEY_LAST_DURATION)
            .apply()
    }

    fun hasOnlineConsent(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ONLINE_CONSENT, false)

    fun setOnlineConsent(ctx: Context, granted: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ONLINE_CONSENT, granted)
            .apply()
    }

    fun modelFile(ctx: Context, spec: WhisperModelSpec = OFFLINE_MODEL): File {
        val dir = File(ctx.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, spec.fileName)
    }

    fun isModelReady(ctx: Context, spec: WhisperModelSpec = OFFLINE_MODEL): Boolean {
        val f = modelFile(ctx, spec)
        return f.exists() && f.length() > 100_000_000L
    }

    suspend fun downloadModel(
        ctx: Context,
        spec: WhisperModelSpec = OFFLINE_MODEL,
        onProgress: (percent: Int, mbDone: Int, mbTotal: Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val target = modelFile(ctx, spec)
        val tmp = File(target.parentFile, "${spec.fileName}.part")
        if (tmp.exists()) tmp.delete()

        val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "DisintVoce/1.4")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Errore download modello (HTTP ${conn.responseCode})")
            }
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct, (downloaded / (1024 * 1024)).toInt(), (total / (1024 * 1024)).toInt())
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                throw IllegalStateException("Impossibile salvare il modello scaricato")
            }
            target
        } finally {
            conn.disconnect()
        }
    }
}
