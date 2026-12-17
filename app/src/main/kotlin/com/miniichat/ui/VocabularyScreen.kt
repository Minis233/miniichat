package com.miniichat.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.miniichat.R
import com.miniichat.audio.ClipRecorder
import com.miniichat.dictation.VocabEntry
import com.miniichat.dictation.VocabVariant
import com.miniichat.util.newId
import com.miniichat.whisper.WhisperModels
import kotlinx.coroutines.launch
import java.io.File

/**
 * Settings → Vocabulary: terms the user often says (names, jargon, abbreviations). They bias
 * Whisper, repair transcripts and are listed for the AI. Each term can have pronunciation
 * variants recorded in several languages; Whisper transcribes each recording, and what it
 * "heard" becomes a known mis-recognition that is replaced by the correct term later.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VocabularyScreen(
    entries: List<VocabEntry>,
    audioDir: File,
    hasSpeechModel: Boolean,
    defaultLanguage: String,
    onBack: () -> Unit,
    onUpsert: (VocabEntry) -> Unit,
    onDelete: (String) -> Unit,
    onImport: (String) -> Unit,
    onUpdateVariant: (String, VocabVariant) -> Unit,
    onDeleteVariant: (String, String) -> Unit,
    onRecorded: (entryId: String, language: String, wav: File, onDone: (String?) -> Unit) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<VocabEntry?>(null) }
    var importing by remember { mutableStateOf(false) }
    var recordFor by remember { mutableStateOf<VocabEntry?>(null) }
    var typedVariantFor by remember { mutableStateOf<VocabEntry?>(null) }
    val playback = rememberAudioPlayback()
    val ctx = LocalContext.current

    val visible = remember(entries, query) {
        if (query.isBlank()) entries
        else entries.filter { e -> e.term.contains(query, true) || e.variants.any { it.heardAs.contains(query, true) } }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .padding(WindowInsets.statusBars.asPaddingValues())) {
        SettingsTopBar(title = stringResource(R.string.vocabulary), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(stringResource(R.string.vocabulary_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!hasSpeechModel) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.vocabulary_no_model), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { editing = VocabEntry(id = newId(), term = "") }) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.vocabulary_add))
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { importing = true }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.vocabulary_import))
                    }
                }
                if (entries.size > 8) {
                    OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.search)) })
                }
            }
            items(visible, key = { it.id }) { e ->
                SectionCard {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(e.term, style = MaterialTheme.typography.titleMedium)
                                if (e.description.isNotBlank()) Text(e.description, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { editing = e }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                            IconButton(onClick = { onDelete(e.id) }) {
                                Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        if (e.variants.isNotEmpty()) {
                            Text(stringResource(R.string.vocabulary_heard_as), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                e.variants.forEach { v ->
                                    VariantChip(v, playing = v.audioFile != null && playback.playingUri == audioUri(audioDir, v),
                                        onPlay = v.audioFile?.let { { playback.toggle(ctx, audioUri(audioDir, v)) } },
                                        onDelete = { onDeleteVariant(e.id, v.id) })
                                }
                            }
                        }
                        Row {
                            TextButton(enabled = hasSpeechModel, onClick = { recordFor = e }) {
                                Icon(Icons.Default.Mic, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.vocabulary_record))
                            }
                            TextButton(onClick = { typedVariantFor = e }) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.vocabulary_add_variant))
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }

    editing?.let { e ->
        var term by remember(e.id) { mutableStateOf(e.term) }
        var desc by remember(e.id) { mutableStateOf(e.description) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.term.isBlank()) stringResource(R.string.vocabulary_add) else e.term) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(term, { term = it }, singleLine = true, label = { Text(stringResource(R.string.vocabulary_term)) })
                    OutlinedTextField(desc, { desc = it }, label = { Text(stringResource(R.string.vocabulary_description)) })
                }
            },
            confirmButton = {
                TextButton(enabled = term.isNotBlank(), onClick = {
                    onUpsert(e.copy(term = term.trim(), description = desc.trim())); editing = null
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (importing) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text(stringResource(R.string.vocabulary_import)) },
            text = {
                Column {
                    Text(stringResource(R.string.vocabulary_import_hint), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(text, { text = it }, minLines = 6, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { onImport(text); importing = false }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { importing = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    typedVariantFor?.let { e ->
        var text by remember(e.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { typedVariantFor = null },
            title = { Text(e.term) },
            text = {
                Column {
                    Text(stringResource(R.string.vocabulary_typed_hint), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = {
                    onUpsert(e.copy(variants = e.variants + VocabVariant(id = newId(), heardAs = text.trim())))
                    typedVariantFor = null
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { typedVariantFor = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    recordFor?.let { e ->
        RecordVariantDialog(
            entry = e, audioDir = audioDir,
            defaultLanguage = defaultLanguage.takeIf { it != "auto" } ?: "de",
            onRecorded = onRecorded,
            onDismiss = { recordFor = null }
        )
    }
}

private fun audioUri(dir: File, v: VocabVariant) = android.net.Uri.fromFile(File(dir, v.audioFile ?: "")).toString()

@Composable
private fun VariantChip(v: VocabVariant, playing: Boolean, onPlay: (() -> Unit)?, onDelete: () -> Unit) {
    Row(
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (v.language.isNotBlank()) {
            Text(v.language.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(4.dp))
        }
        Text(v.heardAs.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall)
        if (onPlay != null) {
            Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onPlay), contentAlignment = Alignment.Center) {
                Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(16.dp))
            }
        }
        Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onDelete), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Close, stringResource(R.string.delete), Modifier.size(14.dp))
        }
    }
}

/** Pick a language, record the term (≤ 10 s), let Whisper transcribe it, show what it heard. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordVariantDialog(
    entry: VocabEntry,
    audioDir: File,
    defaultLanguage: String,
    onRecorded: (String, String, File, (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var language by remember { mutableStateOf(defaultLanguage) }
    val recorder = remember { ClipRecorder() }
    val level by recorder.level.collectAsState()
    var phase by remember { mutableStateOf("idle") }       // idle | recording | transcribing | done
    var result by remember { mutableStateOf<String?>(null) }
    var count by remember { mutableStateOf(0) }

    fun start() {
        val f = File(audioDir, "v_${System.currentTimeMillis()}.wav")
        phase = "recording"
        scope.launch {
            val ms = runCatching { recorder.record(f) }.getOrElse {
                android.widget.Toast.makeText(ctx, it.message, android.widget.Toast.LENGTH_LONG).show(); 0L
            }
            if (ms < 300) { f.delete(); phase = "idle"; return@launch }
            phase = "transcribing"
            onRecorded(entry.id, language, f) { heard -> result = heard; count++; phase = "done" }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) start() else android.widget.Toast.makeText(ctx, ctx.getString(R.string.mic_permission_denied),
            android.widget.Toast.LENGTH_LONG).show()
    }

    AlertDialog(
        onDismissRequest = { if (phase != "recording" && phase != "transcribing") onDismiss() },
        title = { Text(stringResource(R.string.vocabulary_record_title, entry.term)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.vocabulary_record_hint), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WhisperModels.languages.filter { it.first != "auto" }.take(10).forEach { (code, label) ->
                        FilterChip(selected = language == code, onClick = { language = code }, label = { Text(label) },
                            enabled = phase == "idle" || phase == "done")
                    }
                }
                when (phase) {
                    "recording" -> {
                        Text(stringResource(R.string.vocabulary_say_it, entry.term), style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
                    }
                    "transcribing" -> {
                        Text(stringResource(R.string.transcribing), style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    "done" -> Text(
                        if (result != null) stringResource(R.string.vocabulary_heard_result, result!!)
                        else stringResource(R.string.vocabulary_heard_nothing),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (count > 0) Text(stringResource(R.string.vocabulary_recorded_count, count),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            when (phase) {
                "recording" -> Button(onClick = { recorder.requestStop() }) {
                    Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.stop))
                }
                "transcribing" -> {}
                else -> Button(onClick = {
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                }) {
                    Icon(Icons.Default.Mic, null); Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (count == 0) R.string.vocabulary_start_recording else R.string.vocabulary_record_another))
                }
            }
        },
        dismissButton = {
            if (phase != "recording" && phase != "transcribing") TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        }
    )
}
