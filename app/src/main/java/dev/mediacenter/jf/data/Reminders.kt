package dev.mediacenter.jf.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A programme someone asked to be told of as it starts. Times are in seconds since 1970. */
@Serializable
data class Reminder(
    val programId: String,
    val name: String,
    val channelId: String,
    val channelName: String? = null,
    val start: Long,
    val end: Long,
    val serverId: String,
    val userId: String,
)

/** The reminders set on this TV, kept until their programmes have started. */
class Reminders(context: Context) {
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val list = mutableStateListOf<Reminder>().apply {
        addAll(runCatching { json.decodeFromString<List<Reminder>>(prefs.getString("list", "[]") ?: "[]") }.getOrDefault(emptyList()))
    }

    private fun save() = prefs.edit { putString("list", json.encodeToString(list.toList())) }

    fun has(programId: String) = list.any { it.programId == programId }

    fun add(reminder: Reminder) {
        list.removeAll { it.programId == reminder.programId }
        list.add(reminder)
        save()
    }

    fun remove(programId: String) {
        if (list.removeAll { it.programId == programId }) save()
    }

    /**
     * A reminder of [userId]'s that's due at [now] (its programme starts within [leadSeconds], or began no
     * more than a few minutes ago), taken off the list as it's given out. Ones long past are dropped.
     */
    fun takeDue(now: Long, leadSeconds: Int, serverId: String, userId: String): Reminder? {
        if (list.removeAll { now > it.end || now - it.start > 600 }) save()
        val due = list.filter { it.serverId == serverId && it.userId == userId && it.start - now <= leadSeconds }.minByOrNull { it.start } ?: return null
        remove(due.programId)
        return due
    }
}
