package net.euraika.notetaker.android.ui.ask

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.kit.ask.AskAnswer
import net.euraika.notetaker.kit.ask.AskPassage
import net.euraika.notetaker.kit.ask.LocalAsk
import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import net.euraika.notetaker.kit.sync.AskScope
import net.euraika.notetaker.kit.sync.ConnectionStatus
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Questions asked and their answers (the iPhone's AskSession). The computer answers when it's connected; otherwise
 * (or when it went away mid-question) this phone answers with the passages its own search finds, each cited, so the
 * sources still open the meeting at the moment. Saved beside the meetings until New chat (or Unpair) clears them.
 */
class AskSession(private val model: AppModel) {
    @Serializable
    data class Turn(
        val id: String = UUID.randomUUID().toString(),
        val question: String,
        val scope: AskScope? = null,
        /** "All meetings", a folder's name, "This meeting" */
        val scopeName: String,
        val state: State = State.Answering,
        val answer: AskAnswer? = null,
    ) {
        @Serializable
        enum class State { Answering, Answered, Failed }
    }

    private val file: File get() = File(model.context.filesDir, "Euraika-Notetaker/ask.json")
    private val serializer = MapSerializer(String.serializer(), ListSerializer(Turn.serializer()))

    /** each conversation's turns: Home's, and one per meeting asked about from its note */
    var conversations by mutableStateOf(load())
        private set

    private fun load(): Map<String, List<Turn>> = try {
        val saved = EuraikaNotetakerJson.decodeFromString(serializer, file.readText())
        // a question still being answered when Euraika-Notetaker stopped can be asked again
        saved.mapValues { (_, turns) -> turns.map { if (it.state == Turn.State.Answering) it.copy(state = Turn.State.Failed) else it } }
    } catch (_: Exception) {
        emptyMap()
    }

    private fun set(value: Map<String, List<Turn>>) {
        conversations = value
        try {
            if (value.isEmpty()) file.delete() else {
                file.parentFile?.mkdirs()
                file.writeText(EuraikaNotetakerJson.encodeToString(serializer, value))
            }
        } catch (e: Exception) {
            Log.w("Euraika-Notetaker", "couldn't keep Ask's turns", e)
        }
    }

    fun turns(key: String): List<Turn> = conversations[key] ?: emptyList()

    val busy: Boolean get() = conversations.values.any { t -> t.any { it.state == Turn.State.Answering } }

    /** New chat: this conversation starts over. */
    fun newChat(key: String) = set(conversations - key)

    /** Unpaired: the computer's answers and excerpts don't stay on screen, or on this phone. */
    fun clear() = set(emptyMap())

    fun ask(question: String, scope: AskScope?, scopeName: String, key: String) {
        val turn = Turn(question = question, scope = scope, scopeName = scopeName)
        set(conversations + (key to (turns(key) + turn)))
        run(turn.id, key)
    }

    fun retry(id: String, key: String) {
        update(key, id) { it.copy(state = Turn.State.Answering, answer = null) }
        run(id, key)
    }

    private fun update(key: String, id: String, change: (Turn) -> Turn) {
        val list = conversations[key] ?: return
        set(conversations + (key to list.map { if (it.id == id) change(it) else it }))
    }

    private fun run(id: String, key: String) {
        val turn = turns(key).firstOrNull { it.id == id } ?: return
        model.scope.launch {
            val answer = try {
                answer(turn)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                Log.w("Euraika-Notetaker", "Ask didn't answer", e)
                null
            }
            update(key, id) { if (answer != null) it.copy(state = Turn.State.Answered, answer = answer) else it.copy(state = Turn.State.Failed) }
        }
    }

    private suspend fun answer(turn: Turn): AskAnswer {
        val store = model.store
        // a recording made here that the computer doesn't have yet: only this phone can answer about it
        val notSent = store.localRecordings().filter { it.uploadedAt == null }.map { it.id }.toSet()
        val phoneOnly = turn.scope?.meetingIds?.let { it.isNotEmpty() && it.all(notSent::contains) } ?: false
        val engine = model.engine
        if (engine.status.value is ConnectionStatus.Connected && !phoneOnly) {
            try {
                return AskAnswer.fromRemote(engine.ask(turn.question, turn.scope))
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // the computer went away mid-question: this phone answers with what it finds
                Log.i("Euraika-Notetaker", "the computer didn't answer, searching here", e)
            }
        }
        val passages = model.library.read { LocalAsk.passages(turn.question, turn.scope, it) }
        return local(passages)
    }

    /** What the phone's own search found, as an answer whose bullets cite the passages they come from. */
    private fun local(passages: List<AskPassage>): AskAnswer {
        val ctx = model.context
        val shown = passages.take(MAX_LOCAL)
        if (shown.isEmpty()) return AskAnswer(ctx.getString(R.string.ask_local_none), emptyList(), AskAnswer.By.Phone)
        val raw = buildString {
            append(ctx.getString(R.string.ask_local_intro))
            shown.forEachIndexed { i, p -> append("\n- ").append(excerpt(p.text)).append(" [").append(i + 1).append("]") }
        }
        return LocalAsk.answer(raw, shown, AskAnswer.By.Phone)
    }

    /** The first lines of a passage as one short line: no headings, bullets or bold. */
    private fun excerpt(text: String): String {
        val plain = text.split("\n").map { it.trim().replace(Regex("^(#+|[-*]|\\d+\\.)\\s+"), "") }
            .filter { it.isNotEmpty() }.joinToString(" ").replace("**", "").replace(Regex("\\[(\\d+)]"), "($1)")
        if (plain.length <= EXCERPT) return plain
        val cut = plain.take(EXCERPT)
        return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > EXCERPT / 2 } ?: cut.length).trimEnd() + "…"
    }

    private companion object {
        const val MAX_LOCAL = 4
        const val EXCERPT = 180
    }
}
