package com.example.moesaivoice

/**
 * JNI facade for the bundled HY-MT C++ inference engine.
 * Model files must be GGUF files supported by the selected hymt.cpp revision.
 */
class HyMtNative {
    companion object {
        init {
            System.loadLibrary("moesai_hymt")
        }
    }

    external fun nativeLoad(modelPath: String, threads: Int = 0): Long
    external fun nativeTranslate(handle: Long, source: String, targetLanguage: String = "Japanese"): String
    external fun nativeRelease(handle: Long)
}
