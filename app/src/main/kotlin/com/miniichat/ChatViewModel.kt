package com.miniichat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.miniichat.api.ChatMessage
import com.miniichat.api.LlmClient
import com.miniichat.data.AppSettings
import com.miniichat.data.Assistant
import com.miniichat.data.AssistantStore
import com.miniichat.data.Conversation
import com.miniichat.data.ConversationStore
import com.miniichat.data.Message
import com.miniichat.data.ProviderConfig
import com.miniichat.data.ProviderStore
import com.miniichat.data.SettingsRepository
import com.miniichat.util.PromptVars
import com.miniichat.util.newId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.miniichat.audio.AudioDecoder
import com.miniichat.audio.DictaphoneRecorder
import com.miniichat.audio.FinishedRecording
import com.miniichat.data.Attachment
import com.miniichat.whisper.TranscribeOptions
import com.miniichat.whisper.Transcriber
import com.miniichat.whisper.WhisperModelManager
import java.io.File
import com.miniichat.wiki.WikiIndex
import com.miniichat.wiki.WikiLinker
import com.miniichat.wiki.WikiNote
import com.miniichat.wiki.WikiStore
import com.miniichat.wiki.Frontmatter
import com.miniichat.export.ExportBundle
import com.miniichat.export.ExportConfigStore
import com.miniichat.export.ExportOptions
import com.miniichat.export.ExportPreparer
import com.miniichat.export.ExportProgress
import com.miniichat.export.ExportRegistry
import com.miniichat.export.ExportResult
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** State of the "AI links" librarian dialog. */
data class AiLinkState(
    val noteId: String,
    val loading: Boolean = true,
    val result: WikiLinker.Result? = null,
    val error: String? = null
)

data class ExportRun(val targetName: String, val done: Int = 0, val total: Int = 0, val current: String = "", val result: ExportResult? = null)

