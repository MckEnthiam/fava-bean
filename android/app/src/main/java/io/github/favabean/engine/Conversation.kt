package io.github.favabean.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.favabean.FavaApp
import io.github.favabean.ai.Gemini
import io.github.favabean.data.Attachment
import io.github.favabean.data.Character
import io.github.favabean.data.Msg
import io.github.favabean.data.ReplyRef
import io.github.favabean.data.Routine
import io.github.favabean.data.Store
import io.github.favabean.data.elements
import io.github.favabean.data.splitLines
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** Délais (ms) avant chaque bulle suivante d'une rafale, comme si le perso tapait. */
fun burstDelays(lines: List<String>): List<Long> = lines.drop(1).map { minOf(1600L, 350L + 30L * it.length) }

/** Une conversation : historique, réponses, versions, non-lus. Toujours manipulée sur le thread principal. */
class Conversation(private val app: FavaApp, character: Character) {
    var character by mutableStateOf(character)
        private set
    val id get() = character.id
    val history = mutableStateListOf<Msg>().apply { addAll(Store.loadHistory(character.id)) }
    val state = Store.loadState(character.id)
    var typing by mutableStateOf(false)
        private set
    var unread by mutableIntStateOf(state.optInt("unread"))
        private set
    var pinned by mutableStateOf(state.optBoolean("pinned"))
        private set
    var draft by mutableStateOf(state.optString("draft"))
        private set
    /** Nombre de bulles déjà visibles des messages en train d'arriver (rafale). */
    val revealing = mutableStateMapOf<String, Int>()

    var busy = false
        private set
    var fetching = false
    var lastError = 0L
    var closed = false
    private var generation = 0
    private var replyJob: Job? = null
    private var draftJob: Job? = null
    private var lastRequest: Pair<String, String?> = "reply" to null

    // ------------------------------------------------------------ infos

    fun activity() = Routine.current(character.routine)
    val available get() = activity() == null

