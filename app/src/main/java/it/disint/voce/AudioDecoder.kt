package it.disint.voce

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

object AudioDecoder {
    private const val TARGET_SAMPLE_RATE = 16000
    // Limite di sicurezza: max 30 minuti a 16 kHz mono (~28.8M float = ~115 MB)
    private const val MAX_OUTPUT_SAMPLES = TARGET_SAMPLE_RATE * 60 * 30

    /**
     * Decodifica qualsiasi audio supportato da Android (.opus/.ogg di WhatsApp, .m4a, .mp3, .aac, .wav)
     * in streaming direttamente in PCM 16kHz mono float [-1.0, 1.0] in RAM.
     * - Downmix mono + decimazione anti-aliasing (box-average per srcRate > 16kHz, es. 48kHz -> 16kHz)
     *   in streaming, evitando di allocare copie multiple del PCM grezzo in RAM.
     * - Non scrive nessun file permanente su disco.
     */
    suspend fun decodeToMono16k(ctx: Context, uri: Uri): FloatArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Impossibile aprire il file audio condiviso")

        try {
            extractor.setDataSource(pfd.fileDescriptor)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) {
                throw IllegalStateException("Nessuna traccia audio trovata nel file")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // Buffer float espandibile direttamente a 16kHz mono
            var outBufArr = FloatArray(TARGET_SAMPLE_RATE * 16)
            var outLen = 0

            fun appendOut(v: Float) {
                if (outLen >= MAX_OUTPUT_SAMPLES) return
                if (outLen == outBufArr.size) {
                    val nextCap = (outBufArr.size * 2).coerceAtMost(MAX_OUTPUT_SAMPLES)
                    outBufArr = outBufArr.copyOf(nextCap)
                }
                outBufArr[outLen++] = v
            }

            // Stato resampler streaming:
            // - se srcRate > 16kHz: accumulatore anti-aliasing (media di tutti i campioni nella finestra ratio)
            // - se srcRate < 16kHz: interpolazione lineare tra prevSample e sample corrente
            var accSum = 0.0
            var accWeight = 0.0
            var fracPos = 0.0
            var prevSample = 0f
            var hasPrev = false

            val bufferInfo = MediaCodec.BufferInfo()
            var scratch = ByteArray(16 * 1024)
            var inputDone = false
            var outputDone = false

            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(2_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 2_000)
                    when {
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                if (scratch.size < bufferInfo.size) {
                                    scratch = ByteArray(bufferInfo.size)
                                }
                                outBuf.get(scratch, 0, bufferInfo.size)

                                val totalShorts = bufferInfo.size / 2
                                val shortBuf = ByteBuffer.wrap(scratch, 0, totalShorts * 2)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()
                                val frames = totalShorts / channelCount

                                if (sampleRate == TARGET_SAMPLE_RATE) {
                                    for (i in 0 until frames) {
                                        val s = readMonoFrame(shortBuf, i, channelCount)
                                        appendOut(s)
                                    }
                                } else if (sampleRate > TARGET_SAMPLE_RATE) {
                                    // Box-average anti-aliasing streaming (es. 48kHz -> 16kHz = media 3 campioni)
                                    val ratio = sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                                    for (i in 0 until frames) {
                                        val s = readMonoFrame(shortBuf, i, channelCount).toDouble()
                                        val rem = ratio - accWeight
                                        if (rem > 1.0) {
                                            accSum += s
                                            accWeight += 1.0
                                        } else {
                                            accSum += s * rem
                                            appendOut((accSum / ratio).toFloat())
                                            val carry = 1.0 - rem
                                            accSum = s * carry
                                            accWeight = carry
                                        }
                                    }
                                } else {
                                    // Upsampling lineare (es. 8kHz -> 16kHz)
                                    val step = sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                                    for (i in 0 until frames) {
                                        val cur = readMonoFrame(shortBuf, i, channelCount)
                                        if (!hasPrev) {
                                            prevSample = cur
                                            hasPrev = true
                                            appendOut(cur)
                                        } else {
                                            while (fracPos < 1.0) {
                                                val interp = prevSample * (1.0 - fracPos) + cur * fracPos
                                                appendOut(interp.toFloat())
                                                fracPos += step
                                            }
                                            fracPos -= floor(fracPos)
                                            prevSample = cur
                                        }
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                    }
                }
            } finally {
                scratch.fill(0)
                try { codec.stop() } catch (_: Exception) {}
                try { codec.release() } catch (_: Exception) {}
            }

            if (outLen == outBufArr.size) outBufArr else outBufArr.copyOf(outLen)
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }
    }

    private fun readMonoFrame(shortBuf: java.nio.ShortBuffer, frameIdx: Int, channels: Int): Float {
        if (channels <= 1) {
            return shortBuf.get(frameIdx) / 32768.0f
        }
        var sum = 0f
        val base = frameIdx * channels
        for (ch in 0 until channels) {
            sum += shortBuf.get(base + ch) / 32768.0f
        }
        return sum / channels
    }
}
