package io.github.favabean.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ChatBubble
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.favabean.FavaApp
import io.github.favabean.data.Store
import io.github.favabean.data.previewText
import io.github.favabean.engine.Conversation
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

fun fold(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

fun shortTime(ts: Double): String {
    if (ts <= 0) return ""
    val t = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(ZoneId.systemDefault())
    val days = ChronoUnit.DAYS.between(t.toLocalDate(), LocalDate.now())
    return when {
        days < 1 -> t.format(DateTimeFormatter.ofPattern("HH:mm"))
        days < 2 -> "hier"
        days < 7 -> listOf("lun", "mar", "mer", "jeu", "ven", "sam", "dim")[t.dayOfWeek.value - 1]
        else -> t.format(DateTimeFormatter.ofPattern("dd/MM"))
    }
}

@Composable
fun ChatListScreen(app: FavaApp, onOpen: (String) -> Unit, onProfile: () -> Unit, onNew: () -> Unit, onEdit: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val q = fold(query.trim())
    val convs = app.convs.values
        .sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.lastTime() }
            .thenBy { it.character.name.lowercase() })
    // Recherche : nom du perso, ou texte d'un message (le plus récent trouvé est montré)
    val results = convs.mapNotNull { c ->
        when {
            q.isEmpty() || q in fold(c.character.name) -> c to null
            else -> c.history.lastOrNull { q in fold(it.text) }?.let { m -> c to m.text }
        }
    }
    val colors = LocalChatColors.current

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onProfile) { Avatar(Store.userPfp, Store.userName.ifBlank { "Moi" }, 30.dp) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onNew) {
                Icon(Icons.Outlined.EditNote, "Nouveau personnage", tint = colors.blueText, modifier = Modifier.size(28.dp))
            }
        }
        Text("Messages", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
        SearchField(query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(results, key = { it.first.id }) { (conv, match) ->
                ConversationRow(app, conv, match, onOpen = { onOpen(conv.id) }, onEdit = { onEdit(conv.id) })
                HorizontalDivider(Modifier.padding(start = 82.dp), thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            if (results.isEmpty()) item {
                Text(if (q.isEmpty()) "Aucun personnage" else "Aucun résultat", color = colors.soft,
                    modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    Row(modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(10.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Search, null, tint = colors.soft, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(horizontal = 6.dp)) {
            if (value.isEmpty()) Text("Rechercher", color = colors.soft, fontSize = 17.sp)
            BasicTextField(value, onChange, singleLine = true, modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontSize = 17.sp, color = MaterialTheme.colorScheme.onBackground),
                cursorBrush = SolidColor(colors.blueText))
        }
        if (value.isNotEmpty()) IconButton(onClick = { onChange("") }, Modifier.size(28.dp)) {
            Icon(Icons.Default.Close, "Effacer", tint = colors.soft, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(app: FavaApp, conv: Conversation, match: String?, onOpen: () -> Unit, onEdit: () -> Unit) {
    val colors = LocalChatColors.current
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    // Glisser vers la droite : lu / non lu ; vers la gauche : épingler
    val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> if (conv.unread > 0) conv.markRead() else conv.markUnread()
            SwipeToDismissBoxValue.EndToStart -> conv.togglePinned()
            else -> {}
        }
        false // la ligne revient toujours en place
    })
    SwipeToDismissBox(
        state = swipe,
        backgroundContent = {
            val dir = swipe.dismissDirection
            val bg by animateColorAsState(when (dir) {
                SwipeToDismissBoxValue.StartToEnd -> Color(0xFF0B6BDE)
                SwipeToDismissBoxValue.EndToStart -> Color(0xFFE08600)
                else -> Color.Transparent
            }, label = "swipe")
            Box(Modifier.fillMaxSize().background(bg).padding(horizontal = 24.dp),
                contentAlignment = if (dir == SwipeToDismissBoxValue.EndToStart) Alignment.CenterEnd else Alignment.CenterStart) {
                when (dir) {
                    SwipeToDismissBoxValue.StartToEnd -> Icon(
                        if (conv.unread > 0) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread,
                        if (conv.unread > 0) "Lu" else "Non lu", tint = Color.White)
                    SwipeToDismissBoxValue.EndToStart -> Icon(Icons.Default.PushPin,
                        if (conv.pinned) "Désépingler" else "Épingler", tint = Color.White)
                    else -> {}
                }
            }
        },
    ) {
        Box {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                    .combinedClickable(onClick = onOpen, onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    })
                    .padding(start = 6.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(14.dp), contentAlignment = Alignment.Center) {
                    if (conv.unread > 0) Box(Modifier.size(10.dp).clip(CircleShape).background(colors.blue))
                }
                Avatar(conv.character.pfp, conv.character.name, 52.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(conv.character.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (conv.pinned) Icon(Icons.Default.PushPin, "Épinglée", tint = colors.soft,
                            modifier = Modifier.padding(start = 4.dp).size(14.dp))
                        Spacer(Modifier.weight(1f))
                        Text(shortTime(conv.lastTime()), color = colors.soft, fontSize = 15.sp)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.soft, modifier = Modifier.size(18.dp))
                    }
                    val preview = when {
                        conv.typing -> buildAnnotatedString { withStyle(SpanStyle(color = colors.blueText)) { append("écrit…") } }
                        match != null -> buildAnnotatedString { append(match.replace(Regex("\\s+"), " ")) }
                        conv.draft.isNotBlank() -> buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.draft, fontWeight = FontWeight.SemiBold)) { append("Brouillon  ") }
                            append(conv.draft.replace(Regex("\\s+"), " "))
                        }
                        else -> buildAnnotatedString { append(conv.history.lastOrNull()?.let { previewText(it) } ?: "") }
                    }
                    Text(preview, color = colors.soft, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        lineHeight = 19.sp, modifier = Modifier.height(38.dp))
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(if (conv.pinned) "Désépingler" else "Épingler") },
                    leadingIcon = { Icon(Icons.Default.PushPin, null) },
                    onClick = { conv.togglePinned(); menu = false })
                DropdownMenuItem(text = { Text(if (conv.unread > 0) "Marquer comme lu" else "Marquer comme non lu") },
                    leadingIcon = { Icon(if (conv.unread > 0) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread, null) },
                    onClick = { if (conv.unread > 0) conv.markRead() else conv.markUnread(); menu = false })
                DropdownMenuItem(text = { Text("Modifier le personnage") },
                    leadingIcon = { Icon(Icons.Outlined.ChatBubble, null) },
                    onClick = { menu = false; onEdit() })
            }
        }
    }
}
