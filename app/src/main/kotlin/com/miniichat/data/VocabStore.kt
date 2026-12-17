package com.miniichat.data

import android.content.Context
import com.miniichat.dictation.VocabEntry
import com.miniichat.dictation.VocabVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The user's vocabulary (filesDir/vocabulary/vocabulary.json) and the reference recordings
 * of its pronunciation variants (same folder).
 */
class VocabStore private constructor(context: Context) {
    companion object {
        @Volatile private var instance: VocabStore? = null
        fun get(context: Context): VocabStore =
            instance ?: synchronized(this) { instance ?: VocabStore(context).also { instance = it } }
    }

    val dir: File = File(context.applicationContext.filesDir, "vocabulary").apply { mkdirs() }
    private val file = File(dir, "vocabulary.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val mutex = Mutex()

    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<VocabEntry>> = _entries.asStateFlow()

    private fun load(): List<VocabEntry> = runCatching {
        if (file.exists()) json.decodeFromString(ListSerializer(VocabEntry.serializer()), file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private suspend fun write(list: List<VocabEntry>) = withContext(Dispatchers.IO) {
        val sorted = list.sortedBy { it.term.lowercase() }
        val tmp = File(dir, "vocabulary.json.tmp")
        tmp.writeText(json.encodeToString(ListSerializer(VocabEntry.serializer()), sorted))
        tmp.renameTo(file)
        _entries.value = sorted
    }

    fun audioFile(name: String) = File(dir, name)

    suspend fun upsert(e: VocabEntry) = mutex.withLock {
        val list = _entries.value.toMutableList()
        val i = list.indexOfFirst { it.id == e.id }
        if (i >= 0) list[i] = e else list.add(e)
        write(list)
    }

    suspend fun delete(id: String) = mutex.withLock {
        _entries.value.firstOrNull { it.id == id }?.variants?.forEach { v -> v.audioFile?.let { audioFile(it).delete() } }
        write(_entries.value.filterNot { it.id == id })
    }

    suspend fun addVariant(entryId: String, v: VocabVariant) = mutex.withLock {
        write(_entries.value.map { if (it.id == entryId) it.copy(variants = it.variants + v) else it })
    }

    suspend fun updateVariant(entryId: String, v: VocabVariant) = mutex.withLock {
        write(_entries.value.map { e ->
            if (e.id == entryId) e.copy(variants = e.variants.map { if (it.id == v.id) v else it }) else e
        })
    }

    suspend fun deleteVariant(entryId: String, variantId: String) = mutex.withLock {
        write(_entries.value.map { e ->
            if (e.id != entryId) e
            else {
                e.variants.firstOrNull { it.id == variantId }?.audioFile?.let { audioFile(it).delete() }
                e.copy(variants = e.variants.filterNot { it.id == variantId })
            }
        })
    }

    /** Add many terms at once (one per line, optional "term — description"). Returns how many were new. */
    suspend fun importLines(text: String): Int = mutex.withLock {
        val existing = _entries.value.map { it.term.lowercase() }.toMutableSet()
        val added = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
            val parts = line.split(Regex("\\s+[—–-]\\s+|\\t|;"), limit = 2)
            val term = parts[0].trim().trim(',')
            if (term.isEmpty() || !existing.add(term.lowercase())) null
            else VocabEntry(id = com.miniichat.util.newId(), term = term, description = parts.getOrNull(1)?.trim().orEmpty())
        }
        if (added.isNotEmpty()) write(_entries.value + added)
        added.size
    }
}
