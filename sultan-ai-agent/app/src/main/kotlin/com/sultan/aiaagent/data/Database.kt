package com.sultan.aiaagent.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "conversations")
data class Conversation(@PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val updatedAt: Long)

@Serializable
@Entity(
    tableName = "messages", indices = [Index("conversationId")],
    foreignKeys = [ForeignKey(Conversation::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class Message(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val fromUser: Boolean,
    val text: String,
    val createdAt: Long,
    val isError: Boolean = false,
    /** The text may contain words written by other people or apps. */
    val untrusted: Boolean = false,
    val source: String = "",
)

@Serializable
@Entity(tableName = "memories")
data class Memory(@PrimaryKey(autoGenerate = true) val id: Long = 0, val category: String, val text: String, val updatedAt: Long)

@Serializable
data class StepLog(val description: String, val status: String, val result: String)

@Entity(tableName = "tasks")
data class TaskRun(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val command: String,
    val source: String,
    val status: String,
    val result: String = "",
    val provider: String = "",
    val model: String = "",
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    /** Null when no price is known for the model. */
    val costUsd: Double? = null,
    val steps: String = "[]",
    val startedAt: Long,
    val finishedAt: Long? = null,
)

@Serializable
@Entity(tableName = "reminders")
data class Reminder(@PrimaryKey(autoGenerate = true) val id: Long = 0, val text: String, val at: Long, val done: Boolean = false)

enum class Trigger { MANUAL, DAILY, HOURS, CHARGING }

@Serializable
@Entity(tableName = "workflows")
data class Workflow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val command: String,
    val trigger: String = Trigger.MANUAL.name,
    /** Minutes after midnight for DAILY, number of hours for HOURS. */
    val value: Int = 0,
    val enabled: Boolean = true,
)

@Serializable
@Entity(tableName = "app_profiles")
data class AppProfile(@PrimaryKey val packageName: String, val alias: String = "", val automationAllowed: Boolean = true, val notes: String = "")

data class UsageTotal(val provider: String, val model: String, val input: Long, val output: Long, val cost: Double?)

@Dao
interface ChatDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC") fun conversations(): Flow<List<Conversation>>
    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY id") fun messages(id: Long): Flow<List<Message>>
    @Query("SELECT * FROM (SELECT * FROM messages WHERE conversationId = :id ORDER BY id DESC LIMIT :limit) ORDER BY id") suspend fun recent(id: Long, limit: Int): List<Message>
    @Query("SELECT COUNT(*) FROM conversations WHERE id = :id") suspend fun exists(id: Long): Int
    @Insert suspend fun insert(c: Conversation): Long
    @Insert suspend fun insert(m: Message): Long
    @Query("UPDATE conversations SET updatedAt = :at WHERE id = :id") suspend fun touch(id: Long, at: Long)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM conversations") suspend fun clear()
    @Query("SELECT * FROM conversations") suspend fun allConversations(): List<Conversation>
    @Query("SELECT * FROM messages") suspend fun allMessages(): List<Message>
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC") fun all(): Flow<List<Memory>>
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC LIMIT :limit") suspend fun latest(limit: Int): List<Memory>
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun get(id: Long): Memory?
    @Query("SELECT * FROM memories WHERE text = :text LIMIT 1") suspend fun find(text: String): Memory?
    @Upsert suspend fun save(m: Memory)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM memories") suspend fun clear()
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY id DESC LIMIT 300") fun all(): Flow<List<TaskRun>>
    @Insert suspend fun insert(t: TaskRun): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun replace(t: TaskRun)
    @Query("DELETE FROM tasks") suspend fun clear()
    /** Runs that were cut off when the process died. */
    @Query("UPDATE tasks SET status = 'INTERRUPTED', finishedAt = :at WHERE status = 'RUNNING'") suspend fun closeInterrupted(at: Long)
    @Query("SELECT provider, model, SUM(inputTokens) AS input, SUM(outputTokens) AS output, SUM(costUsd) AS cost FROM tasks WHERE provider != '' GROUP BY provider, model ORDER BY input DESC")
    fun usage(): Flow<List<UsageTotal>>
}

@Dao
interface AutomationDao {
    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY at") fun reminders(): Flow<List<Reminder>>
    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY at") suspend fun pendingReminders(): List<Reminder>
    @Query("SELECT * FROM reminders WHERE id = :id") suspend fun reminder(id: Long): Reminder?
    @Insert suspend fun insert(r: Reminder): Long
    @Query("UPDATE reminders SET done = 1 WHERE id = :id") suspend fun finishReminder(id: Long)
    @Query("DELETE FROM reminders WHERE id = :id") suspend fun deleteReminder(id: Long)
    @Query("SELECT * FROM workflows ORDER BY name") fun workflows(): Flow<List<Workflow>>
    @Query("SELECT * FROM workflows") suspend fun allWorkflows(): List<Workflow>
    @Query("SELECT * FROM workflows WHERE id = :id") suspend fun workflow(id: Long): Workflow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(w: Workflow): Long
    @Query("DELETE FROM workflows WHERE id = :id") suspend fun deleteWorkflow(id: Long)
    @Query("SELECT * FROM app_profiles") fun profiles(): Flow<List<AppProfile>>
    @Query("SELECT * FROM app_profiles") suspend fun allProfiles(): List<AppProfile>
    @Query("SELECT * FROM app_profiles WHERE packageName = :pkg") suspend fun profile(pkg: String): AppProfile?
    @Upsert suspend fun save(p: AppProfile)
}

@Database(
    entities = [Conversation::class, Message::class, Memory::class, TaskRun::class, Reminder::class, Workflow::class, AppProfile::class],
    version = 1,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chat(): ChatDao
    abstract fun memory(): MemoryDao
    abstract fun tasks(): TaskDao
    abstract fun automation(): AutomationDao

    companion object {
        fun open(context: Context) = Room.databaseBuilder(context, AppDatabase::class.java, "sultan.db").build()
    }
}