/** UI state of an in-flight local transcription. */
data class TranscriptionUi(
    val attachmentUri: String,
    val label: String,
    val progress: Float = 0f,
    val partial: String = "",
    val phase: String = "transcribing",  // "decoding" | "loading" | "transcribing"
    /** further recordings waiting in the queue */
    val queued: Int = 0
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    init { com.miniichat.whisper.WhisperLib.configure(app) }

    private val store = ConversationStore(app)
    val settingsRepo = SettingsRepository(app)
    val providerStore = ProviderStore(app)
    val assistantStore = AssistantStore(app)
    private val client = LlmClient()

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val providers: StateFlow<List<ProviderConfig>> = providerStore.providersFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val assistants: StateFlow<List<Assistant>> = assistantStore.assistantsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val conversations: StateFlow<List<Conversation>> = store.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ── document templates, vocabulary, on-device models ──
    val templateStore = com.miniichat.data.TemplateStore(app)
    val templates: StateFlow<List<com.miniichat.data.DocTemplate>> = templateStore.templatesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.miniichat.data.DocTemplates.defaults())

    val vocabStore = com.miniichat.data.VocabStore.get(app)
    val vocabulary: StateFlow<List<com.miniichat.dictation.VocabEntry>> = vocabStore.entries

    init { com.miniichat.llm.LocalLlm.init(app) }
    /** GGUF language models in filesDir/llm. */
    val localModelManager = WhisperModelManager(app, "llm", ".gguf")

    /** Configured providers plus the virtual "On-device" provider when local models are installed. */
    val allProviders: StateFlow<List<ProviderConfig>> = combine(providers, localModelManager.installed) { list, local ->
        if (local.isEmpty() || !com.miniichat.llm.LlamaLib.cpuSupported) list
        else list + com.miniichat.llm.LocalLlm.virtualProvider(local)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** What the running request is doing: null, "organizing" (step 1 of 2) or "writing". */
    private val _streamPhase = MutableStateFlow<String?>(null)
    val streamPhase: StateFlow<String?> = _streamPhase.asStateFlow()

    /** In-memory overlay for the message currently being streamed.
     *  Avoids a DataStore write on every token while keeping the UI live. */
    private val _streamingOverlay = MutableStateFlow<Pair<String, String>?>(null)
    val streamingOverlay: StateFlow<Pair<String, String>?> = _streamingOverlay.asStateFlow()

    private val _activeId = MutableStateFlow<String?>(null)
    val activeId: StateFlow<String?> = _activeId.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val _fetchingModelsFor = MutableStateFlow<String?>(null)
    val fetchingModelsFor: StateFlow<String?> = _fetchingModelsFor.asStateFlow()

    private var streamingJob: Job? = null

    // ---------------- Dictaphone + local speech recognition ----------------

    val modelManager = WhisperModelManager(app)

    init {
        // app-wide services (survive this ViewModel; transcription runs as a foreground service)
        com.miniichat.data.DraftRepository.init(app)
        com.miniichat.whisper.TranscriptionManager.init(app)
        viewModelScope.launch {
            com.miniichat.whisper.TranscriptionManager.events.collect { e ->
                when (e) {
                    is com.miniichat.whisper.TranscriptionManager.Event.Toast -> _toast.value = e.text
                    is com.miniichat.whisper.TranscriptionManager.Event.Error -> _error.value = e.text
                }
            }
        }
    }

    val transcription: StateFlow<TranscriptionUi?> = com.miniichat.whisper.TranscriptionManager.state

    // ── drafts: unsent text + attachments per chat (DraftRepository, persisted) ──
    init {
        // reopen the chat that was open before the app was killed (standby, low memory, …)
        com.miniichat.data.DraftRepository.lastActiveId?.let { if (_activeId.value == null) _activeId.value = it }
        viewModelScope.launch { _activeId.collect { com.miniichat.data.DraftRepository.setLastActiveId(it) } }
    }

    fun draftKey(id: String? = _activeId.value): String = id ?: com.miniichat.data.DraftStore.NEW_CHAT

    val draft: StateFlow<com.miniichat.data.Draft> =
        kotlinx.coroutines.flow.combine(_activeId, com.miniichat.data.DraftRepository.drafts) { id, m ->
            m[draftKey(id)] ?: com.miniichat.data.Draft()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, com.miniichat.data.DraftRepository.get(draftKey()))

    private fun updateDraft(key: String = draftKey(), transform: (com.miniichat.data.Draft) -> com.miniichat.data.Draft) =
        com.miniichat.data.DraftRepository.update(key, transform)

    fun setDraftText(text: String) = updateDraft { it.copy(text = text) }
    fun setDraftAttachments(list: List<Attachment>) = updateDraft { it.copy(attachments = list) }

    /** Send the current draft and clear it. */
    fun sendDraft() {
        val key = draftKey()
        val d = com.miniichat.data.DraftRepository.get(key)
        if (d.isEmpty) return
        if (_isStreaming.value) return
        com.miniichat.data.DraftRepository.remove(key)
        sendMessage(d.text, d.attachments)
    }

    /** Persist immediately (called when the app goes to background). */
    fun flushDrafts() = com.miniichat.data.DraftRepository.flush()

    fun recordingToAttachment(rec: FinishedRecording): Attachment = Attachment(
        type = "audio",
        uri = android.net.Uri.fromFile(rec.file).toString(),
        mimeType = "audio/wav",
        name = rec.file.name,
        sizeBytes = rec.sizeBytes,
        durationMs = rec.durationMs
    )

    fun hasSpeechModel(): Boolean = com.miniichat.whisper.TranscriptionManager.hasModel(settings.value.whisperModel)

    /** Queue an audio attachment for transcription (runs in the background service). */
    fun transcribe(att: Attachment, key: String = draftKey()) {
        if (!hasSpeechModel()) {
            _error.value = "No speech model installed. Open Settings → Speech recognition and download a Whisper model."
            return
        }
        com.miniichat.whisper.TranscriptionManager.enqueueTranscription(att, key)
    }

    fun cancelTranscription() = com.miniichat.whisper.TranscriptionManager.cancelAll()

    /** Called by the UI when the dictaphone stops: attach to the current draft (+ queue transcription). */
    fun onRecordingFinished(rec: FinishedRecording, autoTranscribe: Boolean) {
        val key = draftKey()
        val att = recordingToAttachment(rec)
        updateDraft(key) { it.copy(attachments = it.attachments + att) }
        com.miniichat.data.DraftRepository.flush()
        if (autoTranscribe && settings.value.autoTranscribe) {
            if (hasSpeechModel()) transcribe(att, key)
            else _toast.value = "Recording saved. Install a Whisper model to transcribe it."
        }
    }

    /** Import an existing audio file: decode to 16 kHz WAV, attach it, optionally transcribe (background). */
    fun importAudio(uri: android.net.Uri) {
        com.miniichat.whisper.TranscriptionManager.enqueueImport(uri, draftKey())
    }

    fun recordingsUsage(): Pair<Int, Long> {
        val files = DictaphoneRecorder.recordingsDir(getApplication()).listFiles()?.toList().orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /** Deletes recordings not referenced by any saved conversation. */
    fun deleteUnusedRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val used = store.snapshot().flatMap { c -> c.messages.flatMap { m -> m.attachments } }
                .mapNotNull { android.net.Uri.parse(it.uri).path }.toSet()
            var n = 0
            DictaphoneRecorder.recordingsDir(getApplication()).listFiles()?.forEach { f ->
                if (f.absolutePath !in used && DictaphoneRecorder.state.value.file != f) {
                    if (f.delete()) n++
                }
            }
            _toast.value = "Deleted $n unused recordings"
        }
    }

    // ─────────────────────────────── Wiki ───────────────────────────────

    val wikiStore = WikiStore(File(app.filesDir, "wiki"))
    val wikiNotes: StateFlow<List<WikiNote>> = wikiStore.notes
    val wikiFolders: StateFlow<Set<String>> = wikiStore.folders
    val wikiIndex: StateFlow<WikiIndex> = wikiStore.notes.map { WikiIndex(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, WikiIndex(emptyList()))

    /** One-shot navigation request (note id) consumed by AppRoot. */
    private val _openNote = MutableStateFlow<String?>(null)
    val openNote: StateFlow<String?> = _openNote.asStateFlow()
    fun consumeOpenNote() { _openNote.value = null }
    fun requestOpenNote(id: String) { _openNote.value = id }

    private val _aiLink = MutableStateFlow<AiLinkState?>(null)
    val aiLink: StateFlow<AiLinkState?> = _aiLink.asStateFlow()
    private var aiLinkJob: Job? = null

    val exportConfig = ExportConfigStore(app)
    private val _exportRun = MutableStateFlow<ExportRun?>(null)
    val exportRun: StateFlow<ExportRun?> = _exportRun.asStateFlow()
    fun clearExportRun() { _exportRun.value = null }

    init {
        viewModelScope.launch { wikiStore.load() }
    }

    /** Unwrap a reply that the model put inside a single ```markdown fence. */
    private fun unwrapFence(md: String): String {
        val t = md.trim()
        val m = Regex("^```(?:markdown|md)?\\s*\\n([\\s\\S]*?)\\n```\\s*$").matchEntire(t)
        return m?.groupValues?.get(1) ?: md
    }

    /**
     * Save an assistant reply as a wiki note:
     * frontmatter/H1 → title/folder/tags, photos of the preceding prompt → assets + embeds,
     * optional raw transcript, then local auto-linking. Saving the same message again updates the note.
     */
    /** Copy an attachment into the wiki assets once (re-saving reuses the same file). */
    private suspend fun assetFor(att: Attachment): String? = runCatching {
        val clean = wikiStore.cleanAssetName(att.name)
        val existing = wikiStore.assetFile(clean)
        if (existing.exists() && (att.sizeBytes <= 0 || existing.length() == att.sizeBytes)) return clean
        getApplication<Application>().contentResolver.openInputStream(android.net.Uri.parse(att.uri))!!.use {
            wikiStore.addAsset(it, att.name)
        }
    }.getOrNull()

    /**
     * Save an assistant reply as a wiki note.
     *  - normal chat: frontmatter/H1 → title/folder/tags; re-saving the same reply updates its note
     *  - chat started with "Add to this page" (updatesNoteId): the reply is the full updated page,
     *    merged into that note so no image, recording or source is lost
     * Photos and recordings from all prompts of the chat are copied into the note.
     */
    fun saveMessageToWiki(messageId: String, archive: Boolean = false) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val idx = conv.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val msg = conv.messages[idx]
            val prompts = conv.messages.subList(0, idx).filter { it.role == "user" }
            val s = settings.value
            val source = "chat:$convId/$messageId"
            val target = conv.updatesNoteId?.let { wikiStore.get(it) }
            val existing = target ?: wikiStore.findBySource(source)

            val parsed = Frontmatter.toNote(unwrapFence(msg.content), existing?.id ?: WikiStore.newId(), conv.title.ifBlank { "Note" })
            var body = if (target != null) com.miniichat.wiki.WikiMerge.mergeUpdate(target.body, parsed.body.trim())
                       else parsed.body.trim()

            val atts = prompts.flatMap { it.attachments }.distinctBy { it.uri }
            if (s.wikiSaveImages) {
                val embeds = atts.filter { it.type == "image" }.mapNotNull { assetFor(it) }.map { "![[$it]]" }
                if (embeds.isNotEmpty()) body = com.miniichat.wiki.WikiMerge.addToSection(body, "Images", embeds, listOf("Bilder", "Fotos", "Photos"))
            }
            if (s.wikiSaveAudio) {
                val embeds = atts.filter { it.type == "audio" }.mapNotNull { assetFor(it) }.map { "![[$it]]" }
                if (embeds.isNotEmpty()) body = com.miniichat.wiki.WikiMerge.addToSection(body, "Recordings", embeds, listOf("Aufnahmen", "Audio"))
            }
            if (s.wikiSaveTranscript) {
                val tr = atts.filter { !it.transcript.isNullOrBlank() && !body.contains(it.transcript!!.take(60)) }
                for (a in tr) {
                    body = body.trimEnd() + "\n\n> [!quote]- Transcript ${a.name}\n" +
                        a.transcript!!.lines().joinToString("\n") { "> $it" } + "\n"
                }
            }

            var note = parsed.copy(
                id = existing?.id ?: parsed.id,
                // an updated page keeps its title (stable [[links]]); new pages get a unique one
                title = when {
                    target != null -> target.title
                    existing != null -> wikiStore.uniqueTitle(parsed.title, existing.id)
                    else -> wikiStore.uniqueTitle(parsed.title)
                },
                folder = if (target != null) target.folder else parsed.folder.ifBlank { existing?.folder ?: s.wikiDefaultFolder },
                tags = ((existing?.tags ?: emptyList()) + parsed.tags).distinct(),
                aliases = ((existing?.aliases ?: emptyList()) + parsed.aliases).distinct(),
                created = existing?.created ?: System.currentTimeMillis(),
                source = existing?.source?.takeIf { target != null } ?: source,
                body = body
            )
            if (s.wikiAutoLinkOnSave) {
                val (linked, _) = WikiIndex(wikiStore.notes.value.filter { it.id != note.id } + note).autoLink(note.body, note.id)
                note = note.copy(body = linked)
            }
            // back-link to every contributing chat (in-app link; stripped on export)
            val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(conv.createdAt))
            val chatTitle = conv.title.ifBlank { "Chat" }.replace("[", "(").replace("]", ")")
            note = note.copy(body = com.miniichat.wiki.WikiMerge.addSource(note.body, "Chat: [$chatTitle](miniichat://chat/$convId) · $date"))

            val saved = wikiStore.save(note)
            // from now on this chat continues the same page
            store.update(convId) { it.copy(wikiNoteId = saved.id, updatesNoteId = saved.id, archived = it.archived || archive) }
            if (archive && _activeId.value == convId) _activeId.value = null
            _toast.value = (if (existing != null) "Updated wiki note: " else "Saved to wiki: ") + saved.title +
                if (archive) " · chat archived" else ""
            _openNote.value = saved.id
        }
    }

    /** Start a chat that adds recordings/photos/notes to an existing page. */
    fun continueNoteInChat(noteId: String) {
        val note = wikiStore.get(noteId) ?: return
        viewModelScope.launch {
            val id = newId()
            store.upsert(Conversation(id = id, title = "↻ ${note.title}", updatesNoteId = note.id, wikiNoteId = note.id))
            _activeId.value = id
        }
    }

    /** ✓ Accept: save the reply to the wiki, link the chat, archive it and start a fresh chat. */
    fun acceptReply(messageId: String) = saveMessageToWiki(messageId, archive = true)

    /**
     * ✗ Discard: delete this answer (and anything after it). The prompt stays in the chat and is
     * NOT sent again automatically: the user decides with "Send again" or "Edit prompt".
     * With [feedback] (the user typed what to change and confirmed) it is regenerated with it.
     */
    fun rejectReply(messageId: String, feedback: String? = null) {
        if (_isStreaming.value) return
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val idx = conv.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val userIdx = conv.messages.subList(0, idx).indexOfLast { it.role == "user" }
            if (userIdx < 0) return@launch
            val prompt = conv.messages[userIdx]
            if (feedback.isNullOrBlank()) {
                store.upsert(conv.copy(messages = conv.messages.subList(0, idx), updatedAt = System.currentTimeMillis()))
                _toast.value = "Answer discarded"
            } else {
                store.upsert(conv.copy(messages = conv.messages.subList(0, userIdx), updatedAt = System.currentTimeMillis()))
                sendMessage(prompt.content, prompt.attachments, feedback, previous = prompt)
            }
        }
    }

    /** The chat ends with a prompt that has no answer (discarded / stopped / failed). */
    private suspend fun trailingPrompt(): Pair<Conversation, Message>? {
        val convId = _activeId.value ?: return null
        val conv = store.snapshot().firstOrNull { it.id == convId } ?: return null
        val msgs = conv.messages.dropLastWhile { it.role == "assistant" && it.content.isBlank() }
        val last = msgs.lastOrNull()?.takeIf { it.role == "user" } ?: return null
        return conv to last
    }

    /** "Send again": explicitly re-send the unanswered prompt. */
    fun resendLastPrompt() {
        if (_isStreaming.value) return
        viewModelScope.launch {
            val (conv, prompt) = trailingPrompt() ?: return@launch
            store.upsert(conv.copy(messages = conv.messages.takeWhile { it.id != prompt.id }, updatedAt = System.currentTimeMillis()))
            sendMessage(prompt.content, prompt.attachments, previous = prompt)
        }
    }

    /** "Edit prompt": move the unanswered prompt back into the input box. */
    fun editLastPrompt() {
        if (_isStreaming.value) return
        viewModelScope.launch {
            val (conv, prompt) = trailingPrompt() ?: return@launch
            store.upsert(conv.copy(messages = conv.messages.takeWhile { it.id != prompt.id }, updatedAt = System.currentTimeMillis()))
            updateDraft { d ->
                d.copy(
                    text = listOf(prompt.content, d.text).filter { it.isNotBlank() }.joinToString("\n\n"),
                    attachments = (prompt.attachments + d.attachments).distinctBy { it.uri }
                )
            }
        }
    }

    fun archiveConversation(id: String, archived: Boolean = true) {
        viewModelScope.launch {
            store.update(id) { it.copy(archived = archived) }
            if (archived && _activeId.value == id) _activeId.value = null
        }
    }

    /** Open a chat (e.g. from a wiki note's source link), even if archived. */
    fun openConversation(id: String) { _activeId.value = id }

    fun saveNote(note: WikiNote, onSaved: (WikiNote) -> Unit = {}) {
        viewModelScope.launch {
            val old = wikiStore.get(note.id)
            if (old != null && old.title != note.title) {
                val n = wikiStore.rename(note.id, note.title)
                if (n > 0) _toast.value = "Updated links in $n notes"
                val renamed = wikiStore.get(note.id) ?: return@launch
                onSaved(wikiStore.save(note.copy(title = renamed.title)))
            } else onSaved(wikiStore.save(note))
        }
    }

    fun createNote(title: String, folder: String, body: String = "", open: Boolean = true) {
        viewModelScope.launch {
            val n = wikiStore.create(title, folder, body.ifBlank { "# ${WikiNote.sanitizeTitle(title)}\n\n" })
            if (open) _openNote.value = n.id
        }
    }

    fun deleteNote(id: String) { viewModelScope.launch { wikiStore.delete(id) } }
    fun moveNote(id: String, folder: String) { viewModelScope.launch { wikiStore.move(id, folder) } }
    fun createFolder(path: String) { viewModelScope.launch { wikiStore.createFolder(path) } }
    fun renameFolder(from: String, to: String) { viewModelScope.launch { wikiStore.renameFolder(from, to) } }
    fun deleteFolder(path: String) { viewModelScope.launch { wikiStore.deleteFolder(path) } }

    fun toggleTask(noteId: String, line: Int, checked: Boolean) {
        viewModelScope.launch {
            val n = wikiStore.get(noteId) ?: return@launch
            val lines = n.body.split("\n").toMutableList()
            if (line !in lines.indices) return@launch
            lines[line] = lines[line].replaceFirst(Regex("\\[[ xX]]"), if (checked) "[x]" else "[ ]")
            wikiStore.save(n.copy(body = lines.joinToString("\n")))
        }
    }

    /** Local deterministic linking for one note. */
    fun autoLinkNote(id: String) {
        viewModelScope.launch {
            val n = wikiStore.get(id) ?: return@launch
            val (body, count) = wikiIndex.value.autoLink(n.body, id)
            if (count > 0) wikiStore.save(n.copy(body = body))
            _toast.value = if (count > 0) "Added $count links" else "No unlinked mentions found"
        }
    }

    fun autoLinkAll() {
        viewModelScope.launch {
            var total = 0
            for (n in wikiStore.notes.value) {
                val (body, c) = WikiIndex(wikiStore.notes.value).autoLink(n.body, n.id)
                if (c > 0) { wikiStore.save(n.copy(body = body), touch = false); total += c }
            }
            _toast.value = "Added $total links across the wiki"
        }
    }

    /** Ask the configured LLM to propose links/tags/folder for a note (index-based). */
    fun requestAiLinks(noteId: String) {
        val note = wikiStore.get(noteId) ?: return
        val target = resolveLlm() ?: return
        aiLinkJob?.cancel()
        _aiLink.value = AiLinkState(noteId)
        aiLinkJob = viewModelScope.launch {
            try {
                val idx = wikiIndex.value
                val reply = client.complete(
                    target.first, settings.value, target.second,
                    listOf(
                        ChatMessage("system", WikiLinker.SYSTEM_PROMPT),
                        ChatMessage("user", WikiLinker.userPrompt(note, idx, wikiFolders.value))
                    ),
                    temperature = com.miniichat.api.ModelCaps.effectiveTemperature(
                        target.second, 0.2f, target.first.noTemperatureModels),
                    onTemperatureRejected = { markNoTemperature(target.first, target.second) }
                )
                val result = WikiLinker.validate(WikiLinker.parse(reply), note, idx)
                _aiLink.value = AiLinkState(noteId, loading = false, result = result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _aiLink.value = AiLinkState(noteId, loading = false, error = e.message ?: "Request failed")
            }
        }
    }

    fun dismissAiLinks() { aiLinkJob?.cancel(); _aiLink.value = null }

    fun applyAiLinks(accepted: Set<String>, tags: Boolean, folder: Boolean, aliases: Boolean, createStubs: Boolean) {
        val st = _aiLink.value ?: return
        val result = st.result ?: return
        viewModelScope.launch {
            val note = wikiStore.get(st.noteId) ?: return@launch
            val (updated, newOnes) = WikiLinker.apply(note, result, accepted, tags, folder, aliases)
            wikiStore.save(updated)
            if (createStubs) for (t in newOnes) {
                if (wikiIndex.value.resolve(t) == null) {
                    wikiStore.create(t, updated.folder, "# $t\n\n> [!todo] Stub created from [[${updated.title}]]\n")
                }
            }
            _aiLink.value = null
            _toast.value = "Applied ${accepted.size} suggestions"
        }
    }

    /** Provider + model for background LLM calls (same resolution as the chat). */
    private fun resolveLlm(): Pair<ProviderConfig, String>? {
        val assistant = activeAssistant()
        val provider = assistant?.preferredProviderId?.let { id -> allProviders.value.firstOrNull { it.id == id } }
            ?: activeProvider()
        val model = assistant?.preferredModel?.takeIf { it.isNotBlank() } ?: settings.value.activeModel
        if (provider == null || model.isBlank()) {
            _error.value = "No provider/model configured. Open Settings → Providers."
            return null
        }
        return provider to model
    }

    fun buildExportBundle(ids: List<String>, options: ExportOptions): ExportBundle {
        val idx = wikiIndex.value
        val notes = ids.mapNotNull { idx.byId[it] }
        return ExportPreparer.prepare(notes, idx, options) { name -> wikiStore.assetFile(name).takeIf { it.exists() } }
    }

    fun exportToTarget(targetId: String, ids: List<String>, options: ExportOptions) {
        val target = ExportRegistry.byId(targetId) ?: return
        viewModelScope.launch {
            val cfg = exportConfig.get(targetId)
            val missing = target.missingRequired(cfg)
            if (missing.isNotEmpty()) {
                _error.value = "${target.name}: please configure ${missing.joinToString { it.label }} (Settings → Export targets)"
                return@launch
            }
            _exportRun.value = ExportRun(target.name, 0, ids.size)
            val bundle = withContext(Dispatchers.IO) { buildExportBundle(ids, options) }
            val result = runCatching {
                target.export(bundle, cfg, ExportConfigStore.stateFor(getApplication(), targetId),
                    ExportProgress { d, t, c -> _exportRun.value = ExportRun(target.name, d, t, c) })
            }.getOrElse { ExportResult(false, it.message ?: "Export failed") }
            _exportRun.value = ExportRun(target.name, ids.size, ids.size, result = result)
        }
    }

    // transcription is owned by TranscriptionManager (foreground service) and must NOT be
    // cancelled when the screen/ViewModel goes away

    fun selectConversation(id: String?) { _activeId.value = id }

    fun newConversation(): String {
        val id = newId()
        _activeId.value = id
        return id
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            store.delete(id)
            if (_activeId.value == id) _activeId.value = null
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch { store.rename(id, title) }
    }

    /** Stop pressed: cancel the request. What was generated so far stays; nothing is re-sent. */
    fun stopStreaming() {
        streamingJob?.cancel()
    }

    fun clearError() { _error.value = null }
    fun showToast(msg: String) { _toast.value = msg }
    fun clearToast() { _toast.value = null }

    fun activeProvider(): ProviderConfig? =
        allProviders.value.firstOrNull { it.id == settings.value.activeProviderId }

    // ───────────────────────── templates ─────────────────────────

    /** Template of a chat; a chat that doesn't exist yet uses the current selection. */
    fun templateFor(conv: Conversation?): com.miniichat.data.DocTemplate? {
        val id = conv?.templateId ?: settings.value.activeTemplateId
        return templates.value.firstOrNull { it.id == id }
    }

    /** Choose the document template for the current chat (and as default for new chats). */
    fun selectTemplate(id: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeTemplateId = id) }
            val convId = _activeId.value ?: return@launch
            if (store.snapshot().any { it.id == convId }) store.update(convId) { it.copy(templateId = id) }
        }
    }

    /** Start a new chat that writes into [templateId]. */
    fun newConversationWithTemplate(templateId: String) {
        newConversation()
        viewModelScope.launch { settingsRepo.update { it.copy(activeTemplateId = templateId) } }
    }

    fun upsertTemplate(t: com.miniichat.data.DocTemplate) { viewModelScope.launch { templateStore.upsert(t) } }
    fun deleteTemplate(id: String) {
        viewModelScope.launch {
            templateStore.delete(id)
            if (settings.value.activeTemplateId == id) settingsRepo.update { it.copy(activeTemplateId = "") }
        }
    }
    fun resetTemplate(id: String) { viewModelScope.launch { templateStore.resetBuiltIn(id) } }

    // ───────────────────────── vocabulary ─────────────────────────

    fun upsertVocab(e: com.miniichat.dictation.VocabEntry) { viewModelScope.launch { vocabStore.upsert(e) } }
    fun deleteVocab(id: String) { viewModelScope.launch { vocabStore.delete(id) } }
    fun updateVocabVariant(entryId: String, v: com.miniichat.dictation.VocabVariant) {
        viewModelScope.launch { vocabStore.updateVariant(entryId, v) }
    }
    fun deleteVocabVariant(entryId: String, variantId: String) {
        viewModelScope.launch { vocabStore.deleteVariant(entryId, variantId) }
    }
    fun importVocab(text: String) {
        viewModelScope.launch { _toast.value = "Added ${vocabStore.importLines(text)} terms" }
    }

    /**
     * A reference recording of a term was made: transcribe it without glossary help and store
     * what Whisper heard as a variant (that is the mis-recognition to repair later).
     */
    fun addRecordedVariant(entryId: String, language: String, wav: File, onDone: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val heard = runCatching {
                com.miniichat.whisper.TranscriptionManager.transcribeClip(wav, language)
            }.getOrElse { e ->
                _error.value = e.message ?: "Transcription failed"
                ""
            }.trim().trimEnd('.', '!', '?', ',').trim()
            vocabStore.addVariant(entryId, com.miniichat.dictation.VocabVariant(
                id = newId(), language = language, heardAs = heard, audioFile = wav.name))
            onDone(heard.ifBlank { null })
        }
    }

    // ───────────────────────── on-device models ─────────────────────────

    fun unloadLocalModel() { viewModelScope.launch { com.miniichat.llm.LocalLlm.unload() } }

    fun activeAssistant(): Assistant? =
        assistants.value.firstOrNull { it.id == settings.value.activeAssistantId }

    fun selectModel(providerId: String, model: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeProviderId = providerId, activeModel = model) }
        }
    }

    fun selectAssistant(id: String) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(activeAssistantId = id) }
        }
    }

    fun upsertAssistant(a: Assistant) {
        viewModelScope.launch { assistantStore.upsert(a) }
    }

    fun deleteAssistant(id: String) {
        viewModelScope.launch {
            assistantStore.delete(id)
            if (settings.value.activeAssistantId == id) {
                val remaining = assistantStore.snapshot()
                settingsRepo.update {
                    it.copy(activeAssistantId = remaining.firstOrNull()?.id ?: "default")
                }
            }
        }
    }

    fun upsertProvider(p: ProviderConfig) {
        viewModelScope.launch {
            providerStore.upsert(p)
            val all = providerStore.snapshot()
            if (settings.value.activeProviderId.isBlank() && all.isNotEmpty()) {
                val target = all.firstOrNull { it.id == p.id } ?: all.first()
                val firstModel = target.models.firstOrNull() ?: ""
                settingsRepo.update {
                    it.copy(activeProviderId = target.id, activeModel = firstModel)
                }
            }
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            providerStore.delete(id)
            if (settings.value.activeProviderId == id) {
                val remaining = providerStore.snapshot()
                val nextProvider = remaining.firstOrNull()
                settingsRepo.update {
                    it.copy(
                        activeProviderId = nextProvider?.id ?: "",
                        activeModel = nextProvider?.models?.firstOrNull() ?: ""
                    )
                }
            }
        }
    }

    fun fetchModels(providerId: String) {
        viewModelScope.launch {
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            _fetchingModelsFor.value = providerId
            try {
                val models = client.listModels(provider)
                if (models.isEmpty()) {
                    _toast.value = "No models returned from /models"
                } else {
                    val updated = provider.copy(models = (provider.models + models).distinct().sorted())
                    providerStore.upsert(updated)
                    _toast.value = "Fetched ${models.size} models"
                }
            } catch (e: Exception) {
                _error.value = "Fetch models failed: ${e.message}"
            } finally {
                _fetchingModelsFor.value = null
            }
        }
    }

    fun addManualModel(providerId: String, model: String) {
        viewModelScope.launch {
            val trimmed = model.trim()
            if (trimmed.isEmpty()) return@launch
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            val updated = provider.copy(models = (provider.models + trimmed).distinct().sorted())
            providerStore.upsert(updated)
        }
    }

    fun removeModel(providerId: String, model: String) {
        viewModelScope.launch {
            val provider = providerStore.snapshot().firstOrNull { it.id == providerId } ?: return@launch
            val updated = provider.copy(models = provider.models - model)
            providerStore.upsert(updated)
            if (settings.value.activeProviderId == providerId && settings.value.activeModel == model) {
                settingsRepo.update {
                    it.copy(activeModel = updated.models.firstOrNull() ?: "")
                }
            }
        }
    }

    /** Remember that [model] of [provider] rejected a temperature: it is never sent again. */
    private fun markNoTemperature(provider: ProviderConfig, model: String) {
        if (com.miniichat.llm.LocalLlm.isLocalProvider(provider)) return
        viewModelScope.launch {
            val p = providerStore.snapshot().firstOrNull { it.id == provider.id } ?: return@launch
            if (model !in p.noTemperatureModels) providerStore.upsert(p.copy(noTemperatureModels = p.noTemperatureModels + model))
        }
    }

    /** Provider + model for the organising step ("local" engine falls back to the chat model). */
    private fun organizeTarget(main: Pair<ProviderConfig, String>): Pair<ProviderConfig, String> {
        val s = settings.value
        if (s.organizeEngine != "local") return main
        val installed = localModelManager.installed.value
        val file = s.organizeLocalModel.takeIf { it in installed } ?: installed.firstOrNull()
        if (file == null || !com.miniichat.llm.LlamaLib.cpuSupported) return main
        return com.miniichat.llm.LocalLlm.virtualProvider(installed) to file
    }

    private fun firstContentLine(text: String): String =
        text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !com.miniichat.dictation.TranscriptPreprocessor.RECORDING_LABEL.matches(it) }
            .orEmpty()

    fun sendMessage(
        text: String,
        attachments: List<com.miniichat.data.Attachment> = emptyList(),
        /** Transient instruction for this request only (e.g. reviewer feedback after a rejection). */
        extraInstruction: String? = null,
        /** The message this one re-sends (keeps its cached "organised notes"). */
        previous: Message? = null
    ) {
        // Reject re-entrant sends while a stream is in flight (debounce double-tap)
        if (_isStreaming.value || streamingJob?.isActive == true) return
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return

        val current = settings.value
        val assistant = activeAssistant()

        // Resolve effective provider and model: assistant override > settings active
        val provider = assistant?.preferredProviderId
            ?.let { id -> allProviders.value.firstOrNull { it.id == id } }
            ?: activeProvider()
        if (provider == null) {
            _error.value = "No provider configured."
            return
        }

        val model = assistant?.preferredModel?.takeIf { it.isNotBlank() }
            ?: current.activeModel
        if (model.isBlank()) {
            _error.value = "No model selected."
            return
        }
        val isLocal = com.miniichat.llm.LocalLlm.isLocalProvider(provider)

        if (!isLocal && provider.apiKey.isBlank()
            && !provider.baseUrl.contains("localhost")
            && !provider.baseUrl.contains("10.0.2.2")
            && !provider.baseUrl.contains("127.0.0.1")
            && !provider.baseUrl.startsWith("http://192.168.")
        ) {
            _error.value = "API key is empty for ${provider.name}."
            return
        }

        // Temperature: assistant override, else the global value only if "Send temperature" is on,
        // and never for models that don't accept it.
        val requestedTemp = assistant?.temperature ?: current.temperature.takeIf { current.sendTemperature }
        val temperature = com.miniichat.api.ModelCaps.effectiveTemperature(model, requestedTemp, provider.noTemperatureModels)

        val systemPromptRaw = assistant?.systemPrompt?.takeIf { it.isNotBlank() }
            ?: current.systemPrompt
        val systemPrompt = PromptVars.render(
            template = systemPromptRaw,
            model = model,
            provider = provider.name,
            assistant = assistant?.name ?: ""
        )

        val activeConv = conversations.value.firstOrNull { it.id == _activeId.value }
        val updatingNote = activeConv?.updatesNoteId?.let { wikiStore.get(it) }
        val template = templateFor(activeConv)
        val vocab = vocabulary.value
        val glossary = com.miniichat.dictation.Vocabulary.llmGlossary(vocab)
        val systemBase = (if (current.wikiContextInChat)
            systemPrompt + WikiLinker.chatContext(wikiIndex.value, wikiFolders.value)
        else systemPrompt) +
            (template?.let { com.miniichat.data.DocTemplates.prompt(it) } ?: "") +
            glossary +
            (updatingNote?.let { com.miniichat.wiki.WikiMerge.updatePrompt(it) } ?: "")

        viewModelScope.launch {
            val activeId = _activeId.value ?: newId().also { _activeId.value = it }
            val existing = store.snapshot().firstOrNull { it.id == activeId }
            val baseTitle = firstContentLine(trimmed).take(30).ifBlank {
                template?.let { "${it.icon} ${it.name}" } ?: "Recording"
            }

            val userMsg = Message(
                id = newId(),
                role = "user",
                content = trimmed,
                attachments = attachments,
                organized = previous?.organized,
                organizedKey = previous?.organizedKey
            )
            val assistantId = newId()
            val assistantPlaceholder = Message(id = assistantId, role = "assistant", content = "")

            val updated = (existing ?: Conversation(id = activeId, title = baseTitle, messages = emptyList(),
                    templateId = current.activeTemplateId.ifBlank { null }))
                .let { conv ->
                    conv.copy(
                        title = if (conv.messages.isEmpty() && conv.updatesNoteId == null) baseTitle else conv.title,
                        messages = conv.messages + userMsg + assistantPlaceholder,
                        updatedAt = System.currentTimeMillis()
                    )
                }
            store.upsert(updated)

            _isStreaming.value = true
            val builder = StringBuilder()

            streamingJob = launch {
                var lastFlush = 0L
                val flushIntervalMs = 250L
                _streamingOverlay.value = assistantId to ""
                try {
                    // ── dictation: local clean-up, analysis, optional "organise first" pass ──
                    val pre = com.miniichat.dictation.TranscriptPreprocessor
                    val cleanup = current.transcriptCleanup
                    val filter: (String) -> String = { t -> if (cleanup) pre.clean(t, vocab).text else t }
                    val cleaned = if (cleanup) pre.cleanMessage(userMsg.content, vocab)
                                  else com.miniichat.dictation.TranscriptPreprocessor.Result(userMsg.content, com.miniichat.dictation.TranscriptPreprocessor.Stats(
                                      words = if (pre.RECORDING_LABEL.containsMatchIn(userMsg.content)) pre.countWords(userMsg.content) else 0,
                                      recordings = pre.RECORDING_LABEL.findAll(userMsg.content).count()))
                    var stats = cleaned.stats
                    // transcripts of attached recordings that are not in the text box
                    userMsg.attachments.filter { it.type == "audio" && !it.transcript.isNullOrBlank() &&
                            !userMsg.content.contains(it.transcript!!.take(60)) }
                        .forEach { stats += (if (cleanup) pre.clean(it.transcript!!, vocab).stats
                                             else com.miniichat.dictation.TranscriptPreprocessor.Stats(words = pre.countWords(it.transcript!!), recordings = 1)) }
                    val hasDictation = stats.words > 0

                    var lastUserText = cleaned.text
                    if (hasDictation && pre.shouldOrganize(current.organizeMode, stats)) {
                        val key = (cleaned.text + userMsg.attachments.joinToString { it.transcript.orEmpty() } +
                            (template?.id ?: "")).hashCode().toString()
                        val organized = userMsg.organized?.takeIf { userMsg.organizedKey == key } ?: run {
                            _streamPhase.value = "organizing"
                            val target = organizeTarget(provider to model)
                            val input = buildUserMessage(userMsg, false, cleaned.text, filter).content
                            val notes = client.complete(
                                target.first, current, target.second,
                                listOf(
                                    ChatMessage("system", pre.organizeSystemPrompt(
                                        template?.let { pre.templateSections(it.structure) }.orEmpty(), glossary)),
                                    ChatMessage("user", input)
                                ),
                                temperature = com.miniichat.api.ModelCaps.effectiveTemperature(
                                    target.second, 0.2f, target.first.noTemperatureModels),
                                onTemperatureRejected = { markNoTemperature(target.first, target.second) }
                            ).trim()
                            if (notes.isNotEmpty()) {
                                store.update(activeId) { c -> c.copy(messages = c.messages.map {
                                    if (it.id == userMsg.id) it.copy(organized = notes, organizedKey = key) else it }) }
                            }
                            notes
                        }
                        if (organized.isNotBlank()) {
                            lastUserText = buildString {
                                append("ORGANISED NOTES (prepared from the dictation below — use them as the main source):\n")
                                append(organized)
                                // small context windows: the notes alone must do
                                if (!isLocal && cleaned.text.length < 16_000) {
                                    append("\n\n---\nORIGINAL INPUT (for checking details only):\n").append(cleaned.text)
                                }
                            }
                        }
                    }
                    _streamPhase.value = "writing"

                    val historyForApi = mutableListOf<ChatMessage>()
                    val system = systemBase + (if (hasDictation) pre.dictationGuidance(stats) else "")
                    if (system.isNotBlank()) historyForApi.add(ChatMessage("system", system))
                    updated.messages
                        .filter { !(it.role == "assistant" && it.content.isEmpty()) }
                        .forEach { msg ->
                            val isLast = msg.id == userMsg.id
                            if (msg.role == "user" && (msg.attachments.isNotEmpty() || isLast)) {
                                historyForApi.add(buildUserMessage(msg, current.sendAudioToModel && !isLocal,
                                    if (isLast) lastUserText else null, if (isLast) filter else { t -> t }))
                            } else {
                                historyForApi.add(ChatMessage(msg.role, msg.content))
                            }
                        }
                    if (!extraInstruction.isNullOrBlank()) {
                        val i = historyForApi.indexOfLast { it.role == "user" }
                        if (i >= 0) {
                            val m = historyForApi[i]
                            val note = "\n\n[Revision request — the previous answer was rejected] " + extraInstruction.trim()
                            historyForApi[i] = if (m.isMultipart()) {
                                val parts = m.parts!!.toMutableList()
                                val t = parts.indexOfFirst { it.type == "text" }
                                if (t >= 0) parts[t] = parts[t].copy(text = (parts[t].text ?: "") + note)
                                else parts.add(0, com.miniichat.api.ChatPart(type = "text", text = note.trim()))
                                m.copy(content = m.content + note, parts = parts)
                            } else m.copy(content = m.content + note)
                        }
                    }

                    client.chatStream(provider, current, model, historyForApi, temperature,
                            onTemperatureRejected = { markNoTemperature(provider, model) })
                        .collect { delta ->
                            builder.append(delta)
                            // 1) update in-memory overlay every token (no IO)
                            _streamingOverlay.value = assistantId to builder.toString()
                            // 2) throttled DataStore flush
                            val now = System.currentTimeMillis()
                            if (now - lastFlush >= flushIntervalMs) {
                                appendAssistant(activeId, assistantId, builder.toString())
                                lastFlush = now
                            }
                        }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Stop pressed: keep what was generated, never re-send anything
                    throw e
                } catch (e: Exception) {
                    if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive != false) {
                        _error.value = e.message ?: "Request failed"
                        if (builder.isEmpty()) builder.append("(error: ${e.message})")
                    }
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        if (builder.isNotEmpty()) appendAssistant(activeId, assistantId, builder.toString())
                        else removeMessage(activeId, assistantId)   // stopped before any output
                    }
                    _streamingOverlay.value = null
                    _streamPhase.value = null
                    _isStreaming.value = false
                    streamingJob = null
                }
            }
        }
    }

    private suspend fun removeMessage(convId: String, msgId: String) {
        store.update(convId) { c -> c.copy(messages = c.messages.filterNot { it.id == msgId }) }
    }

    /**
     * Build an API message from a user message with attachments:
     * images → image_url parts, audio → transcript text (+ optional input_audio part),
     * other files → filename references.
     * @param contentOverride text to send instead of [Message.content] (cleaned / organised)
     * @param transcriptFilter clean-up applied to transcripts of attached recordings
     */
    private fun buildUserMessage(
        msg: Message,
        sendAudio: Boolean,
        contentOverride: String? = null,
        transcriptFilter: (String) -> String = { it }
    ): ChatMessage {
        val resolver = getApplication<Application>().contentResolver
        val parts = mutableListOf<com.miniichat.api.ChatPart>()
        val notes = mutableListOf<String>()
        val content = contentOverride ?: msg.content

        for (att in msg.attachments) {
            when (att.type) {
                "image" -> {
                    val loaded = runCatching {
                        com.miniichat.util.AttachmentLoader.load(
                            resolver, android.net.Uri.parse(att.uri), att.mimeType.ifBlank { "image/jpeg" }
                        )
                    }.getOrNull()
                    if (loaded != null) {
                        parts.add(com.miniichat.api.ChatPart(
                            type = "image_url",
                            imageUrl = com.miniichat.api.ChatPart.ImageUrl(
                                url = "data:${loaded.mimeType};base64,${loaded.base64}"
                            )
                        ))
                    } else notes.add("[image unavailable: ${att.name}]")
                }
                "audio" -> {
                    val dur = com.miniichat.util.formatDuration(att.durationMs)
                    // Only add the transcript if the user didn't already paste it into the message.
                    val t = att.transcript?.trim().orEmpty()
                    if (t.isNotEmpty() && !msg.content.contains(t.take(60))) {
                        notes.add("[voice recording ${att.name}, $dur — transcript]:\n${transcriptFilter(t)}")
                    } else {
                        notes.add("[voice recording ${att.name}, $dur]")
                    }
                    if (sendAudio) {
                        val loaded = runCatching {
                            com.miniichat.util.AttachmentLoader.load(
                                resolver, android.net.Uri.parse(att.uri), "audio/wav"
                            )
                        }.getOrNull()
                        if (loaded != null) {
                            parts.add(com.miniichat.api.ChatPart(
                                type = "input_audio",
                                inputAudio = com.miniichat.api.ChatPart.InputAudio(data = loaded.base64, format = "wav")
                            ))
                        } else notes.add("(audio too large to upload, transcript only)")
                    }
                }
                else -> notes.add("[file: ${att.name} (${att.mimeType})]")
            }
        }

        val text = listOf(content, notes.joinToString("\n\n"))
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        if (parts.isEmpty()) return ChatMessage(msg.role, text)
        val all = mutableListOf<com.miniichat.api.ChatPart>()
        if (text.isNotBlank()) all.add(com.miniichat.api.ChatPart(type = "text", text = text))
        all.addAll(parts)
        return ChatMessage(msg.role, text, all)
    }

    private suspend fun appendAssistant(convId: String, msgId: String, content: String) {
        val list = store.snapshot()
        val conv = list.firstOrNull { it.id == convId } ?: return
        val newMsgs = conv.messages.map { if (it.id == msgId) it.copy(content = content) else it }
        store.upsert(conv.copy(messages = newMsgs, updatedAt = System.currentTimeMillis()))
    }

    fun regenerate() {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val msgs = conv.messages
            val lastUserIdx = msgs.indexOfLast { it.role == "user" }
            if (lastUserIdx < 0) return@launch
            val lastUser = msgs[lastUserIdx]
            // drop the user message too: sendMessage() appends it again (avoids duplicated prompts)
            val trimmed = msgs.subList(0, lastUserIdx)
            store.upsert(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()))
            sendMessage(lastUser.content, lastUser.attachments, previous = lastUser)
        }
    }

    /** Branch from a specific user message — drops everything after it and re-sends. */
    fun regenerateFrom(messageId: String) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val msgs = conv.messages
            val idx = msgs.indexOfFirst { it.id == messageId }
            if (idx < 0) return@launch
            val target = msgs[idx]
            if (target.role != "user") return@launch
            val trimmed = msgs.subList(0, idx)
            store.upsert(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()))
            sendMessage(target.content, target.attachments, previous = target)
        }
    }

    /** Delete a single message in the current conversation. */
    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val newMsgs = conv.messages.filterNot { it.id == messageId }
            store.upsert(conv.copy(messages = newMsgs, updatedAt = System.currentTimeMillis()))
        }
    }

    /** Edit a message's text content (no resend). */
    fun editMessage(messageId: String, newContent: String) {
        viewModelScope.launch {
            val convId = _activeId.value ?: return@launch
            val conv = store.snapshot().firstOrNull { it.id == convId } ?: return@launch
            val newMsgs = conv.messages.map {
                if (it.id == messageId) it.copy(content = newContent) else it
            }
            store.upsert(conv.copy(messages = newMsgs, updatedAt = System.currentTimeMillis()))
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { settingsRepo.update(transform) }
    }
}
