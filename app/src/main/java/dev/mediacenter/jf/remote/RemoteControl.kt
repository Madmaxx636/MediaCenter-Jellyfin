package dev.mediacenter.jf.remote

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.C
import dev.mediacenter.jf.AppLog
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.JellyfinRepository
import dev.mediacenter.jf.playback.Repeat
import dev.mediacenter.jf.ui.SearchDest
import dev.mediacenter.jf.ui.SettingsDest
import dev.mediacenter.jf.ui.screens.open
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
internal fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

/**
 * This TV as a place to play things from other Jellyfin apps: they see it in their "play on" list and
 * can send it something to play, control it and send it messages. Only while the app is on screen,
 * someone's signed in, and their PIN (if any) has been given.
 */
class RemoteControl(private val app: AppState) {
    private val pm get() = app.playback
    private var socket: ServerSocket? = null

    /** The app is on screen. */
    var foreground by mutableStateOf(false)

    /** Presses a button of the TV remote's, for the arrows in other apps' remote control pages. */
    var pressKey: ((Int) -> Unit)? = null

    fun start() {
        app.scope.launch {
            snapshotFlow { (app.repository as? JellyfinRepository)?.takeIf { foreground && !app.locked } }.collectLatest { repo ->
                socket?.close()
                socket = null
                if (repo == null) { app.syncPlay.disconnected(); return@collectLatest }
                socket = repo.socket(
                    app.scope,
                    onOpen = { app.scope.launch { announce(repo) }; app.syncPlay.connected() },
                    onMessage = ::receive,
                ).also { it.open() }
            }
        }
        app.scope.launch {
            // Turning it off in settings takes the TV off the other apps' lists straight away.
            var first = true
            snapshotFlow { app.settings.remoteControl.value }.collect {
                if (!first) (app.repository as? JellyfinRepository)?.let { announce(it) }
                first = false
            }
        }
    }

    private suspend fun announce(repo: JellyfinRepository) {
        try {
            repo.announce(app.settings.remoteControl.value, Commands)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w("Remote", "Couldn't tell the server what this TV can do: ${e.message}")
        }
    }

    private fun receive(type: String, data: JsonElement?) {
        val body = data as? JsonObject
        when (type) {
            "SyncPlayCommand" -> body?.let(app.syncPlay::command)
            "SyncPlayGroupUpdate" -> body?.let(app.syncPlay::update)
            "Play", "Playstate", "GeneralCommand" -> {
                if (body == null || !app.settings.remoteControl.value || app.locked) return
                AppLog.i("Remote", "$type ${body.text("PlayCommand") ?: body.text("Command") ?: body.text("Name") ?: ""}")
                // Someone's using the TV, if from the sofa: no screensaver, and the sleep timer starts over.
                app.lastInputAt = android.os.SystemClock.elapsedRealtime()
                app.screensaver = false
                app.idleLong = false
                pm.userActivity()
                when (type) {
                    "Play" -> play(body)
                    "Playstate" -> playstate(body)
                    else -> general(body.text("Name") ?: return, body["Arguments"] as? JsonObject ?: JsonObject(emptyMap()))
                }
            }
        }
    }

    private fun play(body: JsonObject) {
        val ids = body.strings("ItemIds")
        val repo = app.repository as? JellyfinRepository ?: return
        if (ids.isEmpty()) return
        app.finishIntro()
        app.scope.launch {
            try {
                val command = body.text("PlayCommand") ?: "PlayNow"
                val items = (if (command == "PlayInstantMix") repo.instantMix(ids.first()) else repo.itemsById(ids)).filter { it.isAudio || it.isVideo || it.isChannel }
                if (items.isEmpty()) { app.toast = "That can't be played on this TV"; return@launch }
                when (command) {
                    "PlayNext" -> pm.playNext(items)
                    "PlayLast" -> pm.enqueue(items)
                    else -> {
                        val queue = if (command == "PlayShuffle") items.shuffled() else items
                        // The place to start is a number in the list sent, which may have held things left out here.
                        val index = ids.getOrNull(body.int("StartIndex") ?: 0)?.let { id -> queue.indexOfFirst { it.id == id } }?.takeIf { it >= 0 && command == "PlayNow" } ?: 0
                        body.text("MediaSourceId")?.let { source -> if (source != (app.settings.version(queue[index].id) ?: queue[index].id)) app.settings.setVersion(queue[index].id, source) }
                        pm.play(queue, index, startTicks = body.long("StartPositionTicks") ?: 0L)
                    }
                }
                if (command != "PlayNext" && command != "PlayLast") app.navigator.showPlayer()
                else app.toast = "Added to the queue from another device"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.toast = "Couldn't play what was sent here: ${e.message}"
            }
        }
    }

