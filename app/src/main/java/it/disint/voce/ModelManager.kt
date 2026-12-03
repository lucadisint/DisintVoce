package it.disint.voce

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class WhisperModelSpec(
    val id: String,
    val label: String,
    val sizeLabel: String,
    val fileName: String,
    val url: String
)

object ModelManager {
    private const val PREFS = "disint_voce_model_prefs"
    private const val KEY_MODEL = "selected_model"
    private const val KEY_LANG = "selected_lang"
    private const val KEY_ONLINE = "use_online_turbo"
    private const val KEY_LAST_TEXT = "last_transcript_text"
    private const val KEY_LAST_META = "last_transcript_meta"

    val MODELS = listOf(
        WhisperModelSpec(
            id = "tiny_q5",
            label = "Turbo (Istantaneo)",
            sizeLabel = "~31 MB",
            fileName = "ggml-tiny-q5_1.bin",
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin"
        ),
        WhisperModelSpec(
            id = "base_q5",
            label = "Veloce (Consigliato)",
            sizeLabel = "~57 MB",
            fileName = "ggml-base-q5_1.bin",
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
        ),
        WhisperModelSpec(
            id = "small_q5",
            label = "Alta qualità",
            sizeLabel = "~181 MB",
            fileName = "ggml-small-q5_1.bin",
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
        )
    )

    fun getSelectedModel(ctx: Context): WhisperModelSpec {
        val id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODEL, "base_q5")
        return MODELS.firstOrNull { it.id == id } ?: MODELS[1]
    }

    fun setSelectedModel(ctx: Context, id: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MODEL, id).apply()
    }

    fun getLanguage(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, "it") ?: "it"

    fun setLanguage(ctx: Context, lang: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LANG, lang).apply()
    }

    fun isOnlineTurbo(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ONLINE, false)

    fun setOnlineTurbo(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ONLINE, enabled).apply()
    }

    // Mantiene SOLO l'ultima trascrizione finché l'utente non la cancella esplicitamente
    fun getLastTranscript(ctx: Context): Pair<String, String> {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val txt = sp.getString(KEY_LAST_TEXT, "") ?: ""
        val meta = sp.getString(KEY_LAST_META, "") ?: ""
        return txt to meta
    }

    fun saveLastTranscript(ctx: Context, text: String, meta: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_TEXT, text)
            .putString(KEY_LAST_META, meta)
            .apply()
    }

    fun clearLastTranscript(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_LAST_TEXT)
            .remove(KEY_LAST_META)
            .apply()
    }

    fun modelFile(ctx: Context, spec: WhisperModelSpec): File {
        val dir = File(ctx.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, spec.fileName)
    }

    fun isModelReady(ctx: Context, spec: WhisperModelSpec = getSelectedModel(ctx)): Boolean {
        val f = modelFile(ctx, spec)
        return f.exists() && f.length() > 15_000_000L
    }

    suspend fun downloadModel(
        ctx: Context,
        spec: WhisperModelSpec,
        onProgress: (percent: Int, mbDone: Int, mbTotal: Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val target = modelFile(ctx, spec)
        val tmp = File(target.parentFile, "${spec.fileName}.part")
        if (tmp.exists()) tmp.delete()

        val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "DisintVoce/1.1")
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
