package io.github.favabean.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.favabean.FavaApp
import io.github.favabean.ai.Gemini
import io.github.favabean.data.Activity
import io.github.favabean.data.Character
import io.github.favabean.data.Routine
import io.github.favabean.data.Store
import java.io.File

/** Barre du haut des formulaires : Annuler — titre — Enregistrer. */
@Composable
private fun FormHeader(title: String, onCancel: () -> Unit, action: String, enabled: Boolean = true, onAction: () -> Unit) {
    val colors = LocalChatColors.current
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.CenterStart)) { Text("Annuler", color = colors.blueText, fontSize = 17.sp) }
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.align(Alignment.Center))
            TextButton(onClick = onAction, enabled = enabled, modifier = Modifier.align(Alignment.CenterEnd)) {
                Text(action, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = if (enabled) colors.blueText else colors.soft)
            }
        }
        HorizontalDivider(thickness = 0.5.dp)
    }
}

/** Photo ronde avec « Modifier la photo » ; uri = nouvelle photo choisie. */
@Composable
private fun PhotoPicker(current: File?, name: String, picked: Uri?, removed: Boolean, onPick: (Uri) -> Unit, onRemove: () -> Unit) {
    val colors = LocalChatColors.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(onPick) }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).clip(CircleShape).clickable {
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) {
            if (picked != null) AsyncImage(picked, null, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else Avatar(if (removed) null else current, name.ifBlank { "?" }, 96.dp)
        }
        Row {
            TextButton(onClick = { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Text("Modifier la photo", color = colors.blueText)
            }
            if (picked != null || (current != null && !removed)) TextButton(onClick = onRemove) { Text("Retirer", color = colors.soft) }
        }
    }
}

@Composable
private fun Section(title: String? = null, content: @Composable () -> Unit) {
    val colors = LocalChatColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (title != null) Text(title.uppercase(), color = colors.soft, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked, onChange)
    }
}

// ====================================================================== profil

