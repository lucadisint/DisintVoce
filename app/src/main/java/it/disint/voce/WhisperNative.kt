package it.disint.voce

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class TimedWord(
    val startChar: Int,
    val endChar: Int,
    val startMs: Long,
    val endMs: Long
)

data class TimedSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class OfflineTranscriptionResult(
    val text: String,
    val segments: List<TimedSegment>,
    val words: List<Triple<String, Long, Long>> = emptyList()
)

interface WhisperProgressCallback {
    fun onProgress(percent: Int)
    fun onSegmentBytes(utf8: ByteArray)
}

object WhisperNative {
    init {
        System.loadLibrary("disint_whisper")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctxPtr: Long)
    external fun requestAbort()
    external fun transcribeTimedUtf8(
        ctxPtr: Long,
        numThreads: Int,
        language: String,
        audioData: FloatArray,
        callback: WhisperProgressCallback?
    ): ByteArray
}

object WhisperEngine {
    private val mutex = Mutex()
    @Volatile
    private var ctxPtr: Long = 0L
    @Volatile
    private var loadedPath: String? = null

    fun requestAbort() {
        try {
            WhisperNative.requestAbort()
        } catch (_: Exception) {}
    }

    suspend fun ensureLoaded(modelPath: String): Long = mutex.withLock {
        if (ctxPtr != 0L && loadedPath == modelPath) {
            return@withLock ctxPtr
        }
        if (ctxPtr != 0L) {
            WhisperNative.freeContext(ctxPtr)
            ctxPtr = 0L
            loadedPath = null
        }
        val ptr = WhisperNative.initContext(modelPath)
        if (ptr != 0L) {
            ctxPtr = ptr
            loadedPath = modelPath
        }
        ptr
    }

    suspend fun transcribeTimed(
        modelPath: String,
        numThreads: Int,
        language: String,
        audioData: FloatArray,
        callback: WhisperProgressCallback?
    ): OfflineTranscriptionResult = mutex.withLock {
        if (ctxPtr == 0L || loadedPath != modelPath) {
            if (ctxPtr != 0L) {
                WhisperNative.freeContext(ctxPtr)
                ctxPtr = 0L
                loadedPath = null
            }
            val ptr = WhisperNative.initContext(modelPath)
            if (ptr == 0L) {
                throw IllegalStateException("Impossibile caricare il modello Whisper")
            }
            ctxPtr = ptr
            loadedPath = modelPath
        }
        val rawBytes = WhisperNative.transcribeTimedUtf8(ctxPtr, numThreads, language, audioData, callback)
        if (rawBytes.isEmpty()) {
            return@withLock OfflineTranscriptionResult("", emptyList(), emptyList())
        }
        val payload = String(rawBytes, Charsets.UTF_8)
        rawBytes.fill(0)

        val segments = mutableListOf<TimedSegment>()
        val words = mutableListOf<Triple<String, Long, Long>>()
        val fullText = StringBuilder()
        for (line in payload.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('\t', limit = 4)
            if (parts.size == 4) {
                val kind = parts[0]
                val t0 = parts[1].toLongOrNull() ?: 0L
                val t1 = (parts[2].toLongOrNull() ?: t0).coerceAtLeast(t0)
                val body = parts[3].trim()
                if (body.isEmpty()) continue
                if (kind == "S") {
                    segments.add(TimedSegment(t0, t1, body))
                    if (fullText.isNotEmpty()) fullText.append(' ')
                    fullText.append(body)
                } else if (kind == "W") {
                    words.add(Triple(body, t0, t1))
                }
            }
        }
        OfflineTranscriptionResult(fullText.toString(), segments, words)
    }

    fun isLoaded(modelPath: String): Boolean = ctxPtr != 0L && loadedPath == modelPath
}

/**
 * Costruisce una timeline parola-per-parola reale per la modalità Karaoke:
 * - Allinea i token temporizzati al testo tramite ricerca fuzzy (gestisce apostrofi italiani come
 *   "l'ho", "un'altra", "c'è" e punteggiatura senza mai andare fuori sincronia!)
 * - Usa timestamp reali per parola (da Whisper Offline token_timestamps o Online verbose_json)
 * - Ripiega sui segmenti reali o sulla distribuzione proporzionale solo se non ci sono timestamp.
 */
object KaraokeTimeline {
    private val wordRegex = Regex("\\S+")

    private fun normToken(s: String): String = buildString(s.length) {
        for (ch in s) {
            if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
        }
    }

