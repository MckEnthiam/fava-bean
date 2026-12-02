package io.github.favabean.ai

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Vraies actus pour les relances, via les flux RSS de Google News (sans clé).
 *  Seuls les centres d'intérêt du perso partent dans la requête. */
object News {
    private const val MAX_AGE_DAYS = 7

    data class Item(val title: String, val source: String, val time: Long, val topic: String = "")

    private fun fetch(query: String): List<Item> {
        val q = URLEncoder.encode("$query when:${MAX_AGE_DAYS}d", "UTF-8")
        val conn = URL("https://news.google.com/rss/search?q=$q&hl=fr&gl=FR&ceid=FR:fr").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) FavaBean")
        val items = mutableListOf<Item>()
        conn.inputStream.use { input ->
            val p = Xml.newPullParser()
            p.setInput(input, null)
            var title = ""
            var source = ""
            var date = ""
            var inItem = false
            var tag = ""
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> {
                        tag = p.name
                        if (tag == "item") {
                            inItem = true; title = ""; source = ""; date = ""
                        }
                    }
                    XmlPullParser.TEXT -> if (inItem) when (tag) {
                        "title" -> title += p.text
                        "source" -> source += p.text
                        "pubDate" -> date += p.text
                    }
                    XmlPullParser.END_TAG -> {
                        if (p.name == "item") {
                            inItem = false
                            var t = title.trim()
                            if (source.isNotEmpty() && t.endsWith(" - $source")) t = t.dropLast(source.length + 3)
                            val ts = runCatching {
                                ZonedDateTime.parse(date.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                            }.getOrDefault(0L)
                            if (t.isNotEmpty() && System.currentTimeMillis() / 1000 - ts < MAX_AGE_DAYS * 86400L) {
                                items += Item(t, source.trim(), ts)
                            }
                        }
                        tag = ""
                    }
                }
            }
        }
        return items
    }

    /** Un titre récent pas encore partagé, ou null. */
    suspend fun pickHeadline(interests: List<String>, seen: List<String>): Item? = withContext(Dispatchers.IO) {
        runCatching {
            for (topic in interests.shuffled().take(2)) {
                val fresh = fetch(topic).filter { it.title !in seen }.sortedByDescending { it.time }
                if (fresh.isNotEmpty()) return@runCatching fresh.take(10).random().copy(topic = topic)
            }
            null
        }.getOrNull()
    }
}
