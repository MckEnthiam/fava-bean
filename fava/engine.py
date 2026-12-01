"""Moteur de « vraie vie » : routines, départs, retours, relances après un silence.

Toutes les 30 secondes, pour chaque perso :
- il passe de disponible à une activité de sa routine -> s'il discutait récemment,
  il prévient (« je vais à… ») ;
- il revient -> il dit « re » (s'il avait prévenu ou si des messages l'attendent)
  et répond à ce qu'on lui a écrit pendant son absence ;
- il est disponible et des messages l'attendent -> il y répond ;
- personne n'a écrit depuis longtemps -> il relance de lui-même, de façon variée :
  teaser (« tu devineras jamais… »), anecdote, vraie actu liée à ses centres d'intérêt,
  question, pensée du moment… et seulement parfois une réaction au silence.
"""

import random
import time

from gi.repository import GLib

from . import news
from . import routine as rt

TICK_SECONDS = 30
RECENT_CHAT = 2 * 3600  # « je vais à… » seulement si on parlait il y a moins de 2 h
ERROR_PAUSE = 5 * 60  # après une erreur d'API, on attend avant de réessayer tout seul


def _note(text: str) -> str:
    return f"[Situation (ce n'est pas un message de l'autre) : {text}]"


# Types de relance : (clé, poids, consigne). « news » est géré à part (vraie actu).
PING_STYLES = [
    ("teaser", 3, "Écris comme si tu avais un truc à raconter, sans tout dire d'un coup, pour que l'autre "
                  "demande la suite (dans l'esprit de « tu devineras jamais ce qui m'est arrivé » ou « faut "
                  "que jte raconte un truc », mais avec tes mots). L'histoire doit coller à ta vie et à ta routine."),
    ("anecdote", 3, "Raconte une petite anecdote qui vient de t'arriver, cohérente avec qui tu es, ta routine "
                    "et l'heure qu'il est. Concret, vivant, comme à un pote."),
    ("news", 3, None),
    ("question", 2, "Pose une question qui t'intéresse vraiment : sur l'autre, sur un truc dont vous avez parlé "
                    "avant, ou sur une de tes passions."),
    ("share", 2, "Partage une pensée, une envie ou un truc que tu viens de voir, d'écouter ou de manger."),
    ("silence", 1, "Réagis au silence de l'autre, à ta façon (taquin, inquiet, vexé…), sans être robotique."),
]


