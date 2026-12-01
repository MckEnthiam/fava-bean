"""Appels à Gemini, faits dans un thread pour ne pas bloquer l'interface."""

import os
import re
import threading

from dotenv import load_dotenv
from gi.repository import GLib

from . import routine as rt
from .store import ROOT, Character

load_dotenv(ROOT / ".env")

MAX_MESSAGES = 200  # contexte envoyé au modèle (les plus récents)
GAP_SECONDS = 30 * 60  # au-delà, on signale au modèle le temps écoulé entre deux messages

_client = None
_client_lock = threading.Lock()


def _get_client():
    global _client
    with _client_lock:
        if _client is None:
            key = os.getenv("GEMINI_API_KEY")
            if not key:
                raise RuntimeError("GEMINI_API_KEY manquante dans le fichier .env")
            from google import genai

            _client = genai.Client(api_key=key)
        return _client


def build_system(character: Character, user_name: str) -> str:
    system = character.soul.strip()
    about_user = []
    if character.use_pseudo and user_name:
        about_user.append(f"La personne avec qui tu discutes s'appelle {user_name}.")
    if character.nickname:
        about_user.append(f"Tu l'appelles « {character.nickname} » : c'est le surnom que tu lui donnes.")
    if about_user:
        system += "\n\n" + " ".join(about_user)

    cur = rt.current(character.routine)
    now_doing = f"{cur[0].name} jusqu'à {cur[1]:%H:%M}" if cur else "tu es disponible"
    system += (
        "\n\nCONTEXTE (vraie vie)\n"
        f"- Nous sommes {rt.now_label()}.\n"
        f"- Ta routine : {rt.describe(character.routine)}.\n"
        f"- En ce moment : {now_doing}.\n"
        "- Les passages entre crochets [ ] dans les messages de l'autre sont du contexte "
        "(temps écoulé, message auquel il répond, situation). Ce ne sont pas ses mots : "
        "ne les recopie jamais et n'écris jamais toi-même de crochets.\n"
        "- Quand l'autre répond à un message précis, réagis à ce message-là."
    )
    return system


# Fichiers que Gemini sait lire directement ; au-delà, on dit juste qu'un fichier a été envoyé
_INLINE_MIME = ("image/png", "image/jpeg", "image/webp", "image/heic", "image/heif", "application/pdf",
                "audio/mpeg", "audio/wav", "audio/ogg", "audio/flac", "audio/aac")
_INLINE_LAST = 6  # pièces jointes des 6 derniers messages seulement (sinon trop lourd)
_INLINE_MAX = 15 * 1024 * 1024


def _attachment_parts(msg: dict, inline: bool, budget: list[int]) -> list:
    from google.genai import types

    from .store import attachment_path, attachment_label

    parts = []
    for att in msg.get("attachments") or []:
        path, mime = attachment_path(att), att.get("mime", "")
        label = attachment_label(att)
        try:
            size = path.stat().st_size
        except OSError:
            parts.append(f"[{label} (fichier introuvable)]")
            continue
        if inline and size <= budget[0] and (mime in _INLINE_MIME or mime.startswith("text/")):
            budget[0] -= size
            data = path.read_bytes()
            if mime.startswith("text/"):
                parts.append(f"[Fichier « {att['name']} »]\n" + data.decode("utf-8", "replace")[:20000])
            else:
                parts.append(f"[{label} envoyée]" if mime.startswith("image/") else f"[Fichier « {att['name']} »]")
                parts.append(types.Part.from_bytes(data=data, mime_type=mime))
        else:
            parts.append(f"[{label} envoyé{'e' if mime.startswith('image/') else ''}]")
    return parts


