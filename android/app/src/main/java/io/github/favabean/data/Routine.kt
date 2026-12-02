package io.github.favabean.data

import java.time.LocalDateTime

/** Routines des personnages : activités récurrentes pendant lesquelles ils sont absents. */
object Routine {
    val DAYS = listOf("lun", "mar", "mer", "jeu", "ven", "sam", "dim")
    val DAY_NAMES = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
    val MONTHS = listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août",
        "septembre", "octobre", "novembre", "décembre")

    /** "8:5" / "08:05" / "8h05" -> "08:05" (null si invalide). */
    fun parseTime(value: String): String? {
        val m = Regex("""\s*(\d{1,2})\s*[:hH]\s*(\d{1,2})?\s*""").matchEntire(value) ?: return null
        val h = m.groupValues[1].toInt()
        val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
        if (h > 23 || mi > 59) return null
        return "%02d:%02d".format(h, mi)
    }

    private fun minutes(hhmm: String): Long {
        val (h, m) = hhmm.split(":")
        return h.toLong() * 60 + m.toLong()
    }

    private fun occurrence(a: Activity, day: LocalDateTime): Pair<LocalDateTime, LocalDateTime> {
        val base = day.toLocalDate().atStartOfDay()
        val s = base.plusMinutes(minutes(a.start))
        var e = base.plusMinutes(minutes(a.end))
        if (!e.isAfter(s)) e = e.plusDays(1)
        return s to e
    }

    /** Activité en cours et son heure de fin, ou null si le perso est disponible. */
    fun current(routine: List<Activity>, now: LocalDateTime = LocalDateTime.now()): Pair<Activity, LocalDateTime>? {
        for (offset in listOf(0L, -1L)) { // -1 : activité commencée hier qui déborde sur aujourd'hui
            val day = now.plusDays(offset)
            val weekday = day.dayOfWeek.value - 1
            for (a in routine) {
                if (weekday !in a.days) continue
                val (s, e) = occurrence(a, day)
                if (!now.isBefore(s) && now.isBefore(e)) return a to e
            }
        }
        return null
    }

    fun daysLabel(days: List<Int>): String {
        val d = days.toSortedSet().toList()
        return when (d) {
            (0..6).toList() -> "tous les jours"
            listOf(0, 1, 2, 3, 4) -> "lun – ven"
            listOf(5, 6) -> "le week-end"
            else -> d.joinToString(", ") { DAYS[it] }.ifEmpty { "jamais" }
        }
    }

    fun nowLabel(now: LocalDateTime = LocalDateTime.now()) =
        "${DAY_NAMES[now.dayOfWeek.value - 1]} ${now.dayOfMonth} ${MONTHS[now.monthValue - 1]}, " +
            "%02d:%02d".format(now.hour, now.minute)

    fun describe(routine: List<Activity>): String =
        if (routine.isEmpty()) "aucune activité fixe, tu es disponible"
        else routine.joinToString(" ; ") { "${it.name} de ${it.start} à ${it.end} (${daysLabel(it.days)})" }

    fun gapLabel(seconds: Double): String {
        val minutes = (seconds / 60).toInt()
        if (minutes < 60) return "$minutes minutes"
        val hours = minutes / 60
        if (hours < 48) return "$hours heure${if (hours > 1) "s" else ""}"
        return "${hours / 24} jours"
    }
}
