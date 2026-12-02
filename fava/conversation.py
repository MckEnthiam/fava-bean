"""Une conversation avec un personnage : historique, réponses, versions, non-lus.

Indépendante de l'affichage : les vues (liste, chat) écoutent ses signaux, et le moteur
de routines (engine.py) peut faire parler le perso même si sa conversation n'est pas ouverte.
"""

import copy
import random
import time

from gi.repository import GLib, GObject

from . import llm
from . import routine as rt
import shutil

from .store import (ATTACH_DIR, Character, attachment_label, load_history, load_state, make_message,
                    save_history, save_state)


def burst_delays(lines: list[str]) -> list[int]:
    """Délais (ms) avant chaque bulle suivante d'une rafale, comme si le perso tapait."""
    return [min(1600, 350 + 30 * len(l)) for l in lines[1:]]


def split_lines(text: str) -> list[str]:
    return [l for l in text.splitlines() if l.strip()] or [text]


def preview_text(msg: dict) -> str:
    """Texte court d'un message (liste, citations) : dernière ligne, ou « 📷 Photo »."""
    if msg["text"].strip():
        lines = split_lines(msg["text"])
        return " ".join((lines[-1] if msg["role"] == "model" else msg["text"]).split())
    atts = msg.get("attachments") or []
    return attachment_label(atts[0]) if atts else ""


