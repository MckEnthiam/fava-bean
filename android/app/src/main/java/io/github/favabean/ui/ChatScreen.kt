package io.github.favabean.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import io.github.favabean.FavaApp
import io.github.favabean.ai.Gemini
import io.github.favabean.data.Attachment
import io.github.favabean.data.Element
import io.github.favabean.data.Msg
import io.github.favabean.data.ReplyRef
import io.github.favabean.data.Routine
import io.github.favabean.data.Store
import io.github.favabean.data.elementText
import io.github.favabean.data.elements
import io.github.favabean.engine.Conversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

private const val CLUSTER_SECONDS = 90 // même côté et plus rapprochés : même groupe de bulles
private const val SEPARATOR_SECONDS = 15 * 60 // au-delà, l'heure s'affiche entre les messages

private fun dayTime(ts: Double): String {
    val t = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(ZoneId.systemDefault())
    val days = ChronoUnit.DAYS.between(t.toLocalDate(), LocalDate.now())
    val day = when {
        days == 0L -> "Aujourd'hui"
        days == 1L -> "Hier"
        days < 7 -> Routine.DAY_NAMES[t.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() }
        else -> "${t.dayOfMonth} ${Routine.MONTHS[t.monthValue - 1]}" + if (t.year != LocalDate.now().year) " ${t.year}" else ""
    }
    return "$day ${t.format(DateTimeFormatter.ofPattern("HH:mm"))}"
}

private fun hhmm(ts: Double) = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("HH:mm"))

/** Ce que la liste affiche, du plus ancien au plus récent. */
private sealed class Row {
    abstract val key: String

    data class Separator(val text: String, override val key: String) : Row()
    data class Bubble(val msg: Msg, val line: Int, val element: Element, val tail: Boolean, val gapTop: Boolean,
                      val showQuote: Boolean, override val key: String) : Row()
    data class Footer(val text: String, val isUser: Boolean, val edited: Boolean, override val key: String) : Row()
}

