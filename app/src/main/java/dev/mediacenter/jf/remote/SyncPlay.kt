package dev.mediacenter.jf.remote

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import dev.mediacenter.jf.AppLog
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.JellyfinRepository
import dev.mediacenter.jf.data.SyncGroup
import dev.mediacenter.jf.playback.GroupControl
import dev.mediacenter.jf.playback.Repeat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.math.abs

/**
 * Watching together (Jellyfin's SyncPlay). In a group, play, pause, seeking and what's playing belong to
 * everyone: this TV asks the server, and the server tells every player, this one included, what to do and
 * at what moment. Each player says when it's ready, so nobody starts before the slowest has caught up.
 */
class SyncPlay(private val app: AppState) : GroupControl {
    private class Entry(val itemId: String, val playlistItemId: String)

    /** The group this TV is in, if it's in one. */
    var group by mutableStateOf<SyncGroup?>(null)
        private set

    /** The group is holding still until everyone's ready. */
    var waiting by mutableStateOf(false)
        private set

    /** This TV has stopped following what the group's playing (the others carry on without it). */
    var steppedOut by mutableStateOf(false)
        private set

    private val pm get() = app.playback
    private val repo get() = app.repository as? JellyfinRepository
    private val scope get() = app.scope

    private var queue: List<Entry> = emptyList()
    private var index = -1
    private var queueUpdated: Instant = Instant.EPOCH
    private val current get() = queue.getOrNull(index)?.playlistItemId

    /** What the server's clock says less what this TV's does, in milliseconds. */
    private var clockOffset = 0L
    private var clockJob: Job? = null
    private var commandJob: Job? = null
    private var followJob: Job? = null
    private var driftJob: Job? = null
    private var stallJob: Job? = null

    /** The group is playing: it was at [playingFrom] ms at this server time. Null while paused. */
    private var playingSince: Long? = null
    private var playingFrom = 0L

    /** The server's waiting to hear that this player has loaded, or got to where it was sent. */
    private var owesReady = false
    private var saidBuffering = false
    private var nudged = false
    private var startWithMine = false

    private fun serverNow() = System.currentTimeMillis() + clockOffset

    // --- Joining and leaving ---

    suspend fun groups(): List<SyncGroup> = repo?.syncGroups().orEmpty()

    fun create(name: String) = send("New", onFailure = { startWithMine = false }) { put("GroupName", name) }.also { startWithMine = true }

    fun join(id: String) = send("Join") { put("GroupId", id) }

    fun leave() {
        if (group == null) return
        send("Leave")
        left()
    }

    private fun left() {
        group = null
        waiting = false
        steppedOut = false
        startWithMine = false
        queue = emptyList()
        index = -1
        queueUpdated = Instant.EPOCH
        playingSince = null
        owesReady = false
        saidBuffering = false
        listOf(clockJob, commandJob, followJob, driftJob, stallJob).forEach { it?.cancel() }
        steady()
        pm.group = null
    }

    private fun entered(info: JsonObject) {
        val mine = startWithMine
        left()
        // Joining someone else's: what was playing here makes way for the group's. (Left running, its buttons
        // would go to the group instead of to it.)
        if (!mine && pm.nowPlaying.value != null) pm.stop()
        group = SyncGroup(info.text("GroupId") ?: "", info.text("GroupName") ?: "", info.text("State") ?: "", info.strings("Participants"))
        pm.group = this
        pm.setSpeed(1f)
        AppLog.i("SyncPlay", "In a group of ${group?.participants?.size}")
        clockJob = scope.launch {
            // Closely at first, then now and then as clocks drift apart.
            repeat(3) { measureClock(); delay(1_000) }
            while (isActive) { delay(60_000); measureClock() }
        }
        driftJob = scope.launch { while (isActive) { delay(1_000); correctDrift() } }
        // A group started while something's playing starts with that, from here.
        val np = pm.nowPlaying.value
        if (mine && np != null && !np.isLive) {
            pm.player.pause()
            setQueue(np.queue, np.index, pm.player.currentPosition * BaseItem.TicksPerMs)
        }
    }

