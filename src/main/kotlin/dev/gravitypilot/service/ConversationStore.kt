package dev.gravitypilot.service

import dev.gravitypilot.protocol.MiniJson
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ChatMessageRecord(
    val role: String, // "user" | "assistant" | "error"
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SavedConversation(
    val localId: String = UUID.randomUUID().toString(),
    var title: String = "New Chat",
    var agyConversationId: String? = null,
    var updatedAtMs: Long = System.currentTimeMillis(),
    val messages: MutableList<ChatMessageRecord> = ArrayList()
)

/**
 * Lightweight, zero-dependency JSON store for GravityPilot conversations.
 * Persisted in `~/.gravitypilot/conversations.json` so switching or starting a new chat
 * never discards previous conversations.
 */
class ConversationStore(
    private val file: File = defaultStoreFile()
) {
    private val conversations = ArrayList<SavedConversation>()

    init {
        load()
    }

    @Synchronized
    fun list(): List<SavedConversation> =
        conversations.sortedByDescending { it.updatedAtMs }

    @Synchronized
    fun get(localId: String): SavedConversation? =
        conversations.firstOrNull { it.localId == localId }

    @Synchronized
    fun upsert(conv: SavedConversation) {
        conv.updatedAtMs = System.currentTimeMillis()
        val idx = conversations.indexOfFirst { it.localId == conv.localId }
        if (idx >= 0) {
            conversations[idx] = conv
        } else {
            conversations.add(conv)
        }
        save()
    }

    @Synchronized
    fun delete(localId: String) {
        if (conversations.removeAll { it.localId == localId }) {
            save()
        }
    }

    @Synchronized
    private fun load() {
        conversations.clear()
        if (!file.isFile) return
        runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            val root = MiniJson.parseObject(raw)
            val list = root["conversations"] as? List<*> ?: return
            for (item in list) {
                @Suppress("UNCHECKED_CAST")
                val map = item as? Map<String, Any?> ?: continue
                val localId = (map["localId"] as? String).orEmpty().ifBlank { UUID.randomUUID().toString() }
                val title = (map["title"] as? String).orEmpty().ifBlank { "New Chat" }
                val agyId = (map["agyConversationId"] as? String)?.takeIf { it.isNotBlank() }
                val updatedAt = (map["updatedAtMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
                val msgs = ArrayList<ChatMessageRecord>()
                val rawMsgs = map["messages"] as? List<*> ?: emptyList<Any?>()
                for (m in rawMsgs) {
                    @Suppress("UNCHECKED_CAST")
                    val mm = m as? Map<String, Any?> ?: continue
                    val role = (mm["role"] as? String).orEmpty()
                    val text = (mm["text"] as? String).orEmpty()
                    val ts = (mm["timestampMs"] as? Number)?.toLong() ?: updatedAt
                    if (role.isNotBlank()) msgs.add(ChatMessageRecord(role, text, ts))
                }
                conversations.add(SavedConversation(localId, title, agyId, updatedAt, msgs))
            }
        }
    }

    @Synchronized
    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val trimmed = conversations.sortedByDescending { it.updatedAtMs }.take(50)
            val payload = linkedMapOf(
                "conversations" to trimmed.map { c ->
                    linkedMapOf(
                        "localId" to c.localId,
                        "title" to c.title,
                        "agyConversationId" to c.agyConversationId,
                        "updatedAtMs" to c.updatedAtMs,
                        "messages" to c.messages.map { m ->
                            linkedMapOf(
                                "role" to m.role,
                                "text" to m.text,
                                "timestampMs" to m.timestampMs
                            )
                        }
                    )
                }
            )
            file.writeText(MiniJson.stringify(payload), StandardCharsets.UTF_8)
        }
    }

    companion object {
        fun defaultStoreFile(): File {
            val home = System.getProperty("user.home").orEmpty()
            return if (home.isNotBlank()) {
                File(home, ".gravitypilot/conversations.json")
            } else {
                File(System.getProperty("java.io.tmpdir"), "gravitypilot-conversations.json")
            }
        }

        fun formatRelativeTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
            val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
            return when {
                diffSec < 60L -> "now"
                diffSec < 3600L -> "${diffSec / 60L}m"
                diffSec < 86400L -> "${diffSec / 3600L}h"
                else -> "${diffSec / 86400L}d"
            }
        }

        fun makeTitle(prompt: String): String {
            val single = prompt.replace(Regex("\\s+"), " ").trim()
            return if (single.length <= 36) single.ifEmpty { "New Chat" } else single.take(35) + "…"
        }

        /**
         * Reads local `agy` CLI conversations (read-only) from `~/.gemini/antigravity/conversations/` (.db files)
         * and resolves friendly titles from `brain/<id>/.system_generated/logs/transcript.jsonl` when present.
         */
        fun listAllAgyConversations(maxCount: Int = 30): List<SavedConversation> {
            val home = System.getProperty("user.home").orEmpty()
            if (home.isBlank()) return emptyList()
            val convDir = File(home, ".gemini/antigravity/conversations")
            if (!convDir.isDirectory) return emptyList()
            val brainDir = File(home, ".gemini/antigravity/brain")

            return runCatching {
                convDir.listFiles { f -> f.isFile && f.name.endsWith(".db") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(maxCount)
                    ?.map { dbFile ->
                        val cid = dbFile.name.removeSuffix(".db")
                        val title = extractFirstPromptTitle(brainDir, cid) ?: "Chat ${cid.take(8)}"
                        SavedConversation(
                            localId = "agy:$cid",
                            title = title,
                            agyConversationId = cid,
                            updatedAtMs = dbFile.lastModified()
                        )
                    }
                    .orEmpty()
            }.getOrDefault(emptyList())
        }

        private fun extractFirstPromptTitle(brainDir: File, convId: String): String? {
            val transcript = File(brainDir, "$convId/.system_generated/logs/transcript.jsonl")
            if (!transcript.isFile) return null
            return runCatching {
                transcript.useLines(StandardCharsets.UTF_8) { lines ->
                    for (line in lines.take(40)) {
                        if (!line.contains("USER_INPUT") && !line.contains("\"USER_REQUEST\"") && !line.contains("\"user\"")) {
                            continue
                        }
                        val obj = runCatching { MiniJson.parseObject(line) }.getOrNull() ?: continue
                        val type = (obj["type"] as? String).orEmpty()
                        val role = (obj["role"] as? String).orEmpty()
                        if (!type.equals("USER_INPUT", ignoreCase = true) && !role.equals("user", ignoreCase = true)) {
                            continue
                        }
                        val rawContent = (obj["content"] as? String).orEmpty()
                        if (rawContent.isBlank()) continue
                        val extracted = rawContent
                            .substringAfter("<USER_REQUEST>", rawContent)
                            .substringBefore("</USER_REQUEST>")
                            .trim()
                        if (extracted.isNotEmpty()) {
                            return@useLines makeTitle(extracted)
                        }
                    }
                    null
                }
            }.getOrNull()
        }
    }
}
