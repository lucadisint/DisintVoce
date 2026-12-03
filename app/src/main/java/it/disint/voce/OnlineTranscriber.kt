package it.disint.voce

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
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
    val kbUploaded: Int
)

object OnlineTranscriber {
    private const val ENDPOINT = "https://www.disint.it/voce/api.php"
    private const val APP_TOKEN = "DisintVoce-v13-k9p2m7"
    private const val MAX_BYTES = 20 * 1024 * 1024

    suspend fun readRawAudio(ctx: Context, uri: Uri): RawAudio = withContext(Dispatchers.IO) {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
            val raw = input.readBytes()
            if (raw.isEmpty()) throw IllegalStateException("File audio vuoto")
            if (raw.size > MAX_BYTES) throw IllegalStateException("Audio troppo grande (> 20 MB)")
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
            setRequestProperty("User-Agent", "DisintVoce/1.3 (Android)")
            setRequestProperty("X-Disint-Token", APP_TOKEN)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        try {
            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"lang\"\r\n\r\n")
                out.writeBytes("$lang\r\n")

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

            OnlineResult(
                text = j.optString("text", "").trim(),
                serverMs = j.optInt("ms", 0),
                kbUploaded = (bytes.size / 1024).coerceAtLeast(1)
            )
        } finally {
            conn.disconnect()
        }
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