    /** The line to the server is back: being in a group ended with the old one, on the server's side. */
    fun connected() { if (group != null) { join(group!!.groupId) } }

    /** The app has gone from the screen, or someone else is signing in. */
    fun disconnected() { if (group != null) leave() }

    private suspend fun measureClock() {
        val repo = repo ?: return
        var best = Long.MAX_VALUE
        repeat(4) {
            val sent = System.currentTimeMillis()
            val t0 = SystemClock.elapsedRealtime()
            val (received, replied) = runCatching { repo.serverTime() }.getOrNull() ?: return@repeat
            val trip = SystemClock.elapsedRealtime() - t0
            // The quickest answer has the least room to be wrong in.
            if (trip < best) { best = trip; clockOffset = ((received - sent) + (replied - (sent + trip))) / 2 }
        }
        if (best != Long.MAX_VALUE) send("Ping") { put("Ping", best / 2) }
    }

    // --- What this TV's viewer asks for ---

    override fun play() { send("Unpause") }
    override fun pause() { send("Pause") }
    override fun seek(ms: Long) { send("Seek") { put("PositionTicks", ms.coerceAtLeast(0) * BaseItem.TicksPerMs) } }
    override fun next() { send("NextItem") { put("PlaylistItemId", current) } }
    override fun previous() { send("PreviousItem") { put("PlaylistItemId", current) } }
    override fun skipTo(index: Int) { queue.getOrNull(index)?.let { e -> send("SetPlaylistItem") { put("PlaylistItemId", e.playlistItemId) } } }
    override fun remove(index: Int) {
        val entry = queue.getOrNull(index) ?: return
        send("RemoveFromPlaylist") {
            put("PlaylistItemIds", JsonArray(listOf(JsonPrimitive(entry.playlistItemId))))
            put("ClearPlaylist", false)
            put("ClearPlayingItem", false)
        }
    }
    override fun move(from: Int, to: Int) { queue.getOrNull(from)?.let { e -> send("MovePlaylistItem") { put("PlaylistItemId", e.playlistItemId); put("NewIndex", to) } } }
    override fun setShuffle(on: Boolean) { send("SetShuffleMode") { put("Mode", if (on) "Shuffle" else "Sorted") } }
    override fun setRepeat(repeat: Repeat) {
        send("SetRepeatMode") { put("Mode", when (repeat) { Repeat.Off -> "RepeatNone"; Repeat.One -> "RepeatOne"; Repeat.All -> "RepeatAll" }) }
    }
    override fun setQueue(items: List<BaseItem>, index: Int, startTicks: Long) {
        send("SetNewQueue") {
            put("PlayingQueue", JsonArray(items.map { JsonPrimitive(it.id) }))
            put("PlayingItemPosition", index)
            put("StartPositionTicks", startTicks)
        }
    }
    override fun enqueue(items: List<BaseItem>, next: Boolean) {
        send("Queue") { put("ItemIds", JsonArray(items.map { JsonPrimitive(it.id) })); put("Mode", if (next) "QueueNext" else "Queue") }
    }

    /** Stopped on this TV: the others needn't wait for it any more. */
    override fun stopped() {
        if (steppedOut || group == null) return
        steppedOut = true
        owesReady = false
        saidBuffering = false
        commandJob?.cancel()
        followJob?.cancel()
        stallJob?.cancel()
        send("SetIgnoreWait") { put("IgnoreWait", true) }
    }

    /** Back to what the group's playing. */
    fun stepIn() {
        if (queue.getOrNull(index) == null) { steppedOut = false; return }
        val at = playingSince?.let { playingFrom + serverNow() - it } ?: playingFrom
        follow(at.coerceAtLeast(0) * BaseItem.TicksPerMs)
    }

    val hasQueue get() = queue.isNotEmpty()

    // --- What the server says ---

