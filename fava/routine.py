"""Routines des personnages : activités récurrentes pendant lesquelles ils sont absents."""

import re
from dataclasses import dataclass, field
from datetime import datetime, timedelta

DAYS = ["lun", "mar", "mer", "jeu", "ven", "sam", "dim"]
DAY_NAMES = ["lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche"]
MONTHS = ["janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août",
          "septembre", "octobre", "novembre", "décembre"]


def parse_time(value) -> str | None:
    """'8:5' / '08:05' / '8h05' -> '08:05' (None si invalide)."""
    m = re.fullmatch(r"\s*(\d{1,2})\s*[:hH]\s*(\d{1,2})?\s*", str(value))
    if not m:
        return None
    h, mi = int(m.group(1)), int(m.group(2) or 0)
    if h > 23 or mi > 59:
        return None
    return f"{h:02d}:{mi:02d}"


def _minutes(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


@dataclass
class Activity:
    name: str
    start: str  # "HH:MM"
    end: str  # "HH:MM" (si end <= start, l'activité finit le lendemain)
    days: list[int] = field(default_factory=lambda: list(range(7)))  # 0 = lundi

    def occurrence(self, day: datetime) -> tuple[datetime, datetime]:
        base = day.replace(hour=0, minute=0, second=0, microsecond=0)
        s = base + timedelta(minutes=_minutes(self.start))
        e = base + timedelta(minutes=_minutes(self.end))
        if e <= s:
            e += timedelta(days=1)
        return s, e

    @property
    def hours_label(self) -> str:
        return f"{self.start} – {self.end}"

    @property
    def days_label(self) -> str:
        return days_label(self.days)


def days_label(days: list[int]) -> str:
    d = sorted(set(days))
    if d == list(range(7)):
        return "tous les jours"
    if d == [0, 1, 2, 3, 4]:
        return "lun – ven"
    if d == [5, 6]:
        return "le week-end"
    return ", ".join(DAYS[i] for i in d) or "jamais"


def current(routine: list[Activity], now: datetime | None = None) -> tuple[Activity, datetime] | None:
    """Activité en cours et son heure de fin, ou None si le perso est disponible."""
    now = now or datetime.now()
    for offset in (0, -1):  # -1 : activité commencée hier et qui déborde sur aujourd'hui
        day = now + timedelta(days=offset)
        for a in routine:
            if day.weekday() not in a.days:
                continue
            s, e = a.occurrence(day)
            if s <= now < e:
                return a, e
    return None


def now_label(now: datetime | None = None) -> str:
    now = now or datetime.now()
    return f"{DAY_NAMES[now.weekday()]} {now.day} {MONTHS[now.month - 1]}, {now:%H:%M}"


def describe(routine: list[Activity]) -> str:
    if not routine:
        return "aucune activité fixe, tu es disponible"
    return " ; ".join(f"{a.name} de {a.start} à {a.end} ({a.days_label})" for a in routine)


def gap_label(seconds: float) -> str:
    minutes = int(seconds // 60)
    if minutes < 60:
        return f"{minutes} minutes"
    hours = minutes // 60
    if hours < 48:
        return f"{hours} heure{'s' if hours > 1 else ''}"
    return f"{hours // 24} jours"