class Conversation(GObject.Object):
    __gsignals__ = {
        "message-added": (GObject.SignalFlags.RUN_FIRST, None, (str, bool)),  # id, animer
        "message-changed": (GObject.SignalFlags.RUN_FIRST, None, (str,)),
        "messages-removed": (GObject.SignalFlags.RUN_FIRST, None, (object,)),  # liste d'ids
        "reset": (GObject.SignalFlags.RUN_FIRST, None, ()),
        "meta-changed": (GObject.SignalFlags.RUN_FIRST, None, ()),  # écrit…, statut, non-lus
        "error": (GObject.SignalFlags.RUN_FIRST, None, (str,)),
    }

    def __init__(self, app, character: Character):
        super().__init__()
        self.app = app
        self.character = character
        self.history = load_history(character.id)
        self.state = load_state(character.id)
        self.typing = False
        self.closed = False
        self.busy = False
        self.last_error = 0.0
        self._generation = 0  # change à chaque annulation : les réponses en cours sont ignorées
        self._reply_timer = 0
        self._draft_timer = 0
        self._last_request: tuple[str, str | None] = ("reply", None)

    # ------------------------------------------------------------ infos

    @property
    def id(self) -> str:
        return self.character.id

    @property
    def unread(self) -> int:
        return int(self.state.get("unread", 0))

    def activity(self):
        return rt.current(self.character.routine)

    @property
    def available(self) -> bool:
        return self.activity() is None

    def status_text(self) -> str:
        if self.typing:
            return "écrit…"
        cur = self.activity()
        if cur:
            return f"{cur[0].name} · revient vers {cur[1]:%H:%M}"
        return "en ligne"

    def last_time(self) -> float:
        return self.history[-1].get("time", 0) if self.history else 0

    def pending_user(self) -> bool:
        # « handled » : le perso a seulement mis une réaction, il n'a rien à répondre
        return bool(self.history) and self.history[-1]["role"] == "user" and not self.history[-1].get("handled")

    def index(self, mid: str) -> int | None:
        return next((i for i, m in enumerate(self.history) if m["id"] == mid), None)

    def get(self, mid: str) -> dict | None:
        i = self.index(mid)
        return None if i is None else self.history[i]

    # ------------------------------------------------------------ persistance

    def _save(self) -> None:
        save_history(self.id, self.history)

    def save_state(self) -> None:
        save_state(self.id, self.state)

    def set_character(self, character: Character) -> None:
        self.character = character
        self.emit("meta-changed")

    def close(self) -> None:
        self.closed = True
        self.cancel()
        if self._draft_timer:
            GLib.source_remove(self._draft_timer)
            self._draft_timer = 0
            self.save_state()

    def mark_read(self) -> None:
        if self.unread:
            self.state["unread"] = 0
            self.save_state()
            self.emit("meta-changed")

    def _set_typing(self, value: bool) -> None:
        if self.typing != value:
            self.typing = value
            self.emit("meta-changed")

    # ------------------------------------------------------------ envoi

    def send(self, text: str, reply_to: dict | None = None, attachments: list[dict] | None = None) -> None:
        msg = make_message("user", text)
        if reply_to:
            msg["reply_to"] = reply_to
        if attachments:
            msg["attachments"] = attachments
        self.history.append(msg)
        self._save()
        self.emit("message-added", msg["id"], False)
        self.schedule_reply()

    def schedule_reply(self) -> None:
        """Répond aux messages en attente, après un petit temps de lecture, si le perso est dispo."""
        if self.closed or not self.available or not self.pending_user() or self._reply_timer:
            return

        def fire():
            self._reply_timer = 0
            if not self.busy and self.pending_user() and self.available:
                self.request("reply")
            return GLib.SOURCE_REMOVE

        self._reply_timer = GLib.timeout_add(random.randint(1200, 3500), fire)

    def cancel(self) -> None:
        """Abandonne la réponse en cours (elle sera ignorée à son arrivée)."""
        self._generation += 1
        self.busy = False
        if self._reply_timer:
            GLib.source_remove(self._reply_timer)
            self._reply_timer = 0
        self._set_typing(False)

    def request(self, kind: str = "reply", note: str | None = None) -> bool:
        """kind : reply, regen, depart, return, ping. Renvoie False si impossible maintenant."""
        if self.closed or self.busy:
            return False
        target = None
        if kind == "regen":
            if not self.history or self.history[-1]["role"] != "model":
                return False
            target = self.history[-1]["id"]
            context = self.history[:-1]
            note = self.history[-1].get("note")
        else:
            if kind == "reply" and not self.pending_user():
                return False
            context = list(self.history)
        self._last_request = (kind, note)

        # Le perso « lit » les messages auxquels il répond
        newly_read = [m for m in context if m["role"] == "user" and not m.get("read")]
        for m in newly_read:
            m["read"] = True
            m["read_at"] = time.time()
        if newly_read:
            self._save()
            for m in newly_read[-2:]:
                self.emit("message-changed", m["id"])

        self.busy = True
        self._set_typing(True)
        gen = self._generation
        llm.request_reply(self.character, context, self.app.profile.name,
                          lambda text, err: self._on_reply(gen, kind, target, note, text, err), note=note)
        return True

    def retry(self) -> None:
        kind, note = self._last_request
        self.request(kind, note)

    def _on_reply(self, gen, kind, target, note, text, error) -> None:
        if self.closed or gen != self._generation:
            return
        if error is not None:
            self.busy = False
            self.last_error = time.time()
            self._set_typing(False)
            print(f"[Erreur API] {self.character.name} : {error}")
            self.emit("error", str(error))
            return
        reaction = getattr(text, "reaction", None)
        if reaction and kind == "reply":
            self._react_as_model(next(
                (m for m in reversed(self.history) if m["role"] == "user"), None), reaction)
        if not text:
            if reaction and self.history and self.history[-1]["role"] == "user":
                self.history[-1]["handled"] = True
                self._save()
            self._done(gen, 0)
            return
        text = str(text)
        lines = split_lines(text)
        if target is not None:  # régénération : nouvelle version de la dernière réponse
            i = self.index(target)
            if i is None or i != len(self.history) - 1:
                self._done(gen, 0)
                return
            msg = self.history[i]
            alts = self._alts(msg)
            alts.append(text)
            msg["sel"] = len(alts) - 1
            msg["text"] = text
            msg.pop("edited", None)
            self._save()
            self.emit("message-changed", target)
        else:
            msg = make_message("model", text)
            msg["kind"] = kind
            if note:
                msg["note"] = note
            self.history.append(msg)
            self._save()
            if not self.app.is_viewing(self.id):
                self.state["unread"] = self.unread + 1
                self.save_state()
            self.emit("message-added", msg["id"], True)
            try:
                self.app.notify_message(self, msg)
            except Exception as e:  # noqa: BLE001 — une notification ratée ne doit pas bloquer la conversation
                print(f"[Notification] {e}")
        # « écrit… » reste affiché pendant que les bulles de la rafale arrivent
        self._done(gen, sum(burst_delays(lines)))

    def _done(self, gen: int, delay: int) -> None:
        def finish():
            if gen != self._generation:
                return GLib.SOURCE_REMOVE
            self.busy = False
            self._set_typing(False)
            self.schedule_reply()  # messages envoyés pendant qu'il écrivait
            return GLib.SOURCE_REMOVE

        if delay:
            GLib.timeout_add(delay + 50, finish)
        else:
            finish()

    # ------------------------------------------------------------ réactions (tapbacks)

    @staticmethod
    def _last_line(msg: dict) -> int:
        n = len(msg.get("attachments") or []) + (1 if msg["text"].strip() or not msg.get("attachments") else 0)
        return max(0, n - 1)

    def _react_as_model(self, msg: dict | None, emoji: str) -> None:
        if msg is None:
            return
        msg.setdefault("reactions", {}).setdefault(str(self._last_line(msg)), {})["model"] = emoji
        self._save()
        self.emit("message-changed", msg["id"])

    def react(self, mid: str, line: int, emoji: str) -> None:
        """Tapback de l'utilisateur sur une bulle ; la même réaction une 2e fois l'enlève."""
        msg = self.get(mid)
        if msg is None:
            return
        slot = msg.setdefault("reactions", {}).setdefault(str(line), {})
        if slot.get("user") == emoji:
            slot.pop("user")
        else:
            slot["user"] = emoji
        if not slot:
            msg["reactions"].pop(str(line))
        self._save()
        self.emit("message-changed", mid)

    # ------------------------------------------------------------ épingle, non-lu, brouillon

    @property
    def pinned(self) -> bool:
        return bool(self.state.get("pinned"))

    def set_pinned(self, value: bool) -> None:
        self.state["pinned"] = value
        self.save_state()
        self.emit("meta-changed")

    def mark_unread(self) -> None:
        self.state["unread"] = max(1, self.unread)
        self.save_state()
        self.emit("meta-changed")

    @property
    def draft(self) -> str:
        return self.state.get("draft", "")

    def set_draft(self, text: str) -> None:
        if text == self.draft:
            return
        self.state["draft"] = text
        if self._draft_timer:
            GLib.source_remove(self._draft_timer)

        def save():
            self._draft_timer = 0
            self.save_state()
            return GLib.SOURCE_REMOVE

        self._draft_timer = GLib.timeout_add(800, save)
        self.emit("meta-changed")

    # ------------------------------------------------------------ versions

    @staticmethod
    def _alts(msg: dict) -> list[str]:
        if not msg.get("alts"):
            msg["alts"] = [msg["text"]]
            msg["sel"] = 0
        return msg["alts"]

    def regenerate(self) -> None:
        if self.history and self.history[-1]["role"] == "model":
            self.cancel()
            self.request("regen")

    def swipe(self, step: int) -> None:
        if not self.history or self.history[-1]["role"] != "model":
            return
        msg = self.history[-1]
        alts = self._alts(msg)
        new = msg.get("sel", 0) + step
        if new >= len(alts):
            self.regenerate()
            return
        if new < 0:
            return
        self.cancel()
        msg["sel"] = new
        msg["text"] = alts[new]
        self._save()
        self.emit("message-changed", msg["id"])

    # ------------------------------------------------------------ modifications

    def edit(self, mid: str, text: str, resend: bool = False) -> None:
        i = self.index(mid)
        if i is None or not text:
            return
        msg = self.history[i]
        if text != msg["text"]:
            msg["text"] = text
            msg["edited"] = True
            if msg["role"] == "model":
                self._alts(msg)[msg.get("sel", 0)] = text
        if resend:
            self.cancel()
            removed = [m["id"] for m in self.history[i + 1:]]
            del self.history[i + 1:]
            self._save()
            self.emit("message-changed", mid)
            if removed:
                self.emit("messages-removed", removed)
            if msg["role"] == "user":
                msg["read"] = False
                msg.pop("handled", None)
                self.schedule_reply()
        else:
            self._save()
            self.emit("message-changed", mid)

    def remove(self, ids: list[str]) -> list[dict]:
        """Supprime des messages. Renvoie une copie de l'historique d'avant (pour Annuler)."""
        snapshot = copy.deepcopy(self.history)
        ids = set(ids)
        if not ids:
            return snapshot
        self.cancel()
        self.history = [m for m in self.history if m["id"] not in ids]
        self._save()
        self.emit("messages-removed", list(ids))
        return snapshot

    def rewind(self, mid: str) -> tuple[list[dict], int]:
        i = self.index(mid)
        if i is None:
            return copy.deepcopy(self.history), 0
        ids = [m["id"] for m in self.history[i + 1:]]
        snapshot = self.remove(ids)
        if self.pending_user():  # revenu à un de ses propres messages : le perso y répond
            self.history[-1]["read"] = False
            self.history[-1].pop("handled", None)
            self.schedule_reply()
        return snapshot, len(ids)

    def restore(self, snapshot: list[dict]) -> None:
        self.cancel()
        self.history = snapshot
        self._save()
        self.emit("reset")

    def clear(self) -> None:
        self.cancel()
        self.history = []
        self.state["unread"] = 0
        shutil.rmtree(ATTACH_DIR / self.id, ignore_errors=True)
        self._save()
        self.save_state()
        self.emit("reset")
        self.emit("meta-changed")
