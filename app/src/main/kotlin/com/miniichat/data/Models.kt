package com.miniichat.data

import kotlinx.serialization.Serializable

enum class Role { user, assistant, system }

@Serializable
data class Attachment(
    val type: String,        // "image" | "file" | "audio"
    val uri: String,         // content:// or file path
    val mimeType: String,
    val name: String,
    val sizeBytes: Long = 0,
    /** Audio only: duration of the recording. */
    val durationMs: Long = 0,
    /** Audio only: local whisper transcript, if one was made. */
    val transcript: String? = null
)

@Serializable
data class Message(
    val id: String,
    val role: String,
    val content: String,
    val attachments: List<Attachment> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    /** Result of the "organise dictation" pre-pass (user messages only), reused on regenerate. */
    val organized: String? = null,
    /** Hash of the input [organized] was made from; a different input invalidates it. */
    val organizedKey: String? = null
)

@Serializable
data class Conversation(
    val id: String,
    val title: String,
    val messages: List<Message> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Hidden from the main chat list (e.g. after its result was accepted into the wiki). */
    val archived: Boolean = false,
    /** Wiki note created from this chat, if any. */
    val wikiNoteId: String? = null,
    /** This chat extends an existing page: replies are full updated pages, Accept updates that note. */
    val updatesNoteId: String? = null,
    /** Document template the replies of this chat follow (null/"" = free answer). */
    val templateId: String? = null
)
