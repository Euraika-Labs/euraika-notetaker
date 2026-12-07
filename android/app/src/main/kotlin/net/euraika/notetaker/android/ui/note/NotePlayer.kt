package net.euraika.notetaker.android.ui.note

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.android.recording.RecordingController
import net.euraika.notetaker.kit.player.AudioSource
import net.euraika.notetaker.kit.player.PlayerLogic
import net.euraika.notetaker.kit.sync.ConnectionStatus
import net.euraika.notetaker.kit.sync.SyncError
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Plays one note's audio (the iPhone's NotePlayer): this phone's own recording if it still has it, else the computer's,
 * fetched on demand into its cache. A call recorded on the computer has two tracks (theirs and the mic); each gets a
 * MediaPlayer, kept in step. Use it on the main thread.
 */
class NotePlayer(private val scope: CoroutineScope) {
    sealed class State {
        data object Loading : State()
        /** nothing here and no computer in reach */
        data object Nearby : State()
        /** the computer has none for this meeting */
        data object NoAudio : State()
        data class Downloading(val progress: Double) : State()
        data object Ready : State()
        data class Failed(val message: String) : State()
    }

    var state by mutableStateOf<State>(State.Loading)
        private set
    var playing by mutableStateOf(false)
        private set
    var positionMs by mutableIntStateOf(0)
        private set
    var durationMs by mutableIntStateOf(0)
        private set
    var rate by mutableDoubleStateOf(1.0)
        private set
    /** played or moved: only then is a line marked */
    var touched by mutableStateOf(false)
        private set
    /** the finger is on the scrubber */
    var scrubbing = false
    /** the audio files being played, once ready: what Share audio sends */
    var files by mutableStateOf<List<File>>(emptyList())
        private set

    private var players: List<MediaPlayer> = emptyList()
    private var loading: Job? = null
    private var ticker: Job? = null
    /** a moment to jump to as soon as the audio is ready (an Ask source) */
    private var pendingSeek: Int? = null

    val isReady: Boolean get() = state == State.Ready
    private val isDownloading: Boolean get() = state is State.Downloading

    /** Not while a meeting is being recorded: the microphone comes first. */
    val blocked: Boolean get() = RecordingController.liveId != null

    // MARK: - Loading

    /** Finds the audio and gets it ready. Safe to call again (connected later, or Try again). */
    fun load(meetingId: String, model: AppModel, startAt: Int? = null) {
        if (startAt != null) pendingSeek = PlayerLogic.seekMs(startAt)
        if (isReady || isDownloading) return
        loading?.cancel()
        loading = scope.launch { run(meetingId, model) }
    }

    private suspend fun run(id: String, model: AppModel) {
        val store = model.store
        if (store.audioDeleted(id)) { state = State.NoAudio; return }
        files = emptyList()
        val engine = model.engine
        // sample meetings have a pretend computer, with nothing in the real computer's cache
        val real = engine === model.sync
        val status = engine.status.value
        val phone = runCatching { store.localRecording(id) }.getOrNull()
            ?.takeIf { it.uploadedAt == null && it.audioFile.exists() }?.audioFile
        val cached = if (real) listOf("them", "me").mapNotNull { engine.cachedAudio(id, it) } else emptyList()
        when (PlayerLogic.source(phone != null, cached.isNotEmpty(), real && status is ConnectionStatus.Connected, real && status.isPaired)) {
            AudioSource.Phone -> prepare(listOf(phone!!), model)
            AudioSource.Cached -> prepare(cached, model)
            AudioSource.ComputerAway -> state = State.Nearby
            AudioSource.None -> state = State.NoAudio
            AudioSource.Computer -> {
                state = State.Downloading(0.0)
                val got = ArrayList<File>()
                try {
                    try {
                        // "them" is the call (or the room); "me" is this person's mic on a computer-recorded call
                        got.add(engine.audioFile(id, "them") { p -> scope.launch { fetching(p * 0.85) } })
                    } catch (e: SyncError.Remote) {
                        if (e.code != "gone") throw e
                    }
                    fetching(0.85)
                    try {
                        got.add(engine.audioFile(id, "me"))
                    } catch (e: SyncError.Remote) {
                        if (e.code != "gone" && got.isEmpty()) throw e
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        // the call is still playable if its optional microphone track fails
                        if (got.isEmpty()) throw e
                    }
                    if (got.isEmpty()) { state = State.NoAudio; return }
                    prepare(got, model)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: SyncError.UnplayableAudio) {
                    state = State.Failed(model.context.getString(R.string.audio_cant_play))
                } catch (e: Exception) {
                    Log.w("Euraika-Notetaker", "audio didn't load", e)
                    // the connection went mid-way: nearby again, or a plain failure while it is up
                    state = if (model.engine.status.value is ConnectionStatus.Connected) State.Failed(model.context.getString(R.string.audio_not_loaded))
                    else State.Nearby
                }
            }
        }
    }

