package com.miniichat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.data.AppSettings
import com.miniichat.llm.LlamaLib
import com.miniichat.llm.LocalLlm
import com.miniichat.llm.LocalModels
import com.miniichat.util.AttachmentLoader
import com.miniichat.whisper.WhisperModelManager
import kotlinx.coroutines.launch

/** Settings → On-device models: GGUF language models that run on the phone (llama.cpp). */
@Composable
fun LocalModelsScreen(
    settings: AppSettings,
    manager: WhisperModelManager,
    onBack: () -> Unit,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onUseModel: (String) -> Unit,
    onUnload: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed by manager.installed.collectAsState()
    val downloads by manager.downloads.collectAsState()
    val status by LocalLlm.status.collectAsState()
    val ramGb = remember {
        val mi = android.app.ActivityManager.MemoryInfo()
        ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(mi)
        Math.round(mi.totalMem / 1_000_000_000.0).toInt()
    }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val (name, _) = AttachmentLoader.queryNameSize(ctx.contentResolver, uri)
            runCatching { manager.import(uri, name) }.onFailure {
                android.widget.Toast.makeText(ctx, it.message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .padding(WindowInsets.statusBars.asPaddingValues())) {
        SettingsTopBar(title = stringResource(R.string.local_models), onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.local_models_hint), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!LlamaLib.cpuSupported) {
                Text(stringResource(R.string.local_models_unsupported), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.local_models_ram, ramGb), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onUnload) { Text(stringResource(R.string.local_models_unload)) }
                }
            }

            SectionHeader(stringResource(R.string.local_models_catalog))
            val customFiles = installed.filter { f -> LocalModels.catalog.none { it.fileName == f } }
            (LocalModels.catalog.map { it.fileName } + customFiles).forEach { file ->
                val model = LocalModels.byFile(file)
                val dl = downloads[file]
                val isInstalled = file in installed
                SectionCard {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(model?.label ?: file, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    listOfNotNull(
                                        model?.let { "${it.sizeMb} MB" },
                                        model?.let { stringResource(R.string.local_models_needs_ram, it.minRamGb) },
                                        model?.note
                                    ).joinToString(" · ").ifBlank { file },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (model != null && model.minRamGb > ramGb) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            when {
                                isInstalled -> IconButton(onClick = { manager.delete(file) }) {
                                    Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                                }
                                dl != null && dl.error == null -> IconButton(onClick = { manager.cancel(file) }) {
                                    Icon(Icons.Default.Close, stringResource(R.string.cancel))
                                }
                                model != null -> IconButton(enabled = LlamaLib.cpuSupported, onClick = {
                                    manager.clearError(file); manager.download(file, model.url)
                                }) { Icon(Icons.Default.Download, "download") }
                            }
                        }
                        if (dl != null && dl.error == null) {
                            LinearProgressIndicator(progress = { dl.fraction }, modifier = Modifier.fillMaxWidth())
                            Text("${dl.bytes / 1_000_000} / ${if (dl.total > 0) dl.total / 1_000_000 else "?"} MB",
                                style = MaterialTheme.typography.labelSmall)
                        }
                        dl?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (isInstalled) {
                            Row {
                                TextButton(onClick = { onUseModel(file) }) { Text(stringResource(R.string.local_models_use_chat)) }
                                TextButton(onClick = { onChange { it.copy(organizeEngine = "local", organizeLocalModel = file) } }) {
                                    Text(if (settings.organizeEngine == "local" && settings.organizeLocalModel == file)
                                        "✓ " + stringResource(R.string.local_models_use_organize)
                                    else stringResource(R.string.local_models_use_organize))
                                }
                            }
                        }
                    }
                }
            }
            TextButton(onClick = { importModel.launch("*/*") }, enabled = LlamaLib.cpuSupported) {
                Text(stringResource(R.string.local_models_import))
            }

            SectionHeader(stringResource(R.string.local_models_settings))
            SectionCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(stringResource(R.string.local_models_context), style = MaterialTheme.typography.labelLarge)
                    ChoiceRow(listOf(2048, 4096, 8192, 16384), settings.localContextSize) { v -> onChange { it.copy(localContextSize = v) } }
                    Text(stringResource(R.string.local_models_context_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.local_models_max_tokens), style = MaterialTheme.typography.labelLarge)
                    ChoiceRow(listOf(512, 1024, 1536, 2048, 4096), settings.localMaxTokens) { v -> onChange { it.copy(localMaxTokens = v) } }
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.local_models_threads), style = MaterialTheme.typography.labelLarge)
                    ChoiceRow(listOf(0, 2, 4, 6, 8), settings.localThreads, label = { if (it == 0) "Auto" else "$it" }) { v ->
                        onChange { it.copy(localThreads = v) }
                    }
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun ChoiceRow(options: List<Int>, selected: Int, label: (Int) -> String = { "$it" }, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { v ->
            androidx.compose.material3.FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(label(v)) })
        }
    }
    Spacer(Modifier.width(0.dp))
}
