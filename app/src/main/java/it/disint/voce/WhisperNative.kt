package it.disint.voce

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
    external fun transcribe(
        ctxPtr: Long,
        numThreads: Int,
        language: String,
        audioData: FloatArray,
        callback: WhisperProgressCallback?
    ): String
}