@Composable
fun ProfileScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(Store.userName) }
    var key by remember { mutableStateOf(Store.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(Store.sound) }
    var picked by remember { mutableStateOf<Uri?>(null) }
    var removed by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().imePadding()) {
        FormHeader("Mon profil", onBack, "OK") {
            Store.userName = name.trim()
            if (key.trim() != Store.apiKey) {
                Store.apiKey = key
                Gemini.resetCache()
            }
            Store.sound = sound
            if (picked != null) Store.setUserPfp(context, picked) else if (removed) Store.setUserPfp(context, null)
            onBack()
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            PhotoPicker(Store.userPfp, name.ifBlank { "Moi" }, picked, removed, { picked = it; removed = false }, { picked = null; removed = true })
            Section {
                OutlinedTextField(name, { name = it }, label = { Text("Pseudo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Section("Gemini") {
                OutlinedTextField(key, { key = it }, label = { Text("Clé API") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, "Afficher")
                        }
                    })
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
                }) { Text("Obtenir une clé (gratuit)", color = LocalChatColors.current.blueText) }
            }
            Section("Notifications") {
                SwitchRow("Son des messages", sound) { sound = it }
            }
            Text("Fava Bean pour Android", color = LocalChatColors.current.soft, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().padding(24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

// ====================================================================== personnage

private const val SOUL_TEMPLATE = """Tu es [nom]. Tu n'es pas un assistant : tu discutes comme une vraie personne.

PERSONNALITÉ
- …

FAÇON D'ÉCRIRE
- Messages courts. Une ligne = une bulle.
"""

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CharacterEditor(app: FavaApp, id: String?, onBack: () -> Unit, onSaved: (String) -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val original = id?.let { app.convs[it]?.character }
    var name by remember { mutableStateOf(original?.name ?: "") }
    var description by remember { mutableStateOf(original?.description ?: "") }
    var model by remember { mutableStateOf(original?.model ?: Store.DEFAULT_MODEL) }
    var soul by remember { mutableStateOf(original?.soul?.trim() ?: SOUL_TEMPLATE) }
    var usePseudo by remember { mutableStateOf(original?.usePseudo ?: true) }
    var nickname by remember { mutableStateOf(original?.nickname ?: "") }
    var relance by remember { mutableStateOf(original?.relanceHours?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: "0") }
    var interests by remember { mutableStateOf(original?.interests?.joinToString(", ") ?: "") }
    val routine = remember { mutableStateListOf<Activity>().apply { original?.routine?.let { addAll(it) } } }
    var picked by remember { mutableStateOf<Uri?>(null) }
    var removed by remember { mutableStateOf(false) }
    var editingActivity by remember { mutableStateOf<Int?>(null) } // -1 : nouvelle
    var confirmDelete by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var modelMenu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { models = runCatching { Gemini.listModels() }.getOrDefault(emptyList()) }

    fun save() {
        val cid = original?.id ?: Store.newCharacterId(name)
        val c = Character(
            id = cid, name = name.trim(), description = description.trim(), model = model.trim().ifEmpty { Store.DEFAULT_MODEL },
            soul = soul, dir = original?.dir ?: File(Store.charactersDir, cid), usePseudo = usePseudo, nickname = nickname.trim(),
            routine = routine.toList(), relanceHours = relance.replace(',', '.').toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
            interests = interests.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        )
        Store.saveCharacter(c)
        if (picked != null) Store.setPfp(context, c.dir, picked) else if (removed) Store.setPfp(context, c.dir, null)
        app.reloadCharacters()
        onSaved(cid)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        FormHeader(if (original == null) "Nouveau personnage" else "Modifier", onBack, "OK", enabled = name.isNotBlank()) { save() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            PhotoPicker(original?.pfp, name, picked, removed, { picked = it; removed = false }, { picked = null; removed = true })
            Section {
                OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(description, { description = it }, label = { Text("Description") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ExposedDropdownMenuBox(expanded = modelMenu, onExpandedChange = { modelMenu = it && models.isNotEmpty() }) {
                    OutlinedTextField(model, { model = it }, label = { Text("Modèle") }, singleLine = true,
                        trailingIcon = { if (models.isNotEmpty()) ExposedDropdownMenuDefaults.TrailingIcon(modelMenu) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable))
                    ExposedDropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        models.forEach { (mid, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { model = mid; modelMenu = false })
                        }
                    }
                }
            }
            Section("Toi") {
                SwitchRow("Connaît ton pseudo", usePseudo) { usePseudo = it }
                OutlinedTextField(nickname, { nickname = it }, label = { Text("Surnom qu'il te donne") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Section("Routine") {
                routine.forEachIndexed { i, a ->
                    Row(Modifier.fillMaxWidth().clickable { editingActivity = i }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.name, fontSize = 16.sp)
                            Text("${a.start} – ${a.end} · ${Routine.daysLabel(a.days)}", color = LocalChatColors.current.soft, fontSize = 13.sp)
                        }
                        IconButton(onClick = { routine.removeAt(i) }) { Icon(Icons.Outlined.Delete, "Supprimer") }
                    }
                }
                TextButton(onClick = { editingActivity = -1 }) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.size(6.dp))
                    Text("Ajouter une activité")
                }
            }
            Section("Vie") {
                OutlinedTextField(relance, { relance = it }, label = { Text("Relance après (heures, 0 = jamais)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(interests, { interests = it }, label = { Text("Sujets d'actus (séparés par des virgules)") },
                    modifier = Modifier.fillMaxWidth())
            }
            Section("Soul") {
                OutlinedTextField(soul, { soul = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                    textStyle = MaterialTheme.typography.bodyMedium)
            }
            if (original != null) TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Supprimer le personnage", color = MaterialTheme.colorScheme.error, fontSize = 17.sp)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    editingActivity?.let { i ->
        ActivityDialog(routine.getOrNull(i), onDismiss = { editingActivity = null }) { a ->
            if (i >= 0) routine[i] = a else routine += a
            editingActivity = null
        }
    }
    if (confirmDelete && original != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Supprimer ${original.name} ?") },
        text = { Text("Sa conversation sera aussi supprimée.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                app.convs[original.id]?.close()
                Store.deleteCharacter(original)
                app.reloadCharacters()
                onDeleted()
            }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuler") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityDialog(activity: Activity?, onDismiss: () -> Unit, onDone: (Activity) -> Unit) {
    var name by remember { mutableStateOf(activity?.name ?: "") }
    var start by remember { mutableStateOf(activity?.start ?: "09:00") }
    var end by remember { mutableStateOf(activity?.end ?: "17:00") }
    val days = remember { mutableStateListOf<Int>().apply { addAll(activity?.days ?: (0..6).toList()) } }
    val s = Routine.parseTime(start)
    val e = Routine.parseTime(end)
    val valid = name.isNotBlank() && s != null && e != null && days.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (activity == null) "Nouvelle activité" else "Activité") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Activité") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it }, label = { Text("Début") }, singleLine = true, isError = s == null,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(end, { end = it }, label = { Text("Fin") }, singleLine = true, isError = e == null,
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Routine.DAYS.forEachIndexed { i, d ->
                        FilterChip(selected = i in days, onClick = { if (i in days) days.remove(i) else days += i },
                            label = { Text(d.take(2).replaceFirstChar { it.uppercase() }) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onDone(Activity(name.trim(), s!!, e!!, days.sorted())) }) {
                Text(if (activity == null) "Ajouter" else "OK")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}
