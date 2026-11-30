package it.disint.voce

object WhisperNative {
    init {
        System.loadLibrary("disint_whisper")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctxPtr: Long)
    external fun transcribe(ctxPtr: Long, numThreads: Int, language: String, audioData: FloatArray): String
}