    fun fromWords(text: String, rawWords: List<Triple<String, Long, Long>>, totalDurationMs: Long): List<TimedWord> {
        if (text.isBlank()) return emptyList()
        val matches = wordRegex.findAll(text).toList()
        if (matches.isEmpty()) return emptyList()
        if (rawWords.isEmpty()) return proportional(text, 0L, totalDurationMs.coerceAtLeast(1000L))

        val out = ArrayList<TimedWord>(matches.size)
        var rawIdx = 0
        val nRaw = rawWords.size

        for (i in matches.indices) {
            val m = matches[i]
            val startChar = m.range.first
            val endChar = m.range.last + 1
            val targetNorm = normToken(m.value)

            var matchedStartMs = -1L
            var matchedEndMs = -1L

            if (targetNorm.isNotEmpty() && rawIdx < nRaw) {
                // Cerca il primo token corrispondente entro una piccola finestra in avanti (max 4 token)
                var foundAt = -1
                val limit = (rawIdx + 4).coerceAtMost(nRaw)
                for (k in rawIdx until limit) {
                    val rn = normToken(rawWords[k].first)
                    if (rn.isEmpty()) continue
                    if (rn == targetNorm || targetNorm.startsWith(rn) || rn.startsWith(targetNorm)) {
                        foundAt = k
                        break
                    }
                }

                if (foundAt >= 0) {
                    rawIdx = foundAt
                    matchedStartMs = rawWords[rawIdx].second
                    matchedEndMs = rawWords[rawIdx].third
                    var accNorm = normToken(rawWords[rawIdx].first)
                    rawIdx++

                    // Se una parola italiana con apostrofo ("l'ho", "un'altra", "c'è") è stata spezzata
                    // in 2-3 token dal tokenizer, assorbe i token successivi che la completano!
                    while (rawIdx < nRaw && accNorm.length < targetNorm.length && targetNorm.startsWith(accNorm)) {
                        val nextNorm = normToken(rawWords[rawIdx].first)
                        if (nextNorm.isEmpty()) {
                            rawIdx++
                            continue
                        }
                        if (targetNorm.startsWith(accNorm + nextNorm)) {
                            accNorm += nextNorm
                            matchedEndMs = rawWords[rawIdx].third.coerceAtLeast(matchedEndMs)
                            rawIdx++
                        } else {
                            break
                        }
                    }
                } else {
                    // Fallback locale senza perdere sincronia: usa il token corrente e avanza di 1
                    matchedStartMs = rawWords[rawIdx].second
                    matchedEndMs = rawWords[rawIdx].third
                    rawIdx++
                }
            }

            if (matchedStartMs < 0L) {
                val prevEnd = out.lastOrNull()?.endMs ?: 0L
                val rem = (matches.size - i).coerceAtLeast(1)
                val span = ((totalDurationMs - prevEnd).coerceAtLeast(rem * 80L)) / rem
                matchedStartMs = prevEnd
                matchedEndMs = prevEnd + span
            }

            // Garantisce monotonia temporale senza salti indietro
            val prevStart = out.lastOrNull()?.startMs ?: 0L
            val sMs = matchedStartMs.coerceAtLeast(prevStart)
            val eMs = matchedEndMs.coerceAtLeast(sMs + 40L)
            out.add(TimedWord(startChar, endChar, sMs, eMs))
        }

        return out
    }

    fun fromSegments(text: String, segments: List<TimedSegment>, totalDurationMs: Long): List<TimedWord> {
        if (text.isBlank()) return emptyList()
        if (segments.isEmpty()) return proportional(text, 0L, totalDurationMs.coerceAtLeast(1000L))

        val out = mutableListOf<TimedWord>()
        var cursor = 0
        for (seg in segments) {
            val idx = text.indexOf(seg.text, startIndex = cursor)
            val baseOffset = if (idx >= 0) idx else cursor
            val segEnd = (baseOffset + seg.text.length).coerceAtMost(text.length)
            cursor = segEnd
            val segDuration = (seg.endMs - seg.startMs).coerceAtLeast(150L)
            val matches = wordRegex.findAll(seg.text).toList()
            if (matches.isEmpty()) continue
            val totalChars = matches.sumOf { it.value.length.coerceAtLeast(2) }.coerceAtLeast(1)
            var accChars = 0
            for (m in matches) {
                val wLen = m.value.length.coerceAtLeast(2)
                val wStart = seg.startMs + (segDuration * accChars) / totalChars
                accChars += wLen
                val wEnd = (seg.startMs + (segDuration * accChars) / totalChars).coerceAtLeast(wStart + 50L)
                out.add(
                    TimedWord(
                        startChar = (baseOffset + m.range.first).coerceAtMost(text.length),
                        endChar = (baseOffset + m.range.last + 1).coerceAtMost(text.length),
                        startMs = wStart,
                        endMs = wEnd
                    )
                )
            }
        }
        return if (out.isNotEmpty()) out else proportional(text, 0L, totalDurationMs.coerceAtLeast(1000L))
    }

    fun proportional(text: String, startMs: Long, endMs: Long): List<TimedWord> {
        val matches = wordRegex.findAll(text).toList()
        if (matches.isEmpty()) return emptyList()
        val span = (endMs - startMs).coerceAtLeast(1000L)
        val totalChars = matches.sumOf { it.value.length.coerceAtLeast(2) }.coerceAtLeast(1)
        var acc = 0
        return matches.map { m ->
            val wLen = m.value.length.coerceAtLeast(2)
            val s = startMs + (span * acc) / totalChars
            acc += wLen
            val e = (startMs + (span * acc) / totalChars).coerceAtLeast(s + 50L)
            TimedWord(m.range.first, m.range.last + 1, s, e)
        }
    }
}
