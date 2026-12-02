package io.github.favabean.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.UUID

/** Personnages, profil, historiques, états et pièces jointes, dans le stockage privé de l'appli. */
object Store {
    const val DEFAULT_MODEL = "gemini-3.5-flash"
    private val IMAGE_EXTS = listOf("png", "jpg", "jpeg", "webp", "gif")

    lateinit var root: File
        private set
    val charactersDir get() = File(root, "characters")
    private val chatsDir get() = File(root, "chats")
    private val stateDir get() = File(root, "state")
    val attachDir get() = File(root, "attachments")
    private lateinit var prefs: android.content.SharedPreferences

    fun init(context: Context) {
        root = context.filesDir
        prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        if (!charactersDir.exists()) copyBundledCharacters(context)
    }

    /** Premier lancement : les persos fournis avec l'appli deviennent modifiables. */
    private fun copyBundledCharacters(context: Context) {
        val assets = context.assets
        val ids = assets.list("characters") ?: return
        for (id in ids) {
            val files = assets.list("characters/$id") ?: continue
            val dir = File(charactersDir, id).apply { mkdirs() }
            for (f in files) {
                assets.open("characters/$id/$f").use { input -> File(dir, f).outputStream().use { input.copyTo(it) } }
            }
        }
    }

    // ------------------------------------------------------------ profil

    var userName: String
        get() = prefs.getString("name", "") ?: ""
        set(v) = prefs.edit().putString("name", v).apply()
    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit().putString("api_key", v.trim()).apply()
    var sound: Boolean
        get() = prefs.getBoolean("sound", true)
        set(v) = prefs.edit().putBoolean("sound", v).apply()
    val userPfp: File? get() = findPfp(root)

    fun setUserPfp(context: Context, uri: Uri?) = setPfp(context, root, uri)

    // ------------------------------------------------------------ personnages

    fun findPfp(dir: File): File? = IMAGE_EXTS.map { File(dir, "pfp.$it") }.firstOrNull { it.isFile }

    fun setPfp(context: Context, dir: File, uri: Uri?) {
        val data = uri?.let { u -> context.contentResolver.openInputStream(u)?.use { it.readBytes() } }
        IMAGE_EXTS.forEach { File(dir, "pfp.$it").delete() }
        if (data != null) {
            dir.mkdirs()
            // Réduite à 512 px : assez pour un avatar, et légère
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return
            val scale = minOf(1f, 512f / maxOf(bmp.width, bmp.height))
            val small = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1), true)
            File(dir, "pfp.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
    }

    fun loadCharacters(): List<Character> {
        charactersDir.mkdirs()
        return charactersDir.listFiles()?.filter { it.isDirectory }?.mapNotNull { loadCharacter(it) }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
    }

    fun loadCharacter(dir: File): Character? {
        val soulFile = File(dir, "soul.md")
        if (!soulFile.isFile) return null
        val meta = File(dir, "character.toml").takeIf { it.isFile }?.let {
            runCatching { Toml.parse(it.readText()) }.getOrNull()
        } ?: Toml.Doc(emptyMap(), emptyList())
        val m = meta.root
        val routine = meta.routine.mapNotNull { e ->
            val name = (e["name"] as? String)?.trim().orEmpty()
            val start = (e["start"] as? String)?.let { Routine.parseTime(it) }
            val end = (e["end"] as? String)?.let { Routine.parseTime(it) }
            if (name.isEmpty() || start == null || end == null) return@mapNotNull null
            @Suppress("UNCHECKED_CAST")
            val days = ((e["days"] as? List<String>) ?: Routine.DAYS).mapNotNull { d -> Routine.DAYS.indexOf(d).takeIf { it >= 0 } }
            Activity(name, start, end, days.ifEmpty { (0..6).toList() })
        }
        @Suppress("UNCHECKED_CAST")
        return Character(
            id = dir.name,
            name = (m["name"] as? String)?.ifBlank { null } ?: dir.name,
            description = m["description"] as? String ?: "",
            model = (m["model"] as? String)?.ifBlank { null } ?: DEFAULT_MODEL,
            soul = soulFile.readText(),
            dir = dir,
            usePseudo = m["use_pseudo"] as? Boolean ?: true,
            nickname = m["nickname"] as? String ?: "",
            routine = routine,
            relanceHours = ((m["relance_hours"] as? Double) ?: 0.0).coerceAtLeast(0.0),
            interests = ((m["interests"] as? List<String>) ?: emptyList()).map { it.trim() }.filter { it.isNotEmpty() },
        )
    }

    fun saveCharacter(c: Character) {
        c.dir.mkdirs()
        writeAtomic(File(c.dir, "character.toml"), Toml.write(c))
        writeAtomic(File(c.dir, "soul.md"), c.soul.trim() + "\n")
    }

    fun deleteCharacter(c: Character) {
        c.dir.deleteRecursively()
        File(chatsDir, "${c.id}.json").delete()
        File(stateDir, "${c.id}.json").delete()
        File(attachDir, c.id).deleteRecursively()
    }

    fun newCharacterId(name: String): String {
        val slug = Normalizer.normalize(name, Normalizer.Form.NFKD).replace(Regex("[^\\p{ASCII}]"), "")
            .replace(Regex("[^a-zA-Z0-9]+"), "-").trim('-').lowercase().ifEmpty { "perso" }
        var candidate = slug
        var n = 2
        while (File(charactersDir, candidate).exists()) candidate = "$slug-${n++}"
        return candidate
    }

    // ------------------------------------------------------------ historique et état

    fun loadHistory(id: String): List<Msg> = runCatching {
        val a = JSONArray(File(chatsDir, "$id.json").readText())
        (0 until a.length()).map { Msg.from(a.getJSONObject(it)) }.filter { it.text.isNotEmpty() || it.attachments.isNotEmpty() }
    }.getOrElse { emptyList() }

    fun saveHistory(id: String, history: List<Msg>) =
        writeAtomic(File(chatsDir, "$id.json"), JSONArray(history.map { it.toJson() }).toString())

    fun loadState(id: String): JSONObject = runCatching { JSONObject(File(stateDir, "$id.json").readText()) }
        .getOrElse { JSONObject() }

    fun saveState(id: String, state: JSONObject) = writeAtomic(File(stateDir, "$id.json"), state.toString())

    private fun writeAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    // ------------------------------------------------------------ pièces jointes

    fun importAttachment(context: Context, charId: String, uri: Uri): Attachment {
        val cr = context.contentResolver
        var name = "fichier"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val dir = File(attachDir, charId).apply { mkdirs() }
        val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val dest = File(dir, "${UUID.randomUUID().toString().take(8)}_$safe")
        cr.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
            ?: error("fichier illisible")
        return Attachment(file = dest.relativeTo(root).path, name = name, mime = mime, size = dest.length())
    }

    fun attachmentFile(a: Attachment) = File(root, a.file)
}
