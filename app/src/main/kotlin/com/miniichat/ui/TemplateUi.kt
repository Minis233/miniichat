package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.DocTemplate
import com.miniichat.data.DocTemplates
import com.miniichat.util.newId

/** One selectable row: icon, name, description, check mark. */
@Composable
fun TemplateRow(icon: String, name: String, description: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, fontSize = 22.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
            if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodySmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/** Bottom sheet: which document should the model write? */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatePickerSheet(
    templates: List<DocTemplate>,
    selectedId: String,
    onPick: (String) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp)) {
            Text(stringResource(R.string.template_pick_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.template_pick_hint), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TemplateRow("💬", stringResource(R.string.template_none), stringResource(R.string.template_none_hint),
                    selectedId.isBlank()) { onPick(DocTemplates.NONE); onDismiss() }
                templates.forEach { t ->
                    TemplateRow(t.icon, t.name, t.description, t.id == selectedId) { onPick(t.id); onDismiss() }
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { onDismiss(); onManage() }) {
                Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.template_manage))
            }
        }
    }
}

/** Settings → Document templates: view, edit, duplicate, create, delete, reset. */
@Composable
fun TemplatesScreen(
    templates: List<DocTemplate>,
    onBack: () -> Unit,
    onUpsert: (DocTemplate) -> Unit,
    onDelete: (String) -> Unit,
    onReset: (String) -> Unit
) {
    var editing by remember { mutableStateOf<DocTemplate?>(null) }
    var confirmDelete by remember { mutableStateOf<DocTemplate?>(null) }
    val defaults = remember { DocTemplates.defaults().associateBy { it.id } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .padding(WindowInsets.statusBars.asPaddingValues())) {
        SettingsTopBar(title = stringResource(R.string.templates), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(stringResource(R.string.templates_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(templates, key = { it.id }) { t ->
                SectionCard {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t.icon, fontSize = 22.sp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.name, style = MaterialTheme.typography.titleMedium)
                                Text(t.description, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Row {
                            TextButton(onClick = { editing = t }) { Text(stringResource(R.string.edit)) }
                            TextButton(onClick = {
                                editing = t.copy(id = newId(), name = t.name + " (2)", builtIn = false)
                            }) { Text(stringResource(R.string.template_duplicate)) }
                            if (t.id in defaults && t.copy(updatedAt = 0) != defaults[t.id]?.copy(updatedAt = 0)) {
                                IconButton(onClick = { onReset(t.id) }) {
                                    Icon(Icons.Default.Restore, contentDescription = stringResource(R.string.template_reset))
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { confirmDelete = t }) {
                                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            item {
                TextButton(onClick = {
                    editing = DocTemplate(id = newId(), name = "", icon = "📄",
                        structure = "# <Title>\n\n## Summary\n\n## Details\n\n## Next steps\n- [ ] …")
                }) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.template_new))
                }
                if (defaults.keys.any { id -> templates.none { it.id == id } }) {
                    TextButton(onClick = { defaults.keys.filter { id -> templates.none { it.id == id } }.forEach(onReset) }) {
                        Icon(Icons.Default.Restore, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.template_restore_deleted))
                    }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }

    editing?.let { t ->
        TemplateEditorDialog(t, onDismiss = { editing = null }) { onUpsert(it); editing = null }
    }
    confirmDelete?.let { t ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text("${t.icon} ${t.name}") },
            confirmButton = { TextButton(onClick = { onDelete(t.id); confirmDelete = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
private fun TemplateEditorDialog(initial: DocTemplate, onDismiss: () -> Unit, onSave: (DocTemplate) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var icon by remember { mutableStateOf(initial.icon) }
    var description by remember { mutableStateOf(initial.description) }
    var folder by remember { mutableStateOf(initial.folder) }
    var tags by remember { mutableStateOf(initial.tags.joinToString(", ")) }
    var structure by remember { mutableStateOf(initial.structure) }
    var instructions by remember { mutableStateOf(initial.instructions) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.name.isBlank()) stringResource(R.string.template_new) else initial.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    OutlinedTextField(icon, { icon = it.take(4) }, label = { Text("Icon") }, singleLine = true,
                        modifier = Modifier.width(80.dp))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.template_name)) },
                        singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(description, { description = it }, label = { Text(stringResource(R.string.template_description)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row {
                    OutlinedTextField(folder, { folder = it }, label = { Text(stringResource(R.string.template_folder)) },
                        singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(tags, { tags = it }, label = { Text("Tags") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(structure, { structure = it }, label = { Text(stringResource(R.string.template_structure)) },
                    modifier = Modifier.fillMaxWidth(), minLines = 8,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                OutlinedTextField(instructions, { instructions = it }, label = { Text(stringResource(R.string.template_instructions)) },
                    modifier = Modifier.fillMaxWidth(), minLines = 3)
                HorizontalDivider()
                Text(stringResource(R.string.template_editor_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && structure.isNotBlank(), onClick = {
                onSave(initial.copy(
                    name = name.trim(), icon = icon.ifBlank { "📄" }, description = description.trim(),
                    folder = folder.trim(), tags = tags.split(',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() },
                    structure = structure.trimEnd(), instructions = instructions.trim()
                ))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