class Engine:
    def __init__(self, app):
        self.app = app
        self._first = True

    def start(self) -> None:
        GLib.timeout_add_seconds(3, self._first_tick)

    def _first_tick(self):
        self.tick()
        GLib.timeout_add_seconds(TICK_SECONDS, self.tick)
        return GLib.SOURCE_REMOVE

    def tick(self) -> bool:
        now = time.time()
        proactive_budget = [1]  # au plus une relance par tick, pour ne pas que tout le monde écrive d'un coup
        for conv in list(self.app.convs.values()):
            try:
                self._check(conv, now, proactive_budget)
            except Exception as e:  # noqa: BLE001 — un perso cassé ne doit pas bloquer les autres
                print(f"[Moteur] {conv.character.name} : {e}")
        self._first = False
        return GLib.SOURCE_CONTINUE

    def _check(self, conv, now: float, budget: list[int]) -> None:
        if conv.closed:
            return
        st = conv.state
        cur = conv.activity()
        status = cur[0].name if cur else ""
        prev = st.get("status")
        if prev is None:  # première observation de ce perso : on note son statut sans rien dire
            st["status"] = status
            conv.save_state()
            prev = status
        if conv.busy or getattr(conv, "fetching", False):
            return  # on réessaiera au prochain tick

        if status != prev:
            if self._transition(conv, now, prev, status, cur):
                st["status"] = status
                conv.save_state()
                conv.emit("meta-changed")
            return

        if status or now - conv.last_error < ERROR_PAUSE:
            return
        if conv.pending_user():
            conv.schedule_reply()
        elif budget[0] and self._ping_due(conv, now):
            budget[0] -= 1
            self._ping(conv, now)

    # ------------------------------------------------------------ relances

    def _pick_style(self, conv) -> str:
        recent = conv.state.get("ping_styles", [])[-2:]  # pas deux fois le même type de suite
        choices = [(k, w) for k, w, _ in PING_STYLES
                   if k not in recent and (k != "news" or conv.character.interests)]
        keys, weights = zip(*choices)
        return random.choices(keys, weights)[0]

    def _ping(self, conv, now: float, style: str | None = None) -> None:
        style = style or self._pick_style(conv)
        gap = rt.gap_label(now - conv.last_time())
        intro = (f"personne n'a écrit depuis {gap}, tu envoies un message de toi-même. "
                 + ("" if style == "silence" else "Ne parle pas du silence et ne demande pas si l'autre est là. "))
        end = " 1 à 3 messages courts, dans ton style."
        consignes = {k: t for k, _, t in PING_STYLES}

        def send(note: str, used: str) -> None:
            if conv.request("ping", _note(note)):
                styles = conv.state.setdefault("ping_styles", [])
                styles.append(used)
                del styles[:-10]
                conv.save_state()

        if style != "news":
            send(intro + consignes[style] + end, style)
            return

        conv.fetching = True
        seen = conv.state.get("news_seen", [])

        def got(item):
            conv.fetching = False
            if conv.closed or conv.busy:
                return
            if item is None:  # pas d'actu trouvée : on relance autrement
                send(intro + consignes["anecdote"] + end, "anecdote")
                return
            conv.state["news_seen"] = (seen + [item["title"]])[-50:]
            send(intro + f"Tu viens de tomber sur cette vraie actualité ({item['topic']}) : « {item['title']} »"
                 + (f" ({item['source']})" if item["source"] else "")
                 + ". Partage-la spontanément comme un ami qui envoie une news : ta réaction, ton avis. "
                   "N'invente pas de détails que le titre ne donne pas, pas de lien." + end, "news")

        news.pick_headline_async(conv.character.interests, seen, got)

    def _transition(self, conv, now, prev: str, status: str, cur) -> bool:
        """Renvoie False si l'action n'a pas pu partir (on réessaiera)."""
        st = conv.state
        if status and not prev:  # départ
            recent = conv.history and now - conv.last_time() < RECENT_CHAT
            if self._first or not recent:
                st["announced"] = False
                return True
            ok = conv.request("depart", _note(
                f"tu dois partir maintenant : « {status} », jusqu'à {cur[1]:%H:%M} environ. Préviens en "
                "1 ou 2 messages courts, dans ton style, comme on le fait en vrai (par exemple « je vais à… », "
                "« bon jdois y aller »). Ne pose pas de question."))
            st["announced"] = ok
            return ok
        if not status:  # retour
            if st.get("announced") or conv.pending_user():
                pending = conv.pending_user()
                ok = conv.request("return", _note(
                    f"tu reviens de « {prev} ». Commence par signaler ton retour dans ton style "
                    "(par exemple « re », « je suis rentré », « me revoilà »)"
                    + (", puis réponds aux messages reçus pendant ton absence." if pending else ".")))
                if not ok:
                    return False
            st["announced"] = False
            return True
        return True  # passage direct d'une activité à une autre : rien à dire

    def _ping_due(self, conv, now: float) -> bool:
        hours = conv.character.relance_hours
        if not hours or not conv.history:
            return False
        last = conv.history[-1]
        if last["role"] == "model" and last.get("kind") in ("ping", "depart"):
            return False  # pas deux relances d'affilée sans réponse
        jitter = random.Random(last["id"]).uniform(0.85, 1.4)  # pas toujours pile à l'heure
        return now - last.get("time", now) > hours * 3600 * jitter