    private fun fetching(p: Double) { if (isDownloading) state = State.Downloading(p) }

    private suspend fun prepare(list: List<File>, model: AppModel) {
        files = list
        val made = try {
            withContext(Dispatchers.IO) {
                list.map { f ->
                    MediaPlayer().apply {
                        setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        setDataSource(f.path)
                        prepare()
                    }
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Log.w("Euraika-Notetaker", "audio can't play", e)
            state = State.Failed(model.context.getString(R.string.audio_cant_play))
            return
        }
        val duration = made.maxOf { it.duration }
        if (duration <= 0) {
            made.forEach { it.release() }
            state = State.Failed(model.context.getString(R.string.audio_cant_play))
            return
        }
        players = made
        durationMs = duration
        made.maxBy { it.duration }.setOnCompletionListener { reachedEnd() }
        state = State.Ready
        pendingSeek?.let { pendingSeek = null; seek(it) }
    }

    private fun reachedEnd() {
        playing = false
        positionMs = durationMs
        ticker?.cancel()
    }

    // MARK: - Controls

    fun toggle() = if (playing) pause() else play()

    fun play() {
        if (players.isEmpty() || blocked) return
        if (positionMs >= durationMs - 50) seek(0)
        touched = true
        for (p in players) {
            if (positionMs < p.duration) {
                p.start()
                runCatching { p.playbackParams = p.playbackParams.setSpeed(rate.toFloat()) }
            }
        }
        playing = true
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                if (!scrubbing) players.firstOrNull()?.let { positionMs = runCatching { players.maxOf { it.currentPosition } }.getOrDefault(positionMs) }
                delay(250)
            }
        }
    }

    fun pause() {
        for (p in players) runCatching { if (p.isPlaying) p.pause() }
        playing = false
        ticker?.cancel()
    }

    /** Plays from a transcript line. */
    fun playFrom(lineAtMs: Int) {
        if (!isReady) return
        seek(PlayerLogic.seekMs(lineAtMs))
        play()
    }

    fun seek(ms: Int) {
        val clamped = ms.coerceIn(0, durationMs)
        positionMs = clamped
        touched = true
        for (p in players) runCatching { p.seekTo(clamped.toLong().coerceAtMost(p.duration.toLong()), MediaPlayer.SEEK_CLOSEST) }
    }

    fun cycleRate() {
        rate = PlayerLogic.nextRate(rate)
        if (playing) for (p in players) runCatching { p.playbackParams = p.playbackParams.setSpeed(rate.toFloat()) }
    }

    fun deleteAudio(meetingId: String, model: AppModel) {
        model.engine.deleteAudio(meetingId)
        model.edited()
        stop()
        files = emptyList()
        state = State.NoAudio
    }

    val canDeleteAudio: Boolean
        get() = (state == State.Ready || state is State.Failed) && files.isNotEmpty()

    /** leaving the note */
    fun stop() {
        loading?.cancel()
        pause()
        players.forEach { runCatching { it.release() } }
        players = emptyList()
    }
}