    fun statusText(): String {
        if (typing) return "écrit…"
        val cur = activity() ?: return ""
        return "${cur.first.name} · revient vers ${cur.second.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }

    fun lastTime(): Double = history.lastOrNull()?.time ?: 0.0
    fun pendingUser() = history.lastOrNull()?.let { it.isUser && !it.handled } ?: false
    fun index(mid: String) = history.indexOfFirst { it.id == mid }.takeIf { it >= 0 }
    fun get(mid: String) = index(mid)?.let { history[it] }

    private fun now() = System.currentTimeMillis() / 1000.0

    // ------------------------------------------------------------ persistance

    private fun save() = Store.saveHistory(id, history.toList())

    fun saveState() {
        state.put("unread", unread).put("pinned", pinned).put("draft", draft)
        Store.saveState(id, state)
    }

    fun updateCharacter(c: Character) {
        character = c
    }

    fun close() {
        closed = true
        cancel()
        saveState()
    }

    fun markRead() {
        if (unread != 0) {
            unread = 0
            saveState()
            app.notifier.cancel(id)
        }
    }

    fun markUnread() {
        unread = maxOf(1, unread)
        saveState()
    }

    fun togglePinned() {
        pinned = !pinned
        saveState()
    }

    fun updateDraft(text: String) {
        if (text == draft) return
        draft = text
        draftJob?.cancel()
        draftJob = app.scope.launch {
            delay(800)
            saveState()
        }
    }

    // ------------------------------------------------------------ envoi

    fun send(text: String, replyTo: ReplyRef? = null, attachments: List<Attachment> = emptyList()) {
        history += Msg(role = "user", text = text, replyTo = replyTo, attachments = attachments)
        save()
        scheduleReply()
    }

    /** Répond aux messages en attente après un petit temps de lecture, si le perso est dispo. */
    fun scheduleReply() {
        if (closed || !available || !pendingUser() || replyJob?.isActive == true) return
        replyJob = app.scope.launch {
            delay(Random.nextLong(1200, 3500))
            if (!busy && pendingUser() && available) request("reply")
        }
    }

    fun cancel() {
        generation++
        busy = false
        replyJob?.cancel()
        replyJob = null
        typing = false
    }

    /** kind : reply, regen, depart, return, ping. Renvoie false si impossible maintenant. */
    fun request(kind: String = "reply", note0: String? = null): Boolean {
        if (closed || busy) return false
        var note = note0
        var target: String? = null
        val context: List<Msg>
        if (kind == "regen") {
            val last = history.lastOrNull()
            if (last == null || last.isUser) return false
            target = last.id
            context = history.dropLast(1)
            note = last.note
        } else {
            if (kind == "reply" && !pendingUser()) return false
            context = history.toList()
        }
        lastRequest = kind to note

        // Le perso « lit » les messages auxquels il répond
        var changed = false
        history.forEachIndexed { i, m ->
            if (m.isUser && !m.read && context.any { it.id == m.id }) {
                history[i] = m.copy(read = true, readAt = now())
                changed = true
            }
        }
        if (changed) save()

        busy = true
        typing = true
        val gen = generation
        val c = character
        app.scope.launch {
            val result = runCatching { Gemini.reply(c, context, Store.userName, note) }
            onReply(gen, kind, target, note, result)
        }
        return true
    }

    fun retry() {
        request(lastRequest.first, lastRequest.second)
    }

    private fun onReply(gen: Int, kind: String, target: String?, note: String?, result: Result<Gemini.Reply>) {
        if (closed || gen != generation) return
        val reply = result.getOrElse { e ->
            busy = false
            typing = false
            lastError = System.currentTimeMillis()
            app.onError(this, e.message ?: e.toString())
            return
        }
        if (reply.reaction != null && kind == "reply") {
            history.indexOfLast { it.isUser }.takeIf { it >= 0 }?.let { i -> reactAs("model", i, lastLine(history[i]), reply.reaction) }
        }
        if (reply.text.isBlank()) {
            if (reply.reaction != null && history.lastOrNull()?.isUser == true) {
                history[history.size - 1] = history.last().copy(handled = true)
                save()
            }
            done(gen, 0)
            return
        }
        val lines = splitLines(reply.text)
        if (target != null) { // régénération : nouvelle version de la dernière réponse
            val i = index(target)
            if (i == null || i != history.size - 1) {
                done(gen, 0)
                return
            }
            val m = history[i]
            val alts = m.alts.ifEmpty { listOf(m.text) } + reply.text
            history[i] = m.copy(text = reply.text, alts = alts, sel = alts.size - 1, edited = false)
            save()
            reveal(target, lines)
        } else {
            val m = Msg(role = "model", text = reply.text, kind = kind, note = note)
            history += m
            save()
            if (!app.isViewing(id)) {
                unread += 1
                saveState()
            }
            reveal(m.id, lines)
            app.notifier.messageReceived(this, m)
        }
        done(gen, burstDelays(lines).sum())
    }

    /** Les bulles d'une rafale apparaissent une par une. */
    private fun reveal(mid: String, lines: List<String>) {
        if (lines.size <= 1) return
        revealing[mid] = 1
        app.scope.launch {
            for ((n, d) in burstDelays(lines).withIndex()) {
                delay(d)
                revealing[mid] = n + 2
            }
            revealing.remove(mid)
        }
    }

    private fun done(gen: Int, delayMs: Long) {
        app.scope.launch {
            if (delayMs > 0) delay(delayMs + 50)
            if (gen != generation) return@launch
            busy = false
            typing = false
            scheduleReply() // messages envoyés pendant qu'il écrivait
        }
    }

    // ------------------------------------------------------------ réactions

    private fun lastLine(m: Msg) = (elements(m).size - 1).coerceAtLeast(0)

    private fun reactAs(who: String, i: Int, line: Int, emoji: String?) {
        val m = history[i]
        val reactions = m.reactions.toMutableMap()
        val slot = (reactions[line.toString()] ?: emptyMap()).toMutableMap()
        if (emoji == null) slot.remove(who) else slot[who] = emoji
        if (slot.isEmpty()) reactions.remove(line.toString()) else reactions[line.toString()] = slot
        history[i] = m.copy(reactions = reactions)
        save()
    }

    /** Tapback de l'utilisateur ; la même réaction une 2e fois l'enlève. */
    fun react(mid: String, line: Int, emoji: String) {
        val i = index(mid) ?: return
        val mine = history[i].reactions[line.toString()]?.get("user")
        reactAs("user", i, line, if (mine == emoji) null else emoji)
    }

    // ------------------------------------------------------------ versions

    fun regenerate() {
        if (history.lastOrNull()?.isUser == false) {
            cancel()
            request("regen")
        }
    }

    fun swipeVersion(step: Int) {
        val m = history.lastOrNull() ?: return
        if (m.isUser) return
        val alts = m.alts.ifEmpty { listOf(m.text) }
        val new = m.sel + step
        if (new >= alts.size) {
            regenerate()
            return
        }
        if (new < 0) return
        cancel()
        history[history.size - 1] = m.copy(text = alts[new], alts = alts, sel = new)
        save()
    }

    // ------------------------------------------------------------ modifications

    fun edit(mid: String, text: String, resend: Boolean = false) {
        val i = index(mid) ?: return
        if (text.isBlank()) return
        var m = history[i]
        if (text != m.text) {
            m = m.copy(text = text, edited = true,
                alts = if (!m.isUser && m.alts.isNotEmpty()) m.alts.toMutableList().also { it[m.sel] = text } else m.alts)
        }
        if (resend) {
            cancel()
            if (m.isUser) m = m.copy(read = false, handled = false)
            history[i] = m
            while (history.size > i + 1) history.removeAt(history.size - 1)
            save()
            if (m.isUser) scheduleReply()
        } else {
            history[i] = m
            save()
        }
    }

    /** Supprime des messages. Renvoie l'historique d'avant (pour Annuler). */
    fun remove(ids: Collection<String>): List<Msg> {
        val snapshot = history.toList()
        if (ids.isEmpty()) return snapshot
        cancel()
        history.removeAll { it.id in ids }
        save()
        return snapshot
    }

    fun rewind(mid: String): Pair<List<Msg>, Int> {
        val i = index(mid) ?: return history.toList() to 0
        val ids = history.drop(i + 1).map { it.id }
        val snapshot = remove(ids)
        if (history.lastOrNull()?.isUser == true) { // revenu à un de ses propres messages : le perso y répond
            history[history.size - 1] = history.last().copy(read = false, handled = false)
            save()
            scheduleReply()
        }
        return snapshot to ids.size
    }

    fun restore(snapshot: List<Msg>) {
        cancel()
        history.clear()
        history.addAll(snapshot)
        save()
    }

    fun clear() {
        cancel()
        history.clear()
        unread = 0
        File(Store.attachDir, id).deleteRecursively()
        save()
        saveState()
    }

    // ------------------------------------------------------------ état du moteur

    fun stateList(key: String): MutableList<String> {
        val a = state.optJSONArray(key) ?: JSONArray()
        return (0 until a.length()).map { a.optString(it) }.toMutableList()
    }

    fun putStateList(key: String, list: List<String>) {
        state.put(key, JSONArray(list))
    }
}
