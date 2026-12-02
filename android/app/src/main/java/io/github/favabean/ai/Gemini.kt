package io.github.favabean.ai

import android.util.Base64
import io.github.favabean.data.Character
import io.github.favabean.data.Msg
import io.github.favabean.data.Routine
import io.github.favabean.data.Store
import io.github.favabean.data.splitLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.format.DateTimeFormatter

/** Appels à l'API Gemini (REST), mêmes consignes que la version de bureau. */
object Gemini {
    private const val API = "https://generativelanguage.googleapis.com/v1beta"
    private const val MAX_MESSAGES = 200
    private const val GAP_SECONDS = 30 * 60
    val TAPBACKS = listOf("❤️", "👍", "👎", "😂", "‼️", "❓")
    private val REACTION = Regex("""^\s*\[\s*r[ée]action\s*:\s*([^\]]{1,8}?)\s*]\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    // Fichiers que Gemini lit directement ; au-delà, on dit juste qu'un fichier a été envoyé
    private val INLINE_MIME = setOf("image/png", "image/jpeg", "image/webp", "image/heic", "image/heif",
        "application/pdf", "audio/mpeg", "audio/wav", "audio/ogg", "audio/flac", "audio/aac", "audio/mp4")
    private const val INLINE_LAST = 6
    private const val INLINE_MAX = 15L * 1024 * 1024

    /** Réponse du perso : texte (une ligne = une bulle) et éventuelle réaction sur ton dernier message. */
    data class Reply(val text: String, val reaction: String?)

    class ApiError(message: String) : Exception(message)

    fun buildSystem(c: Character, userName: String): String {
        val sb = StringBuilder(c.soul.trim())
        val about = mutableListOf<String>()
        if (c.usePseudo && userName.isNotBlank()) about += "La personne avec qui tu discutes s'appelle $userName."
        if (c.nickname.isNotBlank()) about += "Tu l'appelles « ${c.nickname} » : c'est le surnom que tu lui donnes."
        if (about.isNotEmpty()) sb.append("\n\n").append(about.joinToString(" "))
        val cur = Routine.current(c.routine)
        val nowDoing = cur?.let { "${it.first.name} jusqu'à ${it.second.format(DateTimeFormatter.ofPattern("HH:mm"))}" }
            ?: "tu es disponible"
        sb.append("\n\nCONTEXTE (vraie vie)\n")
            .append("- Nous sommes ${Routine.nowLabel()}.\n")
            .append("- Ta routine : ${Routine.describe(c.routine)}.\n")
            .append("- En ce moment : $nowDoing.\n")
            .append("- Les passages entre crochets [ ] dans les messages de l'autre sont du contexte ")
            .append("(temps écoulé, message auquel il répond, réaction, situation). Ce ne sont pas ses mots : ")
            .append("ne les recopie jamais.\n")
            .append("- Quand l'autre répond à un message précis, réagis à ce message-là.\n")
            .append("- Comme sur iMessage, tu peux de temps en temps mettre une réaction sur le dernier message ")
            .append("de l'autre : écris en toute première ligne [réaction: X] avec X parmi ${TAPBACKS.joinToString(" ")}. ")
            .append("Rarement : environ une fois sur cinq, quand le message le mérite vraiment. Si son message ")
            .append("n'appelle pas de réponse (« ok », « mdr »…), tu peux aussi juste réagir sans rien écrire d'autre. ")
            .append("C'est la seule chose que tu écris entre crochets.")
        return sb.toString()
    }

    private fun attachmentParts(m: Msg, inline: Boolean, budget: LongArray): List<Any> {
        val parts = mutableListOf<Any>()
        for (a in m.attachments) {
            val f = Store.attachmentFile(a)
            if (!f.isFile) {
                parts += "[${a.label} (fichier introuvable)]"
                continue
            }
            val size = f.length()
            if (inline && size <= budget[0] && (a.mime in INLINE_MIME || a.mime.startsWith("text/"))) {
                budget[0] -= size
                val data = f.readBytes()
                if (a.mime.startsWith("text/")) {
                    parts += "[Fichier « ${a.name} »]\n" + String(data).take(20000)
                } else {
                    parts += if (a.isImage) "[${a.label} envoyée]" else "[Fichier « ${a.name} »]"
                    parts += JSONObject().put("inlineData", JSONObject().put("mimeType", a.mime)
                        .put("data", Base64.encodeToString(data, Base64.NO_WRAP)))
                }
            } else {
                parts += "[${a.label} envoyé${if (a.isImage) "e" else ""}]"
            }
        }
        return parts
    }

    fun buildContents(history: List<Msg>, note: String?): JSONArray {
        var msgs = history.takeLast(MAX_MESSAGES)
        while (msgs.isNotEmpty() && !msgs[0].isUser) msgs = msgs.drop(1)
        val merged = mutableListOf<Pair<String, MutableList<Any>>>()
        var prevTime: Double? = null
        val budget = longArrayOf(INLINE_MAX)
        var reactions = mutableListOf<String>()
        msgs.forEachIndexed { idx, m ->
            val parts = mutableListOf<Any>()
            if (m.isUser) {
                val prefix = mutableListOf<String>()
                prevTime?.let { if (m.time - it > GAP_SECONDS) prefix += "[${Routine.gapLabel(m.time - it)} plus tard]" }
                prefix += reactions
                reactions = mutableListOf()
                m.replyTo?.let {
                    val whose = if (it.role == "model") "ton message" else "son propre message"
                    prefix += "[En réponse à $whose : « ${it.text} »]"
                }
                if (prefix.isNotEmpty()) parts += prefix.joinToString(" ")
                parts.addAll(attachmentParts(m, idx >= msgs.size - INLINE_LAST, budget))
            }
            if (m.text.isNotBlank()) parts += m.text
            prevTime = m.time
            if (!m.isUser) {
                val lines = splitLines(m.text)
                m.reactions.forEach { (line, who) ->
                    val e = who["user"]
                    val i = line.toIntOrNull()
                    if (e != null && i != null && i < lines.size) reactions += "[Réaction $e à ton message « ${lines[i]} »]"
                }
            }
            if (merged.isNotEmpty() && merged.last().first == m.role) merged.last().second.addAll(parts)
            else merged += m.role to parts
        }
        if (reactions.isNotEmpty()) merged += "user" to reactions.toMutableList<Any>()
        if (note != null) {
            if (merged.isNotEmpty() && merged.last().first == "user") merged.last().second += note
            else merged += "user" to mutableListOf<Any>(note)
        }
        if (merged.isEmpty()) merged += "user" to mutableListOf<Any>("[Début de la conversation]")

        val contents = JSONArray()
        for ((role, parts) in merged) {
            val out = JSONArray()
            val buf = mutableListOf<String>()
            fun flush() {
                if (buf.isNotEmpty()) out.put(JSONObject().put("text", buf.joinToString("\n")))
                buf.clear()
            }
            for (p in parts) {
                if (p is String) buf += p else {
                    flush()
                    out.put(p)
                }
            }
            flush()
            if (out.length() == 0) out.put(JSONObject().put("text", "…"))
            contents.put(JSONObject().put("role", role).put("parts", out))
        }
        return contents
    }

    /** Retire les lignes entre crochets que le modèle recopierait par erreur. */
    private fun clean(text: String): String = text.lines()
        .filterNot { Regex("""\s*\[[^\]]*]\s*""").matches(it) }
        .joinToString("\n") { it.replace(Regex("""^\s*\[[^\]]*]\s*"""), "") }
        .trim()

    private fun http(method: String, url: String, body: String? = null): JSONObject {
        val key = Store.apiKey
        if (key.isBlank()) throw ApiError("clé API Gemini manquante : ajoute-la dans ton profil")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20000
        conn.readTimeout = 120000
        conn.setRequestProperty("x-goog-api-key", key)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
            throw ApiError(msg ?: "erreur HTTP $code")
        }
        return JSONObject(text)
    }

    suspend fun reply(c: Character, history: List<Msg>, userName: String, note: String?): Reply =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", buildSystem(c, userName)))))
                .put("contents", buildContents(history, note))
            val resp = http("POST", "$API/models/${c.model}:generateContent", body.toString())
            val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            val raw = buildString {
                if (parts != null) for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (!p.optBoolean("thought")) append(p.optString("text"))
                }
            }
            val found = REACTION.find(raw)
            Reply(clean(REACTION.replace(raw, "")), found?.groupValues?.get(1)?.trim())
        }

    // Modèles qui ne servent pas à discuter (voix, images, musique, agents…)
    private val NOT_CHAT = listOf("tts", "image", "banana", "lyria", "transcribe", "robotics", "computer-use",
        "antigravity", "deep-research", "customtools", "embedding", "aqa")
    private var modelsCache: List<Pair<String, String>>? = null

    suspend fun listModels(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        modelsCache?.let { return@withContext it }
        val out = mutableListOf<Pair<String, String>>()
        var token: String? = null
        do {
            val url = "$API/models?pageSize=200" + (token?.let { "&pageToken=$it" } ?: "")
            val r = http("GET", url)
            val arr = r.optJSONArray("models") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val id = m.optString("name").removePrefix("models/")
                val actions = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if ("generateContent" in actions && NOT_CHAT.none { it in id }) out += id to m.optString("displayName", id)
            }
            token = r.optString("nextPageToken").ifEmpty { null }
        } while (token != null)
        out.sortBy { it.second.lowercase() }
        modelsCache = out
        out
    }

    fun resetCache() {
        modelsCache = null
    }
}
