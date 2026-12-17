package com.miniichat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.Attachment
import com.miniichat.util.AttachmentLoader
import com.miniichat.audio.FinishedRecording
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

@Composable
fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    attachments: List<Attachment>,
    onAttachmentsChange: (List<Attachment>) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    isStreaming: Boolean,
    enabled: Boolean = true,
    playback: AudioPlayback? = null,
    autoTranscribe: Boolean = true,
    hasSpeechModel: Boolean = false,
    onRecordingFinished: (FinishedRecording, Boolean) -> Unit = { _, _ -> },
    onImportAudio: (Uri) -> Unit = {},
    onTranscribe: (Attachment) -> Unit = {},
    /** Placeholder text (depends on the selected document template). */
    placeholder: String? = null,
    /** User vocabulary terms that can be inserted from the + menu. */
    vocabulary: List<String> = emptyList()
) {
    val focus = LocalFocusManager.current
    var termPickerOpen by remember { mutableStateOf(false) }
    if (termPickerOpen) {
        TermPickerDialog(vocabulary, onDismiss = { termPickerOpen = false }) { term ->
            termPickerOpen = false
            val sep = if (value.isEmpty() || value.endsWith(" ") || value.endsWith("\n")) "" else " "
            onValueChange(value + sep + term + " ")
        }
    }
    val ctx = LocalContext.current
    var attachMenuOpen by remember { mutableStateOf(false) }
    var showRecorder by remember { mutableStateOf(false) }
    val audioPlayback = playback ?: rememberAudioPlayback()

    // --- microphone permission → open dictaphone sheet ---
    val requestPerms = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) showRecorder = true
        else android.widget.Toast.makeText(
            ctx, ctx.getString(R.string.mic_permission_denied), android.widget.Toast.LENGTH_LONG
        ).show()
    }
    fun startRecording() {
        val hasMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val needNotif = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (hasMic && !needNotif) { showRecorder = true; return }
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (hasMic) {
            // notification permission is optional; ask once but don't block recording
            showRecorder = true
            requestPerms.launch(perms.filter { it != Manifest.permission.RECORD_AUDIO }.toTypedArray())
        } else requestPerms.launch(perms.toTypedArray())
    }

    // keep showing the dictaphone if a recording is still running (e.g. after visiting Settings)
    val recState by com.miniichat.audio.DictaphoneRecorder.state.collectAsState()
    if (showRecorder || recState.status != com.miniichat.audio.RecorderStatus.Idle) {
        RecorderSheet(
            autoTranscribe = autoTranscribe,
            hasModel = hasSpeechModel,
            onFinished = onRecordingFinished,
            onDismiss = { showRecorder = false }
        )
    }

    // --- camera capture (no CAMERA permission needed: uses the system camera app) ---
    // path survives activity/process recreation while the camera app is in front
    var pendingPhotoPath by rememberSaveable { mutableStateOf<String?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = pendingPhotoPath?.let { File(it) }
        pendingPhotoPath = null
        if (ok && f != null && f.length() > 0) {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            onAttachmentsChange(attachments + Attachment(
                type = "image", uri = uri.toString(), mimeType = "image/jpeg",
                name = f.name, sizeBytes = f.length()
            ))
        } else f?.delete()
    }
    fun launchCamera() {
        val dir = File(ctx.filesDir, "photos").apply { mkdirs() }
        val f = File(dir, "photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        pendingPhotoPath = f.absolutePath
        runCatching { takePhoto.launch(uri) }.onFailure {
            pendingPhotoPath = null
            android.widget.Toast.makeText(ctx, it.message ?: "No camera app", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) onImportAudio(uri)
    }

    val pickImage = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = AttachmentLoader.queryNameSize(ctx.contentResolver, uri)
            if (size in 1..AttachmentLoader.MAX_ATTACHMENT_BYTES || size <= 0) {
                ctx.contentResolver.runCatching {
                    takePersistableUriPermission(uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
                onAttachmentsChange(attachments + Attachment(
                    type = "image", uri = uri.toString(),
                    mimeType = mime, name = name, sizeBytes = size
                ))
            } else {
                android.widget.Toast.makeText(
                    ctx,
                    ctx.getString(R.string.attachment_too_large,
                        AttachmentLoader.MAX_ATTACHMENT_BYTES / 1024 / 1024),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    val pickFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = AttachmentLoader.queryNameSize(ctx.contentResolver, uri)
            if (size in 1..AttachmentLoader.MAX_ATTACHMENT_BYTES || size <= 0) {
                ctx.contentResolver.runCatching {
                    takePersistableUriPermission(uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
                val isImage = mime.startsWith("image/")
                onAttachmentsChange(attachments + Attachment(
                    type = if (isImage) "image" else "file",
                    uri = uri.toString(),
                    mimeType = mime, name = name, sizeBytes = size
                ))
            } else {
                android.widget.Toast.makeText(
                    ctx,
                    ctx.getString(R.string.attachment_too_large,
                        AttachmentLoader.MAX_ATTACHMENT_BYTES / 1024 / 1024),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(WindowInsets.navigationBars.asPaddingValues())
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)

        if (attachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(attachments, key = { it.uri }) { att ->
                    if (att.type == "audio") {
                        AudioAttachmentChip(
                            att = att,
                            playback = audioPlayback,
                            onTranscribe = if (att.transcript.isNullOrBlank()) ({ onTranscribe(att) }) else null,
                            onRemove = {
                                if (audioPlayback.playingUri == att.uri) audioPlayback.stop()
                                onAttachmentsChange(attachments - att)
                            }
                        )
                    } else {
                        AttachmentChip(att = att, onRemove = {
                            onAttachmentsChange(attachments - att)
                        })
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            // attach
            Box {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable { attachMenuOpen = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "attach",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = attachMenuOpen,
                    onDismissRequest = { attachMenuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.take_photo)) },
                        leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                        onClick = {
                            attachMenuOpen = false
                            launchCamera()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.record_voice)) },
                        leadingIcon = { Icon(Icons.Default.Mic, null) },
                        onClick = {
                            attachMenuOpen = false
                            startRecording()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.import_audio)) },
                        leadingIcon = { Icon(Icons.Default.AudioFile, null) },
                        onClick = {
                            attachMenuOpen = false
                            pickAudio.launch("audio/*")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.attach_image)) },
                        leadingIcon = { Icon(Icons.Default.Image, null) },
                        onClick = {
                            attachMenuOpen = false
                            pickImage.launch("image/*")
                        }
                    )
                    if (vocabulary.isNotEmpty()) DropdownMenuItem(
                        text = { Text(stringResource(R.string.insert_term)) },
                        leadingIcon = { Icon(Icons.Default.Spellcheck, null) },
                        onClick = {
                            attachMenuOpen = false
                            termPickerOpen = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.attach_file)) },
                        leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                        onClick = {
                            attachMenuOpen = false
                            pickFile.launch("*/*")
                        }
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            // input
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp, max = 160.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder ?: stringResource(R.string.hint_input),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(
                        color = LocalContentColor.current,
                        fontSize = 16.sp,
                        lineHeight = 22.sp
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    maxLines = 6,
                    enabled = enabled
                )
            }
            Spacer(Modifier.width(6.dp))
            // dictaphone
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .clickable(enabled = !isStreaming) { focus.clearFocus(); startRecording() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = stringResource(R.string.record_voice),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            // send / stop
            val canSend = (value.trim().isNotEmpty() || attachments.isNotEmpty())
                && !isStreaming && enabled
            val sendBg = when {
                isStreaming -> MaterialTheme.colorScheme.onSurface
                canSend -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val sendFg = when {
                isStreaming -> MaterialTheme.colorScheme.background
                canSend -> MaterialTheme.colorScheme.onPrimary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(sendBg)
                    .clickable(enabled = isStreaming || canSend) {
                        if (isStreaming) onStop()
                        else if (canSend) {
                            focus.clearFocus(); onSend()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isStreaming) Icons.Default.Stop else Icons.Default.ArrowUpward,
                    contentDescription = if (isStreaming) "stop" else "send",
                    tint = sendFg,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun AttachmentChip(att: Attachment, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (att.type == "image") Icons.Default.Image
            else Icons.Default.AttachFile,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(6.dp))
        Column {
            Text(
                att.name,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                ),
                maxLines = 1
            )
            Text(
                AttachmentLoader.formatBytes(att.sizeBytes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = "remove",
                modifier = Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TermPickerDialog(terms: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(terms, q) { terms.filter { q.isBlank() || it.contains(q, ignoreCase = true) }.take(200) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.insert_term)) },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(q, { q = it }, singleLine = true,
                    label = { Text(stringResource(R.string.search)) }, modifier = Modifier.fillMaxWidth())
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(shown) { t ->
                        Text(t, modifier = Modifier.fillMaxWidth().clickable { onPick(t) }.padding(vertical = 10.dp, horizontal = 4.dp),
                            style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
