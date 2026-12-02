package io.github.favabean

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.favabean.data.Store
import io.github.favabean.engine.Notifier
import io.github.favabean.ui.CharacterEditor
import io.github.favabean.ui.ChatListScreen
import io.github.favabean.ui.ChatScreen
import io.github.favabean.ui.FavaTheme
import io.github.favabean.ui.ProfileScreen

/** Écrans de l'appli. */
sealed class Screen {
    data object List : Screen()
    data class Chat(val id: String) : Screen()
    data object Profile : Screen()
    data class Editor(val id: String?) : Screen()
}

class MainActivity : ComponentActivity() {
    private val app get() = application as FavaApp
    private val stack = mutableStateListOf<Screen>(Screen.List)
    private var goingBack = false

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        handle(intent)
        setContent { FavaTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        app.foreground = true
        (stack.last() as? Screen.Chat)?.let { app.convs[it.id]?.markRead() }
    }

    override fun onPause() {
        super.onPause()
        app.foreground = false
    }

    /** Clic sur une notification : ouvre la conversation. */
    private fun handle(intent: Intent?) {
        val id = intent?.getStringExtra(Notifier.EXTRA_CHAT) ?: return
        intent.removeExtra(Notifier.EXTRA_CHAT)
        if (app.convs.containsKey(id)) {
            goingBack = false
            stack.clear()
            stack += Screen.List
            stack += Screen.Chat(id)
        }
    }

    private fun push(s: Screen) {
        goingBack = false
        stack += s
    }

    private fun pop() {
        goingBack = true
        if (stack.size > 1) stack.removeAt(stack.size - 1)
    }

    @Composable
    private fun Root() {
        val screen = stack.last()
        LaunchedEffect(screen) { app.viewing = (screen as? Screen.Chat)?.id }
        BackHandler(enabled = stack.size > 1) { pop() }
        var askKey by remember { mutableStateOf(Store.apiKey.isBlank() && !app.askedKey) }
        LaunchedEffect(Unit) { app.askedKey = true }

        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    if (goingBack) slideInHorizontally { -it / 3 } togetherWith slideOutHorizontally { it }
                    else slideInHorizontally { it } togetherWith slideOutHorizontally { -it / 3 }
                },
                label = "nav",
            ) { s ->
                when (s) {
                    Screen.List -> ChatListScreen(app,
                        onOpen = { push(Screen.Chat(it)) },
                        onProfile = { push(Screen.Profile) },
                        onNew = { push(Screen.Editor(null)) },
                        onEdit = { push(Screen.Editor(it)) })
                    is Screen.Chat -> ChatScreen(app, s.id, onBack = { pop() }, onEdit = { push(Screen.Editor(s.id)) })
                    Screen.Profile -> ProfileScreen(onBack = { pop() })
                    is Screen.Editor -> CharacterEditor(app, s.id, onBack = { pop() }, onSaved = { id ->
                        pop()
                        if (s.id == null) push(Screen.Chat(id))
                    }, onDeleted = {
                        stack.clear()
                        stack += Screen.List
                    })
                }
            }
        }

        if (askKey) {
            AlertDialog(
                onDismissRequest = { askKey = false },
                title = { Text("Clé API Gemini") },
                text = { Text("Les personnages ont besoin d'une clé Gemini (gratuite) pour répondre.") },
                confirmButton = { TextButton(onClick = { askKey = false; push(Screen.Profile) }) { Text("Ajouter") } },
                dismissButton = { TextButton(onClick = { askKey = false }) { Text("Plus tard") } },
            )
        }
    }
}