def _build_contents(history: list[dict], note: str | None):
    from google.genai import types

    msgs = history[-MAX_MESSAGES:]
    while msgs and msgs[0]["role"] != "user":
        msgs = msgs[1:]
    merged: list[list] = []  # [rôle, [str | Part, ...]]
    prev_time = None
    budget = [_INLINE_MAX]
    for idx, m in enumerate(msgs):
        parts: list = []
        t = m.get("time")
        if m["role"] == "user":
            prefix = []
            if prev_time and t and t - prev_time > GAP_SECONDS:
                prefix.append(f"[{rt.gap_label(t - prev_time)} plus tard]")
            if rt_ := m.get("reply_to"):
                whose = "ton message" if rt_.get("role") == "model" else "son propre message"
                prefix.append(f"[En réponse à {whose} : « {rt_.get('text', '')} »]")
            if prefix:
                parts.append(" ".join(prefix))
            parts += _attachment_parts(m, idx >= len(msgs) - _INLINE_LAST, budget)
        if m["text"].strip():
            parts.append(m["text"])
        prev_time = t or prev_time
        # Fusionne les messages consécutifs du même rôle (ex : plusieurs envois d'affilée)
        if merged and merged[-1][0] == m["role"]:
            merged[-1][1] += parts
        else:
            merged.append([m["role"], parts])
    if note:
        if merged and merged[-1][0] == "user":
            merged[-1][1].append(note)
        else:
            merged.append(["user", [note]])
    if not merged:
        merged = [["user", ["[Début de la conversation]"]]]

    contents = []
    for role, parts in merged:
        out, buf = [], []
        for p in parts + [None]:
            if isinstance(p, str):
                buf.append(p)
                continue
            if buf:  # textes consécutifs regroupés en une seule partie
                out.append(types.Part(text="\n".join(buf)))
                buf = []
            if p is not None:
                out.append(p)
        contents.append(types.Content(role=role, parts=out or [types.Part(text="…")]))
    return contents


def _clean(text: str) -> str:
    """Retire les lignes entre crochets que le modèle recopierait par erreur."""
    lines = [l for l in text.splitlines() if not re.fullmatch(r"\s*\[[^\]]*\]\s*", l)]
    lines = [re.sub(r"^\s*\[[^\]]*\]\s*", "", l) for l in lines]
    return "\n".join(lines).strip()


# Modèles qui ne servent pas à discuter (voix, images, musique, agents…)
_NOT_CHAT = ("tts", "image", "banana", "lyria", "transcribe", "robotics", "computer-use",
             "antigravity", "deep-research", "customtools", "embedding", "aqa")
_models_cache: list[tuple[str, str]] | None = None


def list_models_async(callback) -> None:
    """callback(liste de (id, nom affiché), erreur) sur le thread GTK. Résultat mis en cache."""
    if _models_cache is not None:
        callback(_models_cache, None)
        return

    def done(models, error):
        callback(models, error)
        return GLib.SOURCE_REMOVE

    def work():
        global _models_cache
        try:
            models = []
            for m in _get_client().models.list():
                mid = (m.name or "").removeprefix("models/")
                if "generateContent" in (m.supported_actions or []) and not any(w in mid for w in _NOT_CHAT):
                    models.append((mid, m.display_name or mid))
            models.sort(key=lambda x: x[1].casefold())
            _models_cache = models
            GLib.idle_add(done, models, None)
        except Exception as e:  # noqa: BLE001
            GLib.idle_add(done, None, e)

    threading.Thread(target=work, daemon=True).start()


def request_reply(character: Character, history: list[dict], user_name: str, callback,
                  note: str | None = None) -> None:
    """callback(text, error) est appelé sur le thread GTK.
    note : consigne de situation ajoutée en fin de contexte (départ, retour, relance…)."""
    system = build_system(character, user_name)
    contents = _build_contents(history, note)

    def done(text, error):
        callback(text, error)
        return GLib.SOURCE_REMOVE

    def work():
        try:
            from google.genai import types

            resp = _get_client().models.generate_content(
                model=character.model,
                contents=contents,
                config=types.GenerateContentConfig(system_instruction=system),
            )
            GLib.idle_add(done, _clean(resp.text or ""), None)
        except Exception as e:  # noqa: BLE001 — toute erreur est affichée à l'utilisateur
            GLib.idle_add(done, None, e)

    threading.Thread(target=work, daemon=True).start()