private fun buildRows(history: List<Msg>, revealing: Map<String, Int>): List<Row> {
    val out = mutableListOf<Row>()
    val lastUser = history.lastOrNull { it.isUser }?.id
    history.forEachIndexed { i, m ->
        val prev = history.getOrNull(i - 1)
        val next = history.getOrNull(i + 1)
        if (prev == null || m.time - prev.time > SEPARATOR_SECONDS) out += Row.Separator(dayTime(m.time), "sep-${m.id}")
        val newCluster = prev == null || prev.role != m.role || m.time - prev.time > CLUSTER_SECONDS
        val endsCluster = next == null || next.role != m.role || next.time - m.time > CLUSTER_SECONDS
        val els = elements(m)
        val shown = revealing[m.id]?.coerceAtMost(els.size) ?: els.size
        for (n in 0 until shown) {
            out += Row.Bubble(m, n, els[n], tail = endsCluster && n == els.size - 1 && els[n] is Element.Text,
                gapTop = n == 0 && newCluster, showQuote = n == 0 && m.replyTo != null, key = "${m.id}-$n")
        }
        val receipt = if (m.isUser && m.id == lastUser) {
            m.readAt?.let { "Lu à ${hhmm(it)}" } ?: if (m.read) "Lu" else "Distribué"
        } else ""
        if (receipt.isNotEmpty() || m.edited) out += Row.Footer(receipt, m.isUser, m.edited, "foot-${m.id}")
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: FavaApp, id: String, onBack: () -> Unit, onEdit: () -> Unit) {
    val conv = app.convs[id] ?: run { LaunchedEffect(Unit) { onBack() }; return }
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    var text by remember { mutableStateOf(conv.draft) }
    var replyTo by remember { mutableStateOf<ReplyRef?>(null) }
    val pending = remember { mutableStateListOf<Attachment>() }
    var actionFor by remember { mutableStateOf<Pair<Msg, Int>?>(null) }
    var editing by remember { mutableStateOf<Msg?>(null) }
    var flash by remember { mutableStateOf<String?>(null) }
    var showRoutine by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var attachMenu by remember { mutableStateOf(false) }

    val rows = buildRows(conv.history, conv.revealing).asReversed() // liste inversée : le plus récent en bas

    // Lu dès qu'on regarde ; nouveau message -> on descend si on était en bas
    LaunchedEffect(conv.history.size, app.foreground) { if (app.foreground) conv.markRead() }
    LaunchedEffect(rows.firstOrNull()?.key, conv.typing) {
        if (listState.firstVisibleItemIndex <= 2) listState.animateScrollToItem(0)
    }
    // Erreurs d'API
    val error = app.error
    LaunchedEffect(error) {
        if (error != null && error.first === conv) {
            app.error = null
            val r = snackbar.showSnackbar("Erreur : ${error.second}", "Réessayer", withDismissAction = true,
                duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) conv.retry()
        }
    }

    fun undo(label: String, snapshot: List<Msg>) {
        scope.launch {
            if (snackbar.showSnackbar(label, "Annuler", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                conv.restore(snapshot)
            }
        }
    }

    fun jumpTo(ref: ReplyRef) {
        val key = "${ref.id}-${ref.line}"
        val i = rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: rows.indexOfFirst { it.key == "${ref.id}-0" }
        if (i < 0) {
            scope.launch { snackbar.showSnackbar("Message supprimé", duration = SnackbarDuration.Short) }
            return
        }
        scope.launch {
            listState.animateScrollToItem(i, -200)
            flash = rows[i].key
            delay(1200)
            flash = null
        }
    }

    fun addAttachments(uris: List<Uri>) {
        scope.launch {
            for (u in uris) {
                runCatching { withContext(Dispatchers.IO) { Store.importAttachment(context, conv.id, u) } }
                    .onSuccess { pending += it }
                    .onFailure { Toast.makeText(context, "Fichier illisible", Toast.LENGTH_SHORT).show() }
            }
        }
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { addAttachments(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addAttachments(it) }

    fun send() {
        val t = text.trim()
        if (t.isEmpty() && pending.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        conv.send(t, replyTo, pending.toList())
        text = ""
        conv.updateDraft("")
        pending.clear()
        replyTo = null
        scope.launch { listState.animateScrollToItem(0) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ChatHeader(app, conv, onBack, onTitle = { showRoutine = true }, onMenu = { menu = true })
            Box(Modifier.fillMaxWidth().statusBarsPadding().padding(end = 8.dp), contentAlignment = Alignment.TopEnd) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Routine") }, leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                        onClick = { menu = false; showRoutine = true })
                    DropdownMenuItem(text = { Text("Modifier le personnage") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                        onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Effacer la conversation", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; confirmClear = true })
                }
            }
        },
        bottomBar = {
            InputBar(
                text = text, onText = { text = it; conv.updateDraft(it) },
                replyTo = replyTo, characterName = conv.character.name, onCancelReply = { replyTo = null },
                pending = pending, onRemovePending = { a -> pending.remove(a); Store.attachmentFile(a).delete() },
                onAttach = { attachMenu = true }, onSend = { send() },
                attachMenu = attachMenu, onDismissAttach = { attachMenu = false },
                onPhotos = {
                    attachMenu = false
                    pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onFiles = { attachMenu = false; pickFiles.launch(arrayOf("*/*")) },
            )
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (conv.typing) item(key = "typing") { TypingBubble() }
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is Row.Separator -> Text(row.text, color = colors.soft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp))
                    is Row.Footer -> Column(Modifier.fillMaxWidth(), horizontalAlignment = if (row.isUser) Alignment.End else Alignment.Start) {
                        if (row.edited) Text("Modifié", color = colors.blueText, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
                        if (row.text.isNotEmpty()) Text(row.text, color = colors.soft, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
                    }
                    is Row.Bubble -> BubbleRow(
                        row = row,
                        dimmed = replyTo != null && (replyTo!!.id != row.msg.id || replyTo!!.line != row.line),
                        flashing = flash == row.key,
                        onReply = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            replyTo = ReplyRef(row.msg.id, row.line, elementText(row.element), row.msg.role)
                        },
                        onLongPress = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            actionFor = row.msg to row.line
                        },
                        onOpen = { a -> openFile(context, a) },
                        onQuote = { jumpTo(it) },
                    )
                }
            }
            if (conv.history.isEmpty()) item(key = "intro") {
                Column(Modifier.fillMaxWidth().padding(top = 48.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(conv.character.pfp, conv.character.name, 88.dp)
                    Text(conv.character.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                    if (conv.character.description.isNotBlank()) Text(conv.character.description, color = colors.soft,
                        fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp))
                }
            }
        }
    }

    actionFor?.let { (msg, line) ->
        MessageActions(
            conv, msg, line,
            onDismiss = { actionFor = null },
            onReply = { replyTo = ReplyRef(msg.id, line, elementText(elements(msg)[line]), msg.role) },
            onEdit = { editing = msg },
            onOpen = { openFile(context, it) },
            onUndo = ::undo,
        )
    }
    editing?.let { msg ->
        EditDialog(msg, onDismiss = { editing = null }, onSave = { t, resend -> conv.edit(msg.id, t, resend); editing = null })
    }
    if (showRoutine) RoutineSheet(conv, onDismiss = { showRoutine = false }, onEdit = { showRoutine = false; onEdit() })
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Effacer la conversation ?") },
        confirmButton = { TextButton(onClick = { conv.clear(); confirmClear = false }) { Text("Effacer", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
    )
}

private fun openFile(context: Context, a: Attachment) {
    val f = Store.attachmentFile(a)
    if (!f.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.onFailure { Toast.makeText(context, "Aucune appli pour ouvrir ce fichier", Toast.LENGTH_SHORT).show() }
}

// ====================================================================== en-tête

@Composable
private fun ChatHeader(app: FavaApp, conv: Conversation, onBack: () -> Unit, onTitle: () -> Unit, onMenu: () -> Unit) {
    val colors = LocalChatColors.current
    val othersUnread = app.convs.values.filter { it.id != conv.id }.sumOf { it.unread }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).statusBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(64.dp)) {
            Row(Modifier.align(Alignment.CenterStart).clip(RoundedCornerShape(12.dp)).clickable(onClick = onBack)
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBackIos, "Retour", tint = colors.blueText, modifier = Modifier.size(20.dp))
                if (othersUnread > 0) Box(Modifier.clip(CircleShape).background(colors.blue).padding(horizontal = 7.dp, vertical = 1.dp)) {
                    Text("$othersUnread", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Column(Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).clickable(onClick = onTitle)
                .padding(horizontal = 12.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(conv.character.pfp, conv.character.name, 36.dp)
                Text(conv.character.name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                val status = conv.statusText()
                if (status.isNotEmpty()) Text(status, fontSize = 11.sp, color = if (conv.typing) colors.blueText else colors.soft,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
            }
            IconButton(onClick = onMenu, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) {
                Icon(Icons.Outlined.Info, "Options", tint = colors.blueText)
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
}

// ====================================================================== bulles

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BubbleRow(row: Row.Bubble, dimmed: Boolean, flashing: Boolean, onReply: () -> Unit, onLongPress: () -> Unit,
                      onOpen: (Attachment) -> Unit, onQuote: (ReplyRef) -> Unit) {
    val colors = LocalChatColors.current
    val msg = row.msg
    val isMe = msg.isUser
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Glisser la bulle vers la droite : répondre (comme iMessage / WhatsApp)
    val drag = remember { Animatable(0f) }
    val threshold = with(density) { 64.dp.toPx() }
    val maxDrag = with(density) { 96.dp.toPx() }
    var armed by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxWidth().padding(top = if (row.gapTop) 10.dp else 2.dp)
            .alpha(if (dimmed) 0.35f else 1f)
            .pointerInput(row.key) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (drag.value >= threshold) onReply()
                        armed = false
                        scope.launch { drag.animateTo(0f, tween(180)) }
                    },
                    onDragCancel = { armed = false; scope.launch { drag.animateTo(0f) } },
                    onHorizontalDrag = { change, dx ->
                        val v = (drag.value + dx * if (drag.value > threshold) 0.4f else 1f).coerceIn(0f, maxDrag)
                        if (v > 0f || dx > 0) change.consume()
                        scope.launch { drag.snapTo(v) }
                        if (!armed && v >= threshold) {
                            armed = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else if (armed && v < threshold) armed = false
                    },
                )
            },
    ) {
        // Icône « répondre » qui apparaît sous le doigt
        Icon(Icons.AutoMirrored.Filled.Reply, null, tint = colors.soft,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(22.dp)
                .graphicsLayer { alpha = (drag.value / threshold).coerceIn(0f, 1f); scaleX = if (armed) 1.2f else 1f; scaleY = scaleX })
        Column(
            Modifier.fillMaxWidth().offset { IntOffset(drag.value.roundToInt(), 0) },
            horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
        ) {
            if (row.showQuote) msg.replyTo?.let { ref ->
                val own = ref.role == "user"
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(ref.text, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                        color = if (own) Color.White else colors.onGrey,
                        modifier = Modifier.widthIn(max = 240.dp).alpha(0.7f).clip(RoundedCornerShape(16.dp))
                            .background(if (own) colors.blue else colors.grey).clickable { onQuote(ref) }
                            .padding(horizontal = 11.dp, vertical = 6.dp))
                }
                // Petit trait qui relie la citation à la réponse
                Box(Modifier.padding(horizontal = 18.dp).size(width = 2.dp, height = 8.dp).background(colors.soft.copy(alpha = 0.4f)))
            }
            val reactions = msg.reactions[row.line.toString()].orEmpty()
            Box(Modifier.padding(top = if (reactions.isNotEmpty()) 14.dp else 0.dp)) {
                val shape = when {
                    !row.tail -> RoundedCornerShape(18.dp)
                    isMe -> RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)
                    else -> RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)
                }
                val clickMod = Modifier.combinedClickable(
                    onClick = { (row.element as? Element.File)?.let { onOpen(it.att) } },
                    onLongClick = onLongPress,
                )
                val flashAlpha = if (flashing) 0.6f else 1f
                when (val e = row.element) {
                    is Element.Text -> Text(
                        e.text, fontSize = 17.sp, lineHeight = 22.sp,
                        color = if (isMe) Color.White else colors.onGrey,
                        modifier = Modifier.padding(horizontal = if (reactions.isNotEmpty()) 10.dp else 0.dp)
                            .widthIn(max = 290.dp).alpha(flashAlpha).clip(shape)
                            .background(if (isMe) colors.blue else colors.grey).then(clickMod)
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                    )
                    is Element.File -> if (e.att.isImage && Store.attachmentFile(e.att).exists()) {
                        AsyncImage(model = Store.attachmentFile(e.att), contentDescription = e.att.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.padding(horizontal = if (reactions.isNotEmpty()) 10.dp else 0.dp)
                                .widthIn(max = 240.dp).heightIn(max = 300.dp).alpha(flashAlpha).clip(RoundedCornerShape(18.dp)).then(clickMod))
                    } else {
                        Row(Modifier.padding(horizontal = if (reactions.isNotEmpty()) 10.dp else 0.dp).widthIn(max = 260.dp)
                            .clip(RoundedCornerShape(18.dp)).background(colors.grey).then(clickMod).padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = colors.onGrey)
                            Column(Modifier.padding(start = 10.dp)) {
                                Text(e.att.name, color = colors.onGrey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(sizeLabel(e.att.size), color = colors.soft, fontSize = 12.sp)
                            }
                        }
                    }
                }
                if (reactions.isNotEmpty()) Row(
                    Modifier.align(if (isMe) Alignment.TopStart else Alignment.TopEnd).offset(y = (-14).dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf("user", "model").forEach { who ->
                        reactions[who]?.let { emoji ->
                            Text(emoji, fontSize = 14.sp, modifier = Modifier.clip(CircleShape)
                                .background(if (who == "user") colors.blue else colors.grey)
                                .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                                .padding(horizontal = 6.dp, vertical = 3.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun sizeLabel(n: Long): String = when {
    n < 1024 -> "$n o"
    n < 1024 * 1024 -> "%.1f Ko".format(n / 1024.0)
    else -> "%.1f Mo".format(n / 1024.0 / 1024.0)
}

@Composable
private fun TypingBubble() {
    val colors = LocalChatColors.current
    val t = rememberInfiniteTransition(label = "typing")
    Row(Modifier.padding(top = 6.dp).clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)).background(colors.grey)
        .padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(500, delayMillis = i * 160, easing = LinearEasing),
                RepeatMode.Reverse), label = "dot$i")
            Box(Modifier.size(8.dp).alpha(a).clip(CircleShape).background(colors.soft))
        }
    }
}

// ====================================================================== saisie

@Composable
private fun InputBar(
    text: String, onText: (String) -> Unit,
    replyTo: ReplyRef?, characterName: String, onCancelReply: () -> Unit,
    pending: List<Attachment>, onRemovePending: (Attachment) -> Unit,
    onAttach: () -> Unit, onSend: () -> Unit,
    attachMenu: Boolean, onDismissAttach: () -> Unit, onPhotos: () -> Unit, onFiles: () -> Unit,
) {
    val colors = LocalChatColors.current
    val canSend = text.isNotBlank() || pending.isNotEmpty()
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding().imePadding()
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        AnimatedVisibility(replyTo != null) {
            replyTo?.let { r ->
                Row(Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Réponse à ${if (r.role == "user") "toi-même" else characterName}", color = colors.blueText,
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(r.text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                            color = if (r.role == "user") Color.White else colors.onGrey,
                            modifier = Modifier.padding(top = 3.dp).alpha(0.8f).clip(RoundedCornerShape(14.dp))
                                .background(if (r.role == "user") colors.blue else colors.grey).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    IconButton(onClick = onCancelReply) { Icon(Icons.Default.Close, "Annuler la réponse", tint = colors.soft) }
                }
            }
        }
        if (pending.isNotEmpty()) LazyRow(Modifier.padding(start = 44.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(pending, key = { it.file }) { a ->
                Box(Modifier.size(72.dp)) {
                    if (a.isImage) AsyncImage(Store.attachmentFile(a), a.name, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
                    else Column(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(colors.grey).padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = colors.onGrey)
                        Text(a.name, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onGrey)
                    }
                    Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(22.dp).clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f)).clickable { onRemovePending(a) }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Close, "Retirer", tint = Color.White, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Box {
                Box(Modifier.padding(bottom = 3.dp).size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClick = onAttach), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, "Photo ou fichier", tint = colors.soft)
                }
                DropdownMenu(expanded = attachMenu, onDismissRequest = onDismissAttach) {
                    DropdownMenuItem(text = { Text("Photos") }, leadingIcon = { Icon(Icons.Outlined.Image, null) }, onClick = onPhotos)
                    DropdownMenuItem(text = { Text("Fichier") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) }, onClick = onFiles)
                }
            }
            Spacer(Modifier.size(8.dp))
            Row(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(21.dp))
                .border(1.dp, colors.soft.copy(alpha = 0.35f), RoundedCornerShape(21.dp))
                .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (text.isEmpty()) Text("Message", color = colors.soft, fontSize = 17.sp)
                    BasicTextField(text, onText, maxLines = 6, modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontSize = 17.sp, color = MaterialTheme.colorScheme.onBackground),
                        cursorBrush = SolidColor(colors.blueText))
                }
                AnimatedVisibility(canSend, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                    Box(Modifier.padding(start = 4.dp).size(32.dp).clip(CircleShape).background(colors.blue).clickable(onClick = onSend),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.ArrowUpward, "Envoyer", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

// ====================================================================== appui long

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageActions(conv: Conversation, msg: Msg, line: Int, onDismiss: () -> Unit, onReply: () -> Unit,
                           onEdit: () -> Unit, onOpen: (Attachment) -> Unit, onUndo: (String, List<Msg>) -> Unit) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val els = elements(msg)
    val element = els.getOrNull(line) ?: els.last()
    val isLast = conv.history.lastOrNull()?.id == msg.id
    val mine = msg.reactions[line.toString()]?.get("user")

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            // Réactions (tapbacks)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(28.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                Gemini.TAPBACKS.forEach { emoji ->
                    Box(Modifier.size(46.dp).clip(CircleShape).background(if (emoji == mine) colors.blue else Color.Transparent)
                        .clickable { conv.react(msg.id, line, emoji); onDismiss() }, contentAlignment = Alignment.Center) {
                        Text(emoji, fontSize = 24.sp)
                    }
                }
            }
            Text(elementText(element), maxLines = 3, overflow = TextOverflow.Ellipsis, color = colors.soft,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))

            @Composable
            fun action(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, danger: Boolean = false, run: () -> Unit) {
                val c = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                Row(Modifier.fillMaxWidth().clickable { onDismiss(); run() }.padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = c)
                    Text(label, color = c, fontSize = 17.sp, modifier = Modifier.padding(start = 18.dp))
                }
            }

            action("Répondre", Icons.AutoMirrored.Filled.Reply, run = onReply)
            if (element is Element.File) action("Ouvrir", Icons.Outlined.OpenInNew) { onOpen(element.att) }
            action("Copier", Icons.Outlined.ContentCopy) {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("message", elementText(element)))
            }
            if (element is Element.Text) action("Modifier", Icons.Outlined.Edit, run = onEdit)
            if (!msg.isUser && isLast) {
                action("Régénérer", Icons.Outlined.Refresh) { conv.regenerate() }
                val alts = msg.alts
                if (alts.size > 1 && msg.sel > 0) action("Version précédente (${msg.sel}/${alts.size})", Icons.Outlined.SkipPrevious) { conv.swipeVersion(-1) }
                if (alts.size > 1 && msg.sel < alts.size - 1) action("Version suivante (${msg.sel + 2}/${alts.size})", Icons.Outlined.SkipNext) { conv.swipeVersion(1) }
            }
            if (!isLast) action("Revenir à ce message", Icons.Outlined.History) {
                val (snap, n) = conv.rewind(msg.id)
                if (n > 0) onUndo("$n message${if (n > 1) "s" else ""} supprimé${if (n > 1) "s" else ""}", snap)
            }
            action("Supprimer", Icons.Outlined.Delete, danger = true) { onUndo("Message supprimé", conv.remove(listOf(msg.id))) }
        }
    }
}

@Composable
private fun EditDialog(msg: Msg, onDismiss: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var value by remember { mutableStateOf(msg.text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Modifier") },
        text = { OutlinedTextField(value, { value = it }, modifier = Modifier.fillMaxWidth(), minLines = 3) },
        confirmButton = {
            Row {
                if (msg.isUser) TextButton(onClick = { onSave(value.trim(), true) }) { Text("Renvoyer") }
                TextButton(onClick = { onSave(value.trim(), false) }) { Text("OK") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutineSheet(conv: Conversation, onDismiss: () -> Unit, onEdit: () -> Unit) {
    val colors = LocalChatColors.current
    val cur = conv.activity()?.first
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Routine", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (conv.character.routine.isEmpty()) Text("Toujours disponible", color = colors.soft, modifier = Modifier.padding(vertical = 12.dp))
            conv.character.routine.forEach { a ->
                val now = a == cur
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${a.start} – ${a.end}", fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                        color = if (now) colors.blueText else MaterialTheme.colorScheme.onSurface, modifier = Modifier.widthIn(min = 110.dp))
                    Text(a.name, modifier = Modifier.weight(1f), fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                        color = if (now) colors.blueText else MaterialTheme.colorScheme.onSurface)
                    Text(Routine.daysLabel(a.days), color = colors.soft, fontSize = 13.sp)
                }
            }
            TextButton(onClick = onEdit, modifier = Modifier.align(Alignment.End)) { Text("Modifier") }
        }
    }
}
