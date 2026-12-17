package com.miniichat.llm

import android.content.Context
import com.miniichat.api.ChatMessage
import com.miniichat.data.AppSettings
import com.miniichat.data.ProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Small language models running on the phone (llama.cpp). Shows up as the virtual provider
 * "On-device" whose models are the installed .gguf files, so assistants, templates and the
 * model picker work exactly as with a cloud provider. One model stays loaded between requests.
 */
object LocalLlm {
    const val PROVIDER_ID = "local-device"

    private lateinit var app: Context
    private val mutex = Mutex()
    private var handle = 0L
    private var loadedKey: String? = null

    /** Human readable state for the settings screen ("Loaded: …", "Generating 12 tok/s", …). */
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    fun init(context: Context) { if (!::app.isInitialized) app = context.applicationContext }

    val dir: File get() = File(app.filesDir, "llm").apply { mkdirs() }

    fun isLocalProvider(p: ProviderConfig) = p.id == PROVIDER_ID

    fun virtualProvider(installed: Collection<String>) = ProviderConfig(
        id = PROVIDER_ID, name = "On-device", baseUrl = "local://", apiKey = "",
        models = installed.sorted(), createdAt = 0
    )

    /** Free the model's memory (settings screen, low memory). */
    suspend fun unload() = mutex.withLock { freeLocked() }

    private fun freeLocked() {
        if (handle != 0L) LlamaLib.nativeFree(handle)
        handle = 0L
        loadedKey = null
        _status.value = ""
    }

    private fun ensureLoaded(file: File, nCtx: Int, threads: Int) {
        val key = "${file.absolutePath}|$nCtx|$threads"
        if (handle != 0L && loadedKey == key) return
        freeLocked()
        LlamaLib.loadError?.let { throw IllegalStateException(it.message ?: "On-device engine unavailable") }
        if (!file.exists()) throw IllegalStateException("Model not found: ${file.name}. Download it in Settings → On-device models.")
        _status.value = "Loading ${LocalModels.label(file.name)}…"
        val h = LlamaLib.nativeLoad(file.absolutePath, nCtx, threads)
        if (h == 0L) {
            _status.value = ""
            throw IllegalStateException("Could not load ${file.name} (not enough memory or unsupported model)")
        }
        handle = h
        loadedKey = key
        _status.value = "Loaded: ${LocalModels.label(file.name)}"
    }

    /** Format with the model's chat template, ChatML as fallback. */
    private fun format(h: Long, msgs: List<Pair<String, String>>): ByteArray {
        val roles = msgs.map { it.first.toByteArray() }.toTypedArray()
        val contents = msgs.map { it.second.toByteArray() }.toTypedArray()
        LlamaLib.nativeApplyTemplate(h, roles, contents)?.let { return it }
        return buildString {
            for ((r, c) in msgs) append("<|im_start|>").append(r).append('\n').append(c).append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }.toByteArray()
    }

    private fun toPairs(messages: List<ChatMessage>): List<Pair<String, String>> = messages.map { m ->
        val text = if (m.isMultipart()) {
            val t = m.parts!!.filter { it.type == "text" }.joinToString("\n") { it.text.orEmpty() }.ifBlank { m.content }
            val images = m.parts.count { it.type == "image_url" }
            if (images > 0) "$t\n\n[$images image(s) attached — the on-device model cannot see images]" else t
        } else m.content
        m.role to text
    }

    /**
     * Fit the conversation into the context: keep the system prompt and the latest message,
     * drop the oldest turns first. Throws if even that is too long.
     */
    private fun fitPrompt(h: Long, all: List<Pair<String, String>>, budget: Int): ByteArray {
        val system = all.filter { it.first == "system" }
        var rest = all.filter { it.first != "system" }
        while (true) {
            val prompt = format(h, system + rest)
            val n = LlamaLib.nativeCountTokens(h, prompt)
            if (n in 0..budget) return prompt
            if (rest.size <= 1) {
                throw IllegalStateException("Input too long for the on-device model ($n tokens, limit $budget). " +
                    "Increase the context size in Settings → On-device models, shorten the input, or use a cloud model.")
            }
            rest = rest.drop(if (rest.size >= 3) 2 else 1)
        }
    }

    /** Streams the reply; cancelling the collector stops generation. */
    fun chat(modelFile: String, messages: List<ChatMessage>, temperature: Float?, settings: AppSettings): Flow<String> = callbackFlow {
        val worker = launch(Dispatchers.IO) {
            mutex.withLock {
                val threads = settings.localThreads.takeIf { it > 0 } ?: com.miniichat.whisper.Transcriber.defaultThreads()
                ensureLoaded(File(dir, modelFile), settings.localContextSize.coerceIn(1024, 32768), threads)
                val h = handle
                val maxTokens = settings.localMaxTokens.coerceIn(128, 8192)
                val ctx = LlamaLib.nativeContextSize(h)
                val prompt = fitPrompt(h, toPairs(messages), (ctx - maxTokens).coerceAtLeast(256))
                val decoder = Utf8Stream()
                val job = coroutineContext[Job]
                val started = System.currentTimeMillis()
                var count = 0
                _status.value = "Generating with ${LocalModels.label(modelFile)}…"
                val rc = LlamaLib.nativeGenerate(h, prompt, maxTokens, temperature ?: 0.7f, 0.95f,
                    (System.nanoTime() and 0x7fffffff).toInt(), object : TokenListener {
                        override fun onToken(bytes: ByteArray): Boolean {
                            count++
                            val s = decoder.feed(bytes)
                            if (s.isNotEmpty()) trySend(s)
                            return job?.isActive != false
                        }
                    })
                decoder.flush().takeIf { it.isNotEmpty() }?.let { trySend(it) }
                val secs = (System.currentTimeMillis() - started) / 1000.0
                _status.value = "Loaded: ${LocalModels.label(modelFile)} · last reply %.1f tok/s".format(if (secs > 0) count / secs else 0.0)
                when {
                    rc == 1 -> trySend("\n\n[stopped: context full — increase the context size]")
                    rc < 0 -> throw IllegalStateException("On-device generation failed (code $rc)")
                }
            }
        }
        worker.invokeOnCompletion { e -> if (e == null) close() else close(e.takeIf { it !is kotlinx.coroutines.CancellationException }) }
        awaitClose {
            if (worker.isActive) {
                LlamaLib.nativeAbort()
                worker.cancel()
            }
        }
    }

    /** Incremental UTF-8 decoding: token pieces can end inside a multi-byte character. */
    private class Utf8Stream {
        private var pending = ByteArray(0)

        fun feed(bytes: ByteArray): String {
            val buf = pending + bytes
            val cut = completePrefix(buf)
            pending = buf.copyOfRange(cut, buf.size)
            return String(buf, 0, cut, Charsets.UTF_8)
        }

        fun flush(): String = String(pending, Charsets.UTF_8).also { pending = ByteArray(0) }

        /** Length of the longest prefix that doesn't end in an incomplete sequence. */
        private fun completePrefix(b: ByteArray): Int {
            val n = b.size
            for (back in 1..minOf(3, n)) {
                val c = b[n - back].toInt() and 0xff
                if (c and 0xC0 == 0x80) continue          // continuation byte: look further back
                val len = when {
                    c and 0x80 == 0 -> 1
                    c and 0xE0 == 0xC0 -> 2
                    c and 0xF0 == 0xE0 -> 3
                    c and 0xF8 == 0xF0 -> 4
                    else -> 1
                }
                return if (len > back) n - back else n
            }
            return n
        }
    }
}
