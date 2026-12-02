package io.github.favabean.engine

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.favabean.FavaApp
import io.github.favabean.ai.News
import io.github.favabean.data.Routine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Moteur de « vraie vie » : routines, départs (« je vais à… »), retours (« re »),
 * réponses aux messages en attente et relances variées après un silence.
 * Toutes les 30 s quand l'appli tourne, et toutes les ~15 min en arrière-plan (WorkManager).
 */
class Engine(private val app: FavaApp) {
    private var first = true

    companion object {
        const val TICK_MS = 30_000L
        const val RECENT_CHAT = 2 * 3600 // « je vais à… » seulement si on parlait il y a moins de 2 h
        const val ERROR_PAUSE = 5 * 60 * 1000L

        private fun note(text: String) = "[Situation (ce n'est pas un message de l'autre) : $text]"

        // Types de relance : clé, poids, consigne (« news » : vraie actu, gérée à part)
        val PING_STYLES = listOf(
            Triple("teaser", 3, "Écris comme si tu avais un truc à raconter, sans tout dire d'un coup, pour que l'autre " +
                "demande la suite (dans l'esprit de « tu devineras jamais ce qui m'est arrivé » ou « faut " +
                "que jte raconte un truc », mais avec tes mots). L'histoire doit coller à ta vie et à ta routine."),
            Triple("anecdote", 3, "Raconte une petite anecdote qui vient de t'arriver, cohérente avec qui tu es, ta routine " +
                "et l'heure qu'il est. Concret, vivant, comme à un pote."),
            Triple("news", 3, ""),
            Triple("question", 2, "Pose une question qui t'intéresse vraiment : sur l'autre, sur un truc dont vous avez parlé " +
                "avant, ou sur une de tes passions."),
            Triple("share", 2, "Partage une pensée, une envie ou un truc que tu viens de voir, d'écouter ou de manger."),
            Triple("silence", 1, "Réagis au silence de l'autre, à ta façon (taquin, inquiet, vexé…), sans être robotique."),
        )
    }