    private fun playstate(body: JsonObject) {
        if (pm.nowPlaying.value == null) return
        when (body.text("Command")) {
            "Stop" -> pm.stop()
            "Pause" -> pm.pause()
            "Unpause" -> pm.resume()
            "PlayPause" -> pm.togglePlayPause()
            "NextTrack" -> pm.nowPlaying.value?.let { if (it.isLive) pm.channel(1) else pm.skipTo(it.index + 1) }
            "PreviousTrack" -> pm.nowPlaying.value?.let { if (it.isLive) pm.channel(-1) else if (it.index > 0) pm.skipTo(it.index - 1) else pm.seek(0) }
            "Seek" -> pm.seek((body.long("SeekPositionTicks") ?: return) / BaseItem.TicksPerMs)
            "Rewind" -> pm.replay()
            "FastForward" -> pm.skip()
        }
    }

    private fun general(name: String, args: JsonObject) {
        when (name) {
            "DisplayMessage" -> app.toast = listOfNotNull(args.text("Header"), args.text("Text")).filter { it.isNotBlank() }.joinToString(": ").take(300).ifEmpty { null }
            "SetVolume" -> args.int("Volume")?.let { pm.setVolume(it / 100f) }
            "VolumeUp" -> pm.setVolume(pm.volume.value + 0.05f)
            "VolumeDown" -> pm.setVolume(pm.volume.value - 0.05f)
            "Mute" -> pm.setMuted(true)
            "Unmute" -> pm.setMuted(false)
            "ToggleMute" -> pm.setMuted(!pm.muted.value)
            "SetAudioStreamIndex" -> args.int("Index")?.let { pm.selectStream(C.TRACK_TYPE_AUDIO, it) }
            "SetSubtitleStreamIndex" -> args.int("Index")?.let { pm.selectStream(C.TRACK_TYPE_TEXT, it) }
            "SetRepeatMode" -> pm.setRepeat(when (args.text("RepeatMode")) { "RepeatAll" -> Repeat.All; "RepeatOne" -> Repeat.One; else -> Repeat.Off })
            "SetShuffleQueue" -> pm.nowPlaying.value?.let { if (it.shuffle != (args.text("ShuffleMode") == "Shuffle")) pm.toggleShuffle() }
            "GoHome" -> { app.finishIntro(); app.navigator.reset() }
            "GoToSettings" -> { app.finishIntro(); app.navigator.push(SettingsDest()) }
            "GoToSearch" -> { app.finishIntro(); if (app.navigator.current !is SearchDest) app.navigator.push(SearchDest()) }
            "DisplayContent" -> {
                val id = args.text("ItemId") ?: return
                val repo = app.repository ?: return
                // Browsing along on the TV; not over something that's playing full screen.
                if (app.navigator.current is dev.mediacenter.jf.ui.PlayerDest) return
                app.finishIntro()
                app.scope.launch { runCatching { repo.item(id) }.onSuccess { app.open(it, listOf(it), null) } }
            }
            else -> Keys[name]?.let { pressKey?.invoke(it) }
        }
    }

    private companion object {
        val Keys = mapOf(
            "MoveUp" to KeyEvent.KEYCODE_DPAD_UP, "MoveDown" to KeyEvent.KEYCODE_DPAD_DOWN,
            "MoveLeft" to KeyEvent.KEYCODE_DPAD_LEFT, "MoveRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "Select" to KeyEvent.KEYCODE_DPAD_CENTER, "Back" to KeyEvent.KEYCODE_BACK,
        )
        val Commands = Keys.keys.toList() + listOf(
            "DisplayMessage", "SetVolume", "VolumeUp", "VolumeDown", "Mute", "Unmute", "ToggleMute", "SetAudioStreamIndex", "SetSubtitleStreamIndex",
            "SetRepeatMode", "SetShuffleQueue", "GoHome", "GoToSettings", "GoToSearch", "DisplayContent", "PlayState", "PlayNext", "PlayMediaSource",
        )
    }
}
