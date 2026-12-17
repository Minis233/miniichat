package com.miniichat.llm

/** Called from native code for every generated piece (UTF-8 bytes); return false to stop. */
interface TokenListener {
    fun onToken(bytes: ByteArray): Boolean
}

/** JNI bindings of llm-local/src/main/cpp/llama_jni.cpp. */
object LlamaLib {
    /** arm64 with dot product + FP16 (Snapdragon 855 / 2019 and newer): what libllama_jni.so is built for. */
    val cpuSupported: Boolean by lazy {
        android.os.Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") && com.miniichat.whisper.WhisperLib.cpuSupportsV82()
    }

    val loadError: Throwable? by lazy {
        if (!cpuSupported) UnsupportedOperationException("This CPU is not supported for on-device models (needs 64-bit ARMv8.2 with dot product)")
        else runCatching { System.loadLibrary("llama_jni") }.exceptionOrNull()
    }
    val isAvailable: Boolean get() = loadError == null

    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    external fun nativeFree(handle: Long)
    external fun nativeContextSize(handle: Long): Int
    /** UTF-8 prompt formatted with the model's chat template, or null if it has none. */
    external fun nativeApplyTemplate(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>): ByteArray?
    external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    external fun nativeAbort()
    /** 0 = done, 1 = context full, 2 = aborted, < 0 = error */
    external fun nativeGenerate(handle: Long, prompt: ByteArray, maxTokens: Int, temperature: Float, topP: Float,
                                seed: Int, listener: TokenListener): Int
    external fun nativeSystemInfo(): String
}
