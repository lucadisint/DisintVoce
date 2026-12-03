package it.disint.voce

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface WhisperProgressCallback {
    fun onProgress(percent: Int)
    fun onSegment(text: String)
}

object WhisperNative {
    init {
        System.loadLibrary("disint_whisper")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctxPtr: Long)
    external fun requestAbort()
    external fun transcribe(
        ctxPtr: Long,
        numThreads: Int,
        language: String,
        audioData: FloatArray,
        callback: WhisperProgressCallback?
    ): String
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

    suspend fun transcribe(
        modelPath: String,
        numThreads: Int,
        language: String,
        audioData: FloatArray,
        callback: WhisperProgressCallback?
    ): String = mutex.withLock {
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
        WhisperNative.transcribe(ctxPtr, numThreads, language, audioData, callback)
    }

    fun isLoaded(modelPath: String): Boolean = ctxPtr != 0L && loadedPath == modelPath
}
