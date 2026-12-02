"""Application Adwaita : personnages, conversations, moteur de routines, notifications."""

import math
import sys
from pathlib import Path

import cairo
from gi.repository import Adw, Gdk, GdkPixbuf, Gio, GLib, Gtk

from .conversation import Conversation, split_lines
from .engine import Engine
from . import llm
from .store import CHARACTERS_DIR, DATA_DIR, ROOT, load_characters, load_profile
from .window import Window

APP_ID = "io.github.favabean.FavaBean"
WINDOWS = sys.platform == "win32"
SOUND = ROOT / "sounds" / ("notification.wav" if WINDOWS else "notification.mp3")


def round_icon(character) -> Path | None:
    """Photo du perso découpée en rond (128 px) pour les notifications."""
    pfp = character.pfp
    if not pfp:
        return None
    out = DATA_DIR / "cache" / f"notif-{character.id}.png"
    try:
        if out.exists() and out.stat().st_mtime >= pfp.stat().st_mtime:
            return out
        pb = GdkPixbuf.Pixbuf.new_from_file(str(pfp))
        side = min(pb.get_width(), pb.get_height())
        pb = pb.new_subpixbuf((pb.get_width() - side) // 2, (pb.get_height() - side) // 2, side, side)
        pb = pb.scale_simple(128, 128, GdkPixbuf.InterpType.BILINEAR)
        surface = cairo.ImageSurface(cairo.FORMAT_ARGB32, 128, 128)
        cr = cairo.Context(surface)
        cr.arc(64, 64, 64, 0, 2 * math.pi)
        cr.clip()
        Gdk.cairo_set_source_pixbuf(cr, pb, 0, 0)
        cr.paint()
        out.parent.mkdir(parents=True, exist_ok=True)
        surface.write_to_png(str(out))
        return out
    except Exception:  # noqa: BLE001 — format illisible : photo brute
        return pfp


def install_desktop_file() -> None:
    """GNOME n'affiche les notifications que des applis qui ont un fichier .desktop."""
    dest = Path(GLib.get_user_data_dir()) / "applications" / f"{APP_ID}.desktop"
    if dest.exists():
        return
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(f"""[Desktop Entry]
Type=Application
Name=Fava Bean
Comment=Discute avec tes personnages
Exec="{sys.executable}" "{ROOT / 'main.py'}"
Path={ROOT}
Icon={ROOT / 'data' / (APP_ID + '.svg')}
Terminal=false
Categories=Network;Chat;
StartupWMClass={APP_ID}
X-GNOME-UsesNotifications=true
""")


class FavaBeanApp(Adw.Application):
    def __init__(self):
        super().__init__(application_id=APP_ID, flags=Gio.ApplicationFlags.DEFAULT_FLAGS)
        self.profile = load_profile()
        self.characters = {}
        self.convs: dict[str, Conversation] = {}
        self.window: Window | None = None
        self.engine = Engine(self)
        self._sound = None
        self.connect("activate", self._on_activate)
        self.connect("startup", self._on_startup)

    # ------------------------------------------------------------ démarrage

    def _on_startup(self, *_):
        css = Gtk.CssProvider()
        css.load_from_path(str(Path(__file__).with_name("style.css")))
        Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), css,
                                                  Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        for name, cb, accels in (
            ("quit", lambda *_: self.quit(), ["<primary>q"]),
            ("about", self._about, []),
            ("open-characters", self._open_characters, []),
        ):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", cb)
            self.add_action(action)
            if accels:
                self.set_accels_for_action(f"app.{name}", accels)
        self.set_accels_for_action("win.new-character", ["<primary>n"])

        open_chat = Gio.SimpleAction.new("open-chat", GLib.VariantType.new("s"))
        open_chat.connect("activate", lambda _a, p: self._present(p.get_string()))
        self.add_action(open_chat)

        background = Gio.SimpleAction.new_stateful("background", None,
                                                   GLib.Variant.new_boolean(self.profile.background))
        background.connect("activate", self._toggle_background)
        self.add_action(background)

        sound = Gio.SimpleAction.new_stateful("sound", None, GLib.Variant.new_boolean(self.profile.sound))
        sound.connect("activate", self._toggle_sound)
        self.add_action(sound)

        try:
            if sys.platform.startswith("linux"):
                install_desktop_file()
        except OSError as e:
            print(f"[Notification] fichier .desktop : {e}")

        self.reload_characters()
        self.engine.start()

    def _on_activate(self, *_):
        self._present()

    def _present(self, char_id: str | None = None) -> None:
        if self.window is None:
            self.window = Window(self)
        self.window.set_visible(True)
        self.window.present()
        if char_id:
            self.window.open_chat(char_id)
        if not llm.has_api_key() and not getattr(self, "_asked_key", False):
            self._asked_key = True
            dialog = Adw.AlertDialog(heading="Clé API Gemini",
                                     body="Les personnages ont besoin d'une clé Gemini (gratuite) pour répondre.")
            dialog.add_response("later", "Plus tard")
            dialog.add_response("add", "Ajouter")
            dialog.set_response_appearance("add", Adw.ResponseAppearance.SUGGESTED)
            dialog.connect("response", lambda _d, r: r == "add" and self.window.activate_action("win.profile", None))
            dialog.present(self.window)

    # ------------------------------------------------------------ personnages

    def reload_characters(self) -> None:
        chars = {c.id: c for c in load_characters()}
        for cid in [cid for cid in self.convs if cid not in chars]:
            self.convs.pop(cid).close()
        for cid, c in chars.items():
            if cid in self.convs:
                self.convs[cid].set_character(c)
            else:
                self.convs[cid] = Conversation(self, c)
        self.characters = chars
        if self.window is not None:
            self.window.on_characters_changed()

    def is_viewing(self, char_id: str) -> bool:
        return self.window is not None and self.window.is_viewing(char_id)

    def notify_message(self, conv: Conversation, msg: dict) -> None:
        """Un perso écrit et on ne regarde pas sa conversation : son + notification
        (bandeau dans l'appli si elle est au premier plan, sinon notification du bureau)."""
        if self.is_viewing(conv.id):
            return
        self.play_sound()
        win = self.window
        if win is not None and win.get_visible() and (win.is_active() or WINDOWS):
            win.notify_in_app(conv, msg)
            return
        notif = Gio.Notification.new(conv.character.name)
        notif.set_body("\n".join(split_lines(msg["text"])[:4]))
        notif.set_category("im.received")
        icon = round_icon(conv.character)
        if icon:
            notif.set_icon(Gio.FileIcon.new(Gio.File.new_for_path(str(icon))))
        notif.set_default_action(Gio.Action.print_detailed_name("app.open-chat", GLib.Variant.new_string(conv.id)))
        self.send_notification(f"msg-{conv.id}", notif)

    def play_sound(self) -> None:
        if not self.profile.sound or not SOUND.exists():
            return
        if WINDOWS:
            import winsound

            winsound.PlaySound(str(SOUND), winsound.SND_FILENAME | winsound.SND_ASYNC)
            return
        if self._sound is None:
            self._sound = Gtk.MediaFile.new_for_filename(str(SOUND))
        self._sound.set_playing(False)
        self._sound.seek(0)
        self._sound.play()

    # ------------------------------------------------------------ actions

    def _toggle_background(self, action, _param):
        value = not action.get_state().get_boolean()
        action.set_state(GLib.Variant.new_boolean(value))
        self.profile.background = value
        self.profile.save()
        if self.window:
            self.window.toast(Adw.Toast(
                title="Fermer la fenêtre garde l'appli active (Ctrl+Q pour quitter)" if value
                else "Fermer la fenêtre quitte l'appli", timeout=4))

    def _toggle_sound(self, action, _param):
        value = not action.get_state().get_boolean()
        action.set_state(GLib.Variant.new_boolean(value))
        self.profile.sound = value
        self.profile.save()
        if value:
            self.play_sound()

    def _about(self, *_):
        Adw.AboutDialog(
            application_name="Fava Bean",
            application_icon=APP_ID,
            version="0.4.1",
            comments="Discute avec des personnages qui ont chacun leur soul et leur routine.",
        ).present(self.get_active_window())

    def _open_characters(self, *_):
        CHARACTERS_DIR.mkdir(exist_ok=True)
        Gtk.FileLauncher(file=Gio.File.new_for_path(str(CHARACTERS_DIR))).launch(
            self.get_active_window(), None, None)
