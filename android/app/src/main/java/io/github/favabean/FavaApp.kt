package io.github.favabean

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.favabean.data.Store
import io.github.favabean.engine.Conversation
import io.github.favabean.engine.Engine
import io.github.favabean.engine.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class FavaApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val convs = mutableStateMapOf<String, Conversation>()
    lateinit var engine: Engine
        private set
    lateinit var notifier: Notifier
        private set

    /** Conversation affichée à l'écran (null : liste, autre écran, ou appli en arrière-plan). */
    var viewing by mutableStateOf<String?>(null)
    var foreground by mutableStateOf(false)
    /** La demande de clé API n'est montrée qu'une fois par lancement. */
    var askedKey = false
    /** Dernière erreur d'API à montrer (snackbar) : perso + message. */
    var error by mutableStateOf<Pair<Conversation, String>?>(null)

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        notifier = Notifier(this).also { it.createChannels() }
        reloadCharacters()
        engine = Engine(this).also { it.start() }
    }

    fun reloadCharacters() {
        val chars = Store.loadCharacters().associateBy { it.id }
        convs.keys.filter { it !in chars }.forEach { convs.remove(it)?.close() }
        for ((id, c) in chars) {
            convs[id]?.updateCharacter(c) ?: run { convs[id] = Conversation(this, c) }
        }
    }

    fun isViewing(id: String) = foreground && viewing == id

    fun onError(conv: Conversation, message: String) {
        error = conv to message
    }
}
