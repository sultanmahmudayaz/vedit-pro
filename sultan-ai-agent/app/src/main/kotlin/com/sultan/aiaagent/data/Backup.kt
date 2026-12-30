package com.sultan.aiaagent.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Everything the user may take along. API keys and tokens are deliberately absent. */
@Serializable
data class BackupFile(
    val format: Int = 1,
    val memories: List<Memory>,
    val conversations: List<Conversation>,
    val messages: List<Message>,
    val workflows: List<Workflow>,
    val profiles: List<AppProfile>,
)

class Backup(private val context: Context, private val db: AppDatabase) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val file = BackupFile(
            memories = db.memory().latest(Int.MAX_VALUE), conversations = db.chat().allConversations(), messages = db.chat().allMessages(),
            workflows = db.automation().allWorkflows(), profiles = db.automation().allProfiles(),
        )
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.encodeToString(file).toByteArray()) }
    }

    /** Adds to the existing data. Imported workflows stay switched off until the user reviews them. */
    suspend fun import(uri: Uri): Int = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        val file = json.decodeFromString<BackupFile>(text)
        require(file.format == 1) { "Unsupported backup version ${file.format}" }
        db.withTransaction {
            file.memories.forEach { if (db.memory().find(it.text) == null) db.memory().save(it.copy(id = 0)) }
            val ids = file.conversations.associate { it.id to db.chat().insert(it.copy(id = 0)) }
            file.messages.forEach { m -> ids[m.conversationId]?.let { db.chat().insert(m.copy(id = 0, conversationId = it)) } }
            file.workflows.forEach { db.automation().save(it.copy(id = 0, enabled = false)) }
            file.profiles.forEach { db.automation().save(it) }
        }
        file.memories.size + file.conversations.size + file.workflows.size + file.profiles.size
    }
}
