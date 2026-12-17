package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.templatesDataStore: DataStore<Preferences> by preferencesDataStore(name = "templates")

/**
 * User-editable document templates. Built-in templates the user never touched always come from
 * [DocTemplates.defaults] (so improvements reach them); edited ones are stored; deleted built-ins
 * are remembered so they don't come back.
 */
class TemplateStore(private val context: Context) {
    private val key = stringPreferencesKey("templates_json")
    private val deletedKey = stringPreferencesKey("deleted_builtins")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val templatesFlow: Flow<List<DocTemplate>> = context.templatesDataStore.data.map { prefs ->
        val stored = prefs[key]?.let {
            runCatching { json.decodeFromString(ListSerializer(DocTemplate.serializer()), it) }.getOrNull()
        }.orEmpty()
        val deleted = deleted(prefs)
        val defaults = DocTemplates.defaults().filter { d -> d.id !in deleted && stored.none { it.id == d.id } }
        defaults + stored
    }

    private fun deleted(prefs: Preferences): Set<String> = prefs[deletedKey]?.let {
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
    }.orEmpty().toSet()

    suspend fun snapshot(): List<DocTemplate> = templatesFlow.first()

    private suspend fun storedList(): List<DocTemplate> = context.templatesDataStore.data.first()[key]?.let {
        runCatching { json.decodeFromString(ListSerializer(DocTemplate.serializer()), it) }.getOrNull()
    }.orEmpty()

    suspend fun upsert(t: DocTemplate) {
        val list = storedList().toMutableList()
        val i = list.indexOfFirst { it.id == t.id }
        val v = t.copy(updatedAt = System.currentTimeMillis())
        if (i >= 0) list[i] = v else list.add(v)
        context.templatesDataStore.edit { it[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list) }
    }

    suspend fun delete(id: String) {
        val list = storedList().filterNot { it.id == id }
        context.templatesDataStore.edit { p ->
            p[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list)
            if (DocTemplates.defaults().any { it.id == id }) {
                p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) + id).toList())
            }
        }
    }

    /** Restore a built-in template to its shipped version (also un-deletes it). */
    suspend fun resetBuiltIn(id: String) {
        val list = storedList().filterNot { it.id == id }
        context.templatesDataStore.edit { p ->
            p[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list)
            p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) - id).toList())
        }
    }
}
