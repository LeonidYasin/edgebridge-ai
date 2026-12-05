package com.edgebridge.ai.engine.llamacpp

/**
 * JNI bridge contract for the secondary llama.cpp backend (`libedgebridge_llama.so`).
 * When the native library is compiled with NDK + llama.cpp sources, this bridge executes
 * GGUF models with CPU (ARM NEON/KleidiAI) and Vulkan/OpenCL GPU offload.
 */
object LlamaNativeBridge {

    private var loaded: Boolean = false
    private var loadError: String? = null

    init {
        try {
            System.loadLibrary("edgebridge_llama")
            loaded = true
        } catch (t: UnsatisfiedLinkError) {
            loaded = false
            loadError = t.message ?: "libedgebridge_llama.so not bundled in APK"
        }
    }

    fun isNativeAvailable(): Boolean = loaded

    fun unavailableReason(): String? = loadError

    interface StreamCallback {
        fun onToken(text: String)
        fun onCompleted(promptTokens: Int, completionTokens: Int, finishReason: String)
        fun onError(message: String)
    }

    external fun nativeLoadModel(
        modelPath: String,
        contextLength: Int,
        threads: Int,
        gpuLayers: Int,
    ): Long

    external fun nativeFreeModel(handle: Long)

    external fun nativeGenerateChat(
        handle: Long,
        promptJson: String,
        temperature: Float,
        topP: Float,
        topK: Int,
        maxTokens: Int,
        seed: Int,
        callback: StreamCallback,
    )

    external fun nativeCancel(handle: Long)

    external fun nativeComputeEmbedding(
        handle: Long,
        text: String,
        normalize: Boolean,
    ): FloatArray
}
