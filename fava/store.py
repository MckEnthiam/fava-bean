"""Personnages (dossier characters/), profil utilisateur, historiques et états sauvegardés."""

import json
import mimetypes
import os
import sys
import re
import shutil
import time
import tomllib
import unicodedata
import uuid
from dataclasses import dataclass, field
from pathlib import Path

import gi

gi.require_version("Gdk", "4.0")
from gi.repository import Gdk, GLib  # noqa: E402

from .routine import DAYS, Activity, parse_time  # noqa: E402

# Fichiers de l'appli (code, sons, persos fournis). Dans la version Windows (PyInstaller) : sys._MEIPASS.
ROOT = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent.parent))
DATA_DIR = Path(GLib.get_user_data_dir()) / "fava-bean"  # Linux : ~/.local/share, Windows : AppData\Local
# Appli installée (Windows, ou install.sh sous Linux) : les persos sont copiés dans les données de
# l'utilisateur pour être modifiables. Depuis le dossier du projet : on modifie characters/ directement.
INSTALLED = hasattr(sys, "_MEIPASS") or (ROOT / "INSTALLED").exists()
BUNDLED_CHARACTERS = ROOT / "characters"
CHARACTERS_DIR = DATA_DIR / "characters" if INSTALLED else BUNDLED_CHARACTERS
SECRETS_FILE = DATA_DIR / "secrets.env"
CHATS_DIR = DATA_DIR / "chats"
STATE_DIR = DATA_DIR / "state"
ATTACH_DIR = DATA_DIR / "attachments"
PROFILE_FILE = DATA_DIR / "profile.json"

DEFAULT_MODEL = "gemini-3.5-flash"
IMAGE_EXTS = (".png", ".jpg", ".jpeg", ".webp", ".gif")


def _find_pfp(folder: Path, stem: str = "pfp") -> Path | None:
    for ext in IMAGE_EXTS:
        p = folder / f"{stem}{ext}"
        if p.is_file():
            return p
    return None


def _set_pfp(folder: Path, source: Path | None, stem: str = "pfp") -> None:
    """Remplace la photo (source=None la retire)."""
    if source is not None:
        source = Path(source)
        data = source.read_bytes()  # lu avant de supprimer, au cas où source == ancienne pfp
    for ext in IMAGE_EXTS:
        (folder / f"{stem}{ext}").unlink(missing_ok=True)
    if source is not None:
        ext = source.suffix.lower() if source.suffix.lower() in IMAGE_EXTS else ".png"
        (folder / f"{stem}{ext}").write_bytes(data)