    fun start() {
        app.scope.launch {
            delay(3000)
            while (true) {
                tick()
                delay(TICK_MS)
            }
        }
        val work = PeriodicWorkRequestBuilder<BackgroundWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork("fava-tick", ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun tick() {
        val now = System.currentTimeMillis() / 1000.0
        var budget = 1 // au plus une relance par tick
        for (conv in app.convs.values.toList()) {
            runCatching {
                if (check(conv, now, budget > 0)) budget--
            }
        }
        first = false
    }

    /** Renvoie true si une relance est partie. */
    private fun check(conv: Conversation, now: Double, canPing: Boolean): Boolean {
        if (conv.closed) return false
        val st = conv.state
        val cur = conv.activity()
        val status = cur?.first?.name ?: ""
        var prev = if (st.has("status")) st.optString("status") else null
        if (prev == null) { // première observation : on note le statut sans rien dire
            st.put("status", status)
            conv.saveState()
            prev = status
        }
        if (conv.busy || conv.fetching) return false

        if (status != prev) {
            if (transition(conv, now, prev, status, cur)) {
                st.put("status", status)
                conv.saveState()
            }
            return false
        }
        if (status.isNotEmpty() || System.currentTimeMillis() - conv.lastError < ERROR_PAUSE) return false
        if (conv.pendingUser()) conv.scheduleReply()
        else if (canPing && pingDue(conv, now)) {
            ping(conv, now)
            return true
        }
        return false
    }

    private fun pickStyle(conv: Conversation): String {
        val recent = conv.stateList("ping_styles").takeLast(2)
        val choices = PING_STYLES.filter { it.first !in recent && (it.first != "news" || conv.character.interests.isNotEmpty()) }
        var r = Random.nextInt(choices.sumOf { it.second })
        for (c in choices) {
            r -= c.second
            if (r < 0) return c.first
        }
        return choices.last().first
    }

    private fun ping(conv: Conversation, now: Double) {
        val style = pickStyle(conv)
        val gap = Routine.gapLabel(now - conv.lastTime())
        val intro = "personne n'a écrit depuis $gap, tu envoies un message de toi-même. " +
            if (style == "silence") "" else "Ne parle pas du silence et ne demande pas si l'autre est là. "
        val end = " 1 à 3 messages courts, dans ton style."
        val consignes = PING_STYLES.associate { it.first to it.third }

        fun send(n: String, used: String) {
            if (conv.request("ping", note(n))) {
                conv.putStateList("ping_styles", (conv.stateList("ping_styles") + used).takeLast(10))
                conv.saveState()
            }
        }

        if (style != "news") {
            send(intro + consignes[style] + end, style)
            return
        }
        conv.fetching = true
        val seen = conv.stateList("news_seen")
        app.scope.launch {
            val item = News.pickHeadline(conv.character.interests, seen)
            conv.fetching = false
            if (conv.closed || conv.busy) return@launch
            if (item == null) {
                send(intro + consignes["anecdote"] + end, "anecdote")
                return@launch
            }
            conv.putStateList("news_seen", (seen + item.title).takeLast(50))
            send(intro + "Tu viens de tomber sur cette vraie actualité (${item.topic}) : « ${item.title} »" +
                (if (item.source.isNotEmpty()) " (${item.source})" else "") +
                ". Partage-la spontanément comme un ami qui envoie une news : ta réaction, ton avis. " +
                "N'invente pas de détails que le titre ne donne pas, pas de lien." + end, "news")
        }
    }

    private fun transition(conv: Conversation, now: Double, prev: String, status: String,
                           cur: Pair<io.github.favabean.data.Activity, java.time.LocalDateTime>?): Boolean {
        val st = conv.state
        if (status.isNotEmpty() && prev.isEmpty()) { // départ
            val recent = conv.history.isNotEmpty() && now - conv.lastTime() < RECENT_CHAT
            if (first || !recent) {
                st.put("announced", false)
                return true
            }
            val until = cur?.second?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: ""
            val ok = conv.request("depart", note(
                "tu dois partir maintenant : « $status », jusqu'à $until environ. Préviens en " +
                    "1 ou 2 messages courts, dans ton style, comme on le fait en vrai (par exemple « je vais à… », " +
                    "« bon jdois y aller »). Ne pose pas de question."))
            st.put("announced", ok)
            return ok
        }
        if (status.isEmpty()) { // retour
            if (st.optBoolean("announced") || conv.pendingUser()) {
                val pending = conv.pendingUser()
                val ok = conv.request("return", note(
                    "tu reviens de « $prev ». Commence par signaler ton retour dans ton style " +
                        "(par exemple « re », « je suis rentré », « me revoilà »)" +
                        if (pending) ", puis réponds aux messages reçus pendant ton absence." else "."))
                if (!ok) return false
            }
            st.put("announced", false)
            return true
        }
        return true // d'une activité à une autre : rien à dire
    }

    private fun pingDue(conv: Conversation, now: Double): Boolean {
        val hours = conv.character.relanceHours
        if (hours <= 0 || conv.history.isEmpty()) return false
        val last = conv.history.last()
        if (!last.isUser && last.kind in listOf("ping", "depart")) return false // pas deux relances d'affilée
        val jitter = 0.85 + Random(last.id.hashCode()).nextDouble() * 0.55 // pas toujours pile à l'heure
        return now - last.time > hours * 3600 * jitter
    }
}

/** Réveil périodique en arrière-plan : fait tourner le moteur et attend les réponses en cours. */
class BackgroundWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as FavaApp
        withContext(Dispatchers.Main) { app.engine.tick() }
        // Laisse le temps aux réponses (et aux réponses programmées) d'arriver
        repeat(36) {
            delay(5000)
            val busy = withContext(Dispatchers.Main) { app.convs.values.any { it.busy || it.fetching || it.pendingUser() && it.available } }
            if (!busy) return Result.success()
        }
        return Result.success()
    }
}
