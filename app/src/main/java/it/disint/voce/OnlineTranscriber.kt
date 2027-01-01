package it.disint.voce

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class RawAudio(
    val bytes: ByteArray,
    val ext: String
) {
    fun wipe() {
        bytes.fill(0)
    }
}

data class OnlineResult(
    val text: String,
    val serverMs: Int,
    val kbUploaded: Int,
    val words: List<Triple<String, Long, Long>> = emptyList(),
    val durationMs: Long = 0L
)

object OnlineTranscriber {
    private const val ENDPOINT = "https://www.disint.it/voce/api.php"
    private const val APP_TOKEN = "DisintVoce-v13-k9p2m7"
    private const val USER_AGENT = "DisintVoce/1.9 (Android)"
    private const val MAX_BYTES = 20 * 1024 * 1024
    const val MAX_SUMMARY_CHARS = 12_000

    suspend fun readRawAudio(ctx: Context, uri: Uri): RawAudio = withContext(Dispatchers.IO) {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream(64 * 1024)
            val buf = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_BYTES) {
                    buf.fill(0)
                    throw IllegalStateException("Audio troppo grande (> 20 MB)")
                }
                out.write(buf, 0, n)
            }
            buf.fill(0)
            val raw = out.toByteArray()
            if (raw.isEmpty()) throw IllegalStateException("File audio vuoto")
            raw
        } ?: throw IllegalStateException("Impossibile leggere il file audio")
        val ext = detectExtension(ctx, uri, bytes)
        RawAudio(bytes, ext)
    }

    suspend fun transcribeRaw(raw: RawAudio, lang: String): OnlineResult = withContext(Dispatchers.IO) {
        val bytes = raw.bytes
        if (bytes.isEmpty()) throw IllegalStateException("File audio vuoto")
        if (bytes.size > MAX_BYTES) throw IllegalStateException("Audio troppo grande (> 20 MB)")

        val ext = raw.ext
        val mime = when (ext) {
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            else -> "audio/ogg"
        }

        val boundary = "----DisintVoce${UUID.randomUUID().toString().replace("-", "")}"
        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            connectTimeout = 10_000
            readTimeout = 45_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-Disint-Token", APP_TOKEN)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        try {
            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"lang\"\r\n\r\n")
                out.writeBytes("$lang\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"timestamps\"\r\n\r\n")
                out.writeBytes("1\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"audio\"; filename=\"voice.$ext\"\r\n")
                out.writeBytes("Content-Type: $mime\r\n\r\n")
                out.write(bytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(body).optString("error").ifBlank { "HTTP $code" }
                } catch (_: Exception) {
                    "HTTP $code"
                }
                throw IllegalStateException(errMsg)
            }

            val j = JSONObject(body)
            if (!j.optBoolean("ok", false)) {
                throw IllegalStateException(j.optString("error", "Risposta non valida dal server"))
            }

            val wordsList = mutableListOf<Triple<String, Long, Long>>()
            val wordsArr = j.optJSONArray("words")
            if (wordsArr != null) {
                for (i in 0 until wordsArr.length()) {
                    val item = wordsArr.optJSONArray(i)
                    if (item != null && item.length() >= 3) {
                        val w = item.optString(0, "").trim()
                        val sMs = item.optLong(1, 0L)
                        val eMs = item.optLong(2, sMs + 50L)
                        if (w.isNotEmpty()) wordsList.add(Triple(w, sMs, eMs))
                    }
                }
            }

            OnlineResult(
                text = j.optString("text", "").trim(),
                serverMs = j.optInt("ms", 0),
                kbUploaded = (bytes.size / 1024).coerceAtLeast(1),
                words = wordsList,
                durationMs = j.optLong("duration_ms", 0L)
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun summarizeText(text: String, lang: String): String = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.length < 40) throw IllegalStateException("Testo troppo breve per un riassunto")

        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            connectTimeout = 10_000
            readTimeout = 25_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-Disint-Token", APP_TOKEN)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        }

        try {
            val form = "action=summarize&details=1" +
                "&lang=" + URLEncoder.encode(lang, "UTF-8") +
                "&text=" + URLEncoder.encode(clean.take(MAX_SUMMARY_CHARS), "UTF-8")
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val j = JSONObject(body)
            if (!j.optBoolean("ok", false)) {
                throw IllegalStateException(j.optString("error", "Errore riassunto"))
            }
            j.optString("summary", "").trim().ifBlank {
                throw IllegalStateException("Riassunto vuoto")
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Riassunto estrattivo 100% locale (fallback istantaneo se offline o senza consenso Online):
     * seleziona le frasi più informative (numeri, orari, date, domande, verbi chiave).
     */
    fun localExtractiveSummary(text: String): String {
        val sentences = text
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.length >= 12 }
        if (sentences.size <= 3) {
            return sentences.joinToString("\n") { "• $it" }.ifBlank { "• $text" }
        }
        val keyHints = Regex(
            "\\b(\\d+|oggi|domani|dopodomani|lunedì|martedì|mercoledì|giovedì|venerdì|sabato|domenica|alle|ore|euro|€|appuntamento|ricorda|importante|chiama|manda|porta|compr|pag|conferm|orario|indirizzo)\\b",
            RegexOption.IGNORE_CASE
        )
        val scored = sentences.mapIndexed { idx, s ->
            var score = 0
            if (idx == 0) score += 2
            if (idx == sentences.lastIndex) score += 1
            if (s.contains('?')) score += 2
            score += keyHints.findAll(s).count() * 3
            if (s.length in 35..160) score += 1
            Triple(idx, score, s)
        }
        val top = scored.sortedByDescending { it.second }
            .take(4)
            .sortedBy { it.first }
            .map { "• ${it.third}" }
        return top.joinToString("\n")
    }

    private fun detectExtension(ctx: Context, uri: Uri, bytes: ByteArray): String {
        if (bytes.size >= 12) {
            if (bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
                bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()
            ) return "ogg"
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
            ) return "wav"
            if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
            ) return "m4a"
            if (bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()
            ) return "flac"
            if ((bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) ||
                (bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0)
            ) return "mp3"
        }
        val mime = ctx.contentResolver.getType(uri)?.lowercase().orEmpty()
        return when {
            mime.contains("ogg") || mime.contains("opus") -> "ogg"
            mime.contains("mp4") || mime.contains("m4a") -> "m4a"
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("wav") -> "wav"
            mime.contains("aac") -> "aac"
            mime.contains("webm") -> "webm"
            else -> "ogg"
        }
    }
}
