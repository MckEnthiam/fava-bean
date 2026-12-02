package io.github.favabean.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Lecture / écriture du petit sous-ensemble de TOML utilisé par character.toml :
 * clés simples (texte, nombre, booléen, liste de textes) et tables [[routine]].
 * Les chaînes sont écrites comme des chaînes JSON, qui sont des chaînes TOML valides.
 */
object Toml {
    data class Doc(val root: Map<String, Any?>, val routine: List<Map<String, Any?>>)

    fun parse(text: String): Doc {
        val root = mutableMapOf<String, Any?>()
        val routine = mutableListOf<MutableMap<String, Any?>>()
        var current: MutableMap<String, Any?> = root
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line == "[[routine]]") {
                current = mutableMapOf()
                routine += current
                continue
            }
            if (line.startsWith("[")) {
                current = mutableMapOf() // table inconnue : ignorée
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().trim('"')
            current[key] = value(line.substring(eq + 1).trim())
        }
        return Doc(root, routine)
    }

    private fun value(v: String): Any? = when {
        v.startsWith("\"") -> runCatching { JSONArray("[$v]").getString(0) }.getOrElse { v.trim('"') }
        v.startsWith("'") -> v.trim('\'')
        v.startsWith("[") -> runCatching {
            val a = JSONArray(v.replace('\'', '"'))
            (0 until a.length()).map { a.get(it).toString() }
        }.getOrElse { emptyList<String>() }
        v == "true" -> true
        v == "false" -> false
        else -> v.substringBefore('#').trim().toDoubleOrNull()
    }

    fun str(s: String): String = JSONObject.quote(s)

    fun write(c: Character): String = buildString {
        appendLine("name = ${str(c.name)}")
        appendLine("description = ${str(c.description)}")
        appendLine("model = ${str(c.model)}")
        appendLine("use_pseudo = ${c.usePseudo}")
        appendLine("nickname = ${str(c.nickname)}")
        val h = c.relanceHours
        appendLine("relance_hours = ${if (h == Math.floor(h)) h.toLong().toString() else h.toString()}")
        appendLine("interests = [" + c.interests.joinToString(", ") { str(it) } + "]")
        for (a in c.routine) {
            appendLine()
            appendLine("[[routine]]")
            appendLine("name = ${str(a.name)}")
            appendLine("start = ${str(a.start)}")
            appendLine("end = ${str(a.end)}")
            appendLine("days = [" + a.days.sorted().joinToString(", ") { str(Routine.DAYS[it]) } + "]")
        }
    }
}