def _write_atomic(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(text, encoding="utf-8")
    tmp.replace(path)


def _toml_str(value: str) -> str:
    # Les chaînes JSON sont des chaînes TOML "basiques" valides.
    return json.dumps(value, ensure_ascii=False)


_texture_cache: dict[tuple[str, float], Gdk.Texture] = {}


def load_texture(path: Path | None) -> Gdk.Texture | None:
    if path is None:
        return None
    try:
        key = (str(path), path.stat().st_mtime)
        if key not in _texture_cache:
            _texture_cache[key] = Gdk.Texture.new_from_filename(str(path))
        return _texture_cache[key]
    except (OSError, GLib.Error) as e:
        print(f"[Image] Impossible de charger {path} : {e}")
        return None


# ---------------------------------------------------------------- Personnages


@dataclass
class Character:
    id: str
    name: str
    description: str
    model: str
    soul: str
    path: Path
    use_pseudo: bool = True  # le perso connaît le pseudo de l'utilisateur
    nickname: str = ""  # surnom que ce perso donne à l'utilisateur
    routine: list[Activity] = field(default_factory=list)
    relance_hours: float = 0  # relance après ce silence (0 = jamais)
    interests: list[str] = field(default_factory=list)  # sujets d'actus qu'il partage en relance

    @property
    def pfp(self) -> Path | None:
        return _find_pfp(self.path)

    def save(self, new_pfp: Path | None = None, remove_pfp: bool = False) -> None:
        self.path.mkdir(parents=True, exist_ok=True)
        lines = [
            f"name = {_toml_str(self.name)}",
            f"description = {_toml_str(self.description)}",
            f"model = {_toml_str(self.model)}",
            f"use_pseudo = {'true' if self.use_pseudo else 'false'}",
            f"nickname = {_toml_str(self.nickname)}",
            f"relance_hours = {self.relance_hours:g}",
            "interests = [" + ", ".join(_toml_str(i) for i in self.interests) + "]",
        ]
        for a in self.routine:
            lines += [
                "",
                "[[routine]]",
                f"name = {_toml_str(a.name)}",
                f"start = {_toml_str(a.start)}",
                f"end = {_toml_str(a.end)}",
                "days = [" + ", ".join(_toml_str(DAYS[d]) for d in sorted(a.days)) + "]",
            ]
        _write_atomic(self.path / "character.toml", "\n".join(lines) + "\n")
        _write_atomic(self.path / "soul.md", self.soul.strip() + "\n")
        if remove_pfp:
            _set_pfp(self.path, None)
        elif new_pfp is not None:
            _set_pfp(self.path, new_pfp)

    def delete(self) -> None:
        shutil.rmtree(self.path, ignore_errors=True)
        (CHATS_DIR / f"{self.id}.json").unlink(missing_ok=True)
        (STATE_DIR / f"{self.id}.json").unlink(missing_ok=True)
        shutil.rmtree(ATTACH_DIR / self.id, ignore_errors=True)


def _parse_routine(entries) -> list[Activity]:
    out = []
    for e in entries if isinstance(entries, list) else []:
        if not isinstance(e, dict):
            continue
        start, end = parse_time(e.get("start", "")), parse_time(e.get("end", ""))
        name = str(e.get("name") or "").strip()
        if not (name and start and end):
            print(f"[Routine] Entrée ignorée : {e}")
            continue
        days = [DAYS.index(d) for d in e.get("days", DAYS) if d in DAYS] or list(range(7))
        out.append(Activity(name, start, end, days))
    return out


def load_character(folder: Path) -> Character | None:
    soul_file = folder / "soul.md"
    if not soul_file.is_file():
        return None
    meta = {}
    meta_file = folder / "character.toml"
    if meta_file.is_file():
        try:
            meta = tomllib.loads(meta_file.read_text(encoding="utf-8"))
        except (tomllib.TOMLDecodeError, OSError) as e:
            print(f"[Personnage] {meta_file} illisible : {e}")
    try:
        relance = max(0.0, float(meta.get("relance_hours", 0)))
    except (TypeError, ValueError):
        relance = 0.0
    return Character(
        id=folder.name,
        name=str(meta.get("name") or folder.name),
        description=str(meta.get("description") or ""),
        model=str(meta.get("model") or DEFAULT_MODEL),
        soul=soul_file.read_text(encoding="utf-8"),
        path=folder,
        use_pseudo=bool(meta.get("use_pseudo", True)),
        nickname=str(meta.get("nickname") or ""),
        routine=_parse_routine(meta.get("routine", [])),
        relance_hours=relance,
        interests=[str(i).strip() for i in meta.get("interests", []) if str(i).strip()]
        if isinstance(meta.get("interests"), list) else [],
    )


def load_characters() -> list[Character]:
    if INSTALLED and not CHARACTERS_DIR.exists() and BUNDLED_CHARACTERS.is_dir():
        shutil.copytree(BUNDLED_CHARACTERS, CHARACTERS_DIR)  # premier lancement : persos fournis
    CHARACTERS_DIR.mkdir(parents=True, exist_ok=True)
    chars = [c for d in CHARACTERS_DIR.iterdir() if d.is_dir() and (c := load_character(d))]
    return sorted(chars, key=lambda c: c.name.casefold())


def new_character_id(name: str) -> str:
    slug = unicodedata.normalize("NFKD", name).encode("ascii", "ignore").decode()
    slug = re.sub(r"[^a-zA-Z0-9]+", "-", slug).strip("-").lower() or "perso"
    candidate, n = slug, 2
    while (CHARACTERS_DIR / candidate).exists():
        candidate, n = f"{slug}-{n}", n + 1
    return candidate


# ---------------------------------------------------------------- Historique et état


def _load_json(path: Path, default):
    if not path.is_file():
        return default
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as e:
        print(f"[Données] {path} illisible : {e}")
        return default


def load_history(char_id: str) -> list[dict]:
    data = _load_json(CHATS_DIR / f"{char_id}.json", [])
    msgs = [m for m in data if isinstance(m, dict) and m.get("role") in ("user", "model")
            and (m.get("text") or m.get("attachments"))]
    for m in msgs:
        m.setdefault("text", "")
        m.setdefault("id", uuid.uuid4().hex[:12])  # anciens historiques sans id
    return msgs


def save_history(char_id: str, messages: list[dict]) -> None:
    _write_atomic(CHATS_DIR / f"{char_id}.json", json.dumps(messages, ensure_ascii=False, indent=1))


def load_state(char_id: str) -> dict:
    """Non-lus, statut de la routine… (ce qui n'est pas un message)."""
    data = _load_json(STATE_DIR / f"{char_id}.json", {})
    return data if isinstance(data, dict) else {}


def save_state(char_id: str, state: dict) -> None:
    _write_atomic(STATE_DIR / f"{char_id}.json", json.dumps(state, ensure_ascii=False))


# ---------------------------------------------------------------- Pièces jointes


def import_attachment(char_id: str, source: Path) -> dict:
    """Copie un fichier dans les données de l'appli et renvoie sa description pour le message."""
    source = Path(source)
    folder = ATTACH_DIR / char_id
    folder.mkdir(parents=True, exist_ok=True)
    dest = folder / f"{uuid.uuid4().hex[:8]}_{source.name}"
    shutil.copyfile(source, dest)
    mime = mimetypes.guess_type(source.name)[0] or "application/octet-stream"
    return {"file": str(dest.relative_to(DATA_DIR)), "name": source.name, "mime": mime,
            "size": dest.stat().st_size}


def attachment_path(att: dict) -> Path:
    return DATA_DIR / att["file"]


def is_image(att: dict) -> bool:
    return att.get("mime", "").startswith("image/")


def attachment_label(att: dict) -> str:
    return "📷 Photo" if is_image(att) else f"📎 {att.get('name', 'Fichier')}"


def make_message(role: str, text: str) -> dict:
    return {"id": uuid.uuid4().hex[:12], "role": role, "text": text, "time": time.time()}


# ---------------------------------------------------------------- Profil


@dataclass
class Profile:
    name: str = ""
    background: bool = False  # rester actif quand on ferme la fenêtre
    sound: bool = True        # son à la réception d'un message

    @property
    def pfp(self) -> Path | None:
        return _find_pfp(DATA_DIR, "pfp")

    @property
    def display_name(self) -> str:
        return self.name or "Moi"

    def save(self, new_pfp: Path | None = None, remove_pfp: bool = False) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        _write_atomic(PROFILE_FILE, json.dumps({"name": self.name, "background": self.background, "sound": self.sound},
                                               ensure_ascii=False))
        if remove_pfp:
            _set_pfp(DATA_DIR, None)
        elif new_pfp is not None:
            _set_pfp(DATA_DIR, new_pfp)


def load_profile() -> Profile:
    data = _load_json(PROFILE_FILE, {})
    if not isinstance(data, dict):
        data = {}
    return Profile(name=str(data.get("name", "")), background=bool(data.get("background", False)),
                   sound=bool(data.get("sound", True)))


# ------------------------------------------------------------ clé API

def save_api_key(key: str) -> None:
    """Clé Gemini gardée dans les données de l'utilisateur (lisible par lui seul)."""
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    _write_atomic(SECRETS_FILE, f"GEMINI_API_KEY={key}\n")
    try:
        os.chmod(SECRETS_FILE, 0o600)
    except OSError:
        pass
    os.environ["GEMINI_API_KEY"] = key
