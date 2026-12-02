package io.github.favabean.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Une activité de la routine : pendant ce temps-là le perso est absent. */
data class Activity(
    val name: String,
    val start: String, // "HH:MM"
    val end: String, // si end <= start, l'activité finit le lendemain
    val days: List<Int> = (0..6).toList(), // 0 = lundi
)

data class Character(
    val id: String,
    val name: String,
    val description: String,
    val model: String,
    val soul: String,
    val dir: File,
    val usePseudo: Boolean = true,
    val nickname: String = "",
    val routine: List<Activity> = emptyList(),
    val relanceHours: Double = 0.0,
    val interests: List<String> = emptyList(),
) {
    val pfp: File? get() = Store.findPfp(dir)
}

data class ReplyRef(val id: String, val line: Int, val text: String, val role: String) {
    fun toJson() = JSONObject().put("id", id).put("line", line).put("text", text).put("role", role)

    companion object {
        fun from(o: JSONObject?) = o?.let {
            ReplyRef(it.optString("id"), it.optInt("line"), it.optString("text"), it.optString("role"))
        }
    }
}

data class Attachment(val file: String, val name: String, val mime: String, val size: Long) {
    val isImage get() = mime.startsWith("image/")
    val label get() = if (isImage) "📷 Photo" else "📎 $name"

    fun toJson() = JSONObject().put("file", file).put("name", name).put("mime", mime).put("size", size)

    companion object {
        fun from(o: JSONObject) = Attachment(o.optString("file"), o.optString("name"), o.optString("mime"),
            o.optLong("size"))
    }
}

/** Un message. Même format JSON que la version de bureau (historiques compatibles). */
data class Msg(
    val id: String = UUID.randomUUID().toString(),
    val role: String, // "user" ou "model"
    val text: String,
    val time: Double = System.currentTimeMillis() / 1000.0,
    val read: Boolean = false,
    val readAt: Double? = null,
    val replyTo: ReplyRef? = null,
    val attachments: List<Attachment> = emptyList(),
    val reactions: Map<String, Map<String, String>> = emptyMap(), // ligne -> {user|model -> emoji}
    val alts: List<String> = emptyList(),
    val sel: Int = 0,
    val edited: Boolean = false,
    val kind: String? = null,
    val note: String? = null,
    val handled: Boolean = false,
) {
    val isUser get() = role == "user"

    fun toJson(): JSONObject {
        val o = JSONObject().put("id", id).put("role", role).put("text", text).put("time", time)
        if (read) o.put("read", true)
        readAt?.let { o.put("read_at", it) }
        replyTo?.let { o.put("reply_to", it.toJson()) }
        if (attachments.isNotEmpty()) o.put("attachments", JSONArray(attachments.map { it.toJson() }))
        if (reactions.isNotEmpty()) {
            val r = JSONObject()
            reactions.forEach { (line, who) -> r.put(line, JSONObject(who as Map<*, *>)) }
            o.put("reactions", r)
        }
        if (alts.isNotEmpty()) o.put("alts", JSONArray(alts)).put("sel", sel)
        if (edited) o.put("edited", true)
        kind?.let { o.put("kind", it) }
        note?.let { o.put("note", it) }
        if (handled) o.put("handled", true)
        return o
    }

    companion object {
        fun from(o: JSONObject): Msg {
            val atts = o.optJSONArray("attachments")?.let { a -> (0 until a.length()).map { Attachment.from(a.getJSONObject(it)) } }
            val reactions = mutableMapOf<String, Map<String, String>>()
            o.optJSONObject("reactions")?.let { r ->
                r.keys().forEach { line ->
                    val who = r.optJSONObject(line) ?: return@forEach
                    reactions[line] = who.keys().asSequence().associateWith { who.optString(it) }
                }
            }
            val alts = o.optJSONArray("alts")?.let { a -> (0 until a.length()).map { a.optString(it) } }
            return Msg(
                id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                role = o.optString("role", "user"),
                text = o.optString("text"),
                time = o.optDouble("time", System.currentTimeMillis() / 1000.0),
                read = o.optBoolean("read"),
                readAt = if (o.has("read_at")) o.optDouble("read_at") else null,
                replyTo = ReplyRef.from(o.optJSONObject("reply_to")),
                attachments = atts ?: emptyList(),
                reactions = reactions,
                alts = alts ?: emptyList(),
                sel = o.optInt("sel"),
                edited = o.optBoolean("edited"),
                kind = o.optString("kind").ifEmpty { null },
                note = o.optString("note").ifEmpty { null },
                handled = o.optBoolean("handled"),
            )
        }
    }
}

/** Lignes non vides d'un texte : une ligne d'un perso = une bulle. */
fun splitLines(text: String): List<String> = text.lines().filter { it.isNotBlank() }.ifEmpty { listOf(text) }

/** Ce qui s'affiche d'un message, dans l'ordre : pièces jointes puis texte (ou lignes du perso). */
sealed class Element {
    data class Text(val text: String) : Element()
    data class File(val att: Attachment) : Element()
}

fun elements(msg: Msg): List<Element> {
    if (!msg.isUser) return splitLines(msg.text).map { Element.Text(it) }
    val out = mutableListOf<Element>()
    msg.attachments.forEach { out += Element.File(it) }
    if (msg.text.isNotBlank() || out.isEmpty()) out += Element.Text(msg.text)
    return out
}

fun elementText(e: Element) = when (e) {
    is Element.Text -> e.text
    is Element.File -> e.att.label
}

fun previewText(msg: Msg): String {
    if (msg.text.isNotBlank()) {
        val t = if (msg.isUser) msg.text else splitLines(msg.text).last()
        return t.split(Regex("\\s+")).joinToString(" ").trim()
    }
    return msg.attachments.firstOrNull()?.label ?: ""
}