    fun update(message: JsonObject) {
        val data = message["Data"]
        val name = (data as? JsonPrimitive)?.content
        when (message.text("Type")) {
            "GroupJoined" -> (data as? JsonObject)?.let(::entered)
            "UserJoined" -> { members(); app.toast = "$name has joined" }
            "UserLeft" -> { members(); app.toast = "$name has left" }
            "GroupLeft", "NotInGroup" -> left()
            "GroupDoesNotExist" -> { left(); app.toast = "That group has ended" }
            "CreateGroupDenied", "JoinGroupDenied" -> { startWithMine = false; app.toast = "Your account isn't allowed to do that on this server" }
            "LibraryAccessDenied" -> app.toast = "Not everyone in the group can watch that"
            "StateUpdate" -> {
                val state = (data as? JsonObject)?.text("State") ?: return
                waiting = state == "Waiting"
                group = group?.copy(state = state)
            }
            "PlayQueue" -> (data as? JsonObject)?.let(::queueChanged)
        }
    }

    /** Who's in the group, from the server: the same person can be in it on two devices, so names can't just be added and taken away. */
    private fun members() {
        val id = group?.groupId ?: return
        scope.launch {
            val now = runCatching { groups() }.getOrNull()?.firstOrNull { it.groupId == id } ?: return@launch
            if (group?.groupId == id) group = group?.copy(participants = now.participants)
        }
    }

    private fun queueChanged(data: JsonObject) {
        if (group == null) return
        val updated = data.text("LastUpdate")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.EPOCH
        if (updated < queueUpdated) return
        queueUpdated = updated
        val before = current
        queue = (data["Playlist"] as? JsonArray).orEmpty().mapNotNull { e ->
            (e as? JsonObject)?.let { Entry(it.text("ItemId") ?: return@let null, it.text("PlaylistItemId") ?: return@let null) }
        }
        index = data.int("PlayingItemIndex") ?: -1
        if (current == null) return
        val shuffle = data.text("ShuffleMode") == "Shuffle"
        val repeat = when (data.text("RepeatMode")) { "RepeatOne" -> Repeat.One; "RepeatAll" -> Repeat.All; else -> Repeat.Off }
        val reason = data.text("Reason")
        val startTicks = data.long("StartPositionTicks") ?: 0L
        if (current != before || reason in setOf("NewPlaylist", "SetCurrentItem", "NextItem", "PreviousItem")) {
            // Joined part way through: the start position is where it was when that was last set.
            val playing = (data["IsPlaying"] as? JsonPrimitive)?.content == "true"
            playingSince = if (playing) updated.toEpochMilli() else null
            playingFrom = startTicks / BaseItem.TicksPerMs
            val now = if (playing) startTicks + (serverNow() - updated.toEpochMilli()).coerceAtLeast(0) * BaseItem.TicksPerMs else startTicks
            follow(now, shuffle, repeat)
        } else if (!steppedOut) scope.launch {
            // Only the list has changed: what's playing carries on.
            val items = runCatching { itemsOf(queue) }.getOrNull() ?: return@launch
            pm.groupQueue(items, index, shuffle, repeat)
        }
    }

    private suspend fun itemsOf(entries: List<Entry>): List<BaseItem> {
        val known = repo?.itemsById(entries.map { it.itemId }.distinct()).orEmpty().associateBy { it.id.replace("-", "") }
        return entries.map { known[it.itemId.replace("-", "")] ?: BaseItem(id = it.itemId, name = "not available to you") }
    }

    /** Loads what the group's on, and holds still until the server says play. */
    private fun follow(startTicks: Long, shuffle: Boolean = false, repeat: Repeat = Repeat.Off) {
        if (steppedOut) { steppedOut = false; send("SetIgnoreWait") { put("IgnoreWait", false) } }
        commandJob?.cancel()
        followJob?.cancel()
        steady()
        val entry = queue.getOrNull(index) ?: return
        followJob = scope.launch {
            try {
                val items = itemsOf(queue)
                if (queue.getOrNull(index) !== entry) return@launch
                owesReady = true
                app.finishIntro()
                app.screensaver = false
                pm.playFromGroup(items, index, startTicks, shuffle, repeat)
                app.navigator.showPlayer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.toast = "Couldn't open what the group is watching: ${e.message}"
                stopped()
            }
        }
    }

    fun command(data: JsonObject) {
        if (group == null || steppedOut) return
        val name = data.text("Command") ?: return
        if (name != "Stop" && data.text("PlaylistItemId") != current) return
        val at = data.text("When")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: serverNow()
        val position = (data.long("PositionTicks") ?: 0L) / BaseItem.TicksPerMs
        commandJob?.cancel()
        commandJob = scope.launch {
            // Still loading: play or pause from the new place once there's something to do it to.
            followJob?.join()
            val player = pm.player
            suspend fun moment() { val wait = at - serverNow(); if (wait > 0) delay(wait.coerceAtMost(30_000)) }
            when (name) {
                "Unpause" -> {
                    playingFrom = position
                    playingSince = at
                    if (abs(player.currentPosition - position) > 400 && serverNow() < at) player.seekTo(position)
                    moment()
                    val late = serverNow() - at
                    if (late > 1_500) player.seekTo(position + late)
                    player.play()
                }
                "Pause" -> {
                    moment()
                    playingSince = null
                    playingFrom = position
                    steady()
                    player.pause()
                    if (abs(player.currentPosition - position) > 100) player.seekTo(position)
                }
                "Seek" -> {
                    moment()
                    playingSince = null
                    playingFrom = position
                    steady()
                    player.pause()
                    owesReady = true
                    player.seekTo(position)
                    if (player.playbackState == Player.STATE_READY) playerState(Player.STATE_READY)
                }
                "Stop" -> { playingSince = null; pm.stop() }
            }
        }
    }

    // --- Keeping in step ---

    override fun loading() { owesReady = true }

    override fun playerState(state: Int) {
        if (group == null || steppedOut) return
        stallJob?.cancel()
        when (state) {
            Player.STATE_READY -> if (owesReady || saidBuffering) {
                owesReady = false
                saidBuffering = false
                report("Ready")
            }
            // A stall that lasts holds everyone up, so nobody gets ahead.
            Player.STATE_BUFFERING -> if (!owesReady && playingSince != null) stallJob = scope.launch {
                delay(3_000)
                saidBuffering = true
                report("Buffering")
            }
        }
    }

    private fun report(what: String) {
        val player = pm.player
        send(what) {
            put("When", Instant.ofEpochMilli(serverNow()).toString())
            put("PositionTicks", player.currentPosition * BaseItem.TicksPerMs)
            put("IsPlaying", player.playWhenReady)
            put("PlaylistItemId", current)
        }
    }

    private var lastJump = 0L

    /** A little ahead or behind: plays very slightly slower or faster until it's level. A lot: jumps. */
    private fun correctDrift() {
        val since = playingSince ?: return steady()
        if (steppedOut || waiting || owesReady || saidBuffering || pm.nowPlaying.value == null) return
        val player = pm.player
        if (!player.isPlaying) return
        val behind = playingFrom + (serverNow() - since) - player.currentPosition
        val now = SystemClock.elapsedRealtime()
        when {
            abs(behind) > 1_500 -> if (now - lastJump > 10_000) {
                lastJump = now
                AppLog.i("SyncPlay", "$behind ms out: jumping")
                player.seekTo(player.currentPosition + behind)
            }
            abs(behind) > (if (nudged) 40 else 150) -> { nudged = true; player.setPlaybackSpeed(if (behind > 0) 1.05f else 0.95f) }
            else -> steady()
        }
    }

    private fun steady() {
        if (!nudged) return
        nudged = false
        pm.player.setPlaybackSpeed(1f)
    }

    private fun send(action: String, onFailure: () -> Unit = {}, body: (JsonObjectBuilder.() -> Unit)? = null) {
        val repo = repo ?: return
        scope.launch {
            try {
                repo.syncPlay(action, body?.let { buildJsonObject(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("SyncPlay", "$action failed: ${e.message}")
                onFailure()
                if (action !in setOf("Ping", "Ready", "Buffering", "Leave", "SetIgnoreWait")) {
                    app.toast = if (e.message.orEmpty().contains("403")) "Your account isn't allowed to do that on this server" else "The server couldn't do that for the group"
                }
            }
        }
    }
}
