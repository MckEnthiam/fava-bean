"""Application Adwaita : personnages, conversations, moteur de routines, notifications."""

from pathlib import Path

from gi.repository import Adw, Gdk, Gio, GLib, Gtk

from .conversation import Conversation, split_lines
from .engine import Engine
from .store import CHARACTERS_DIR, load_characters, load_profile
from .window import Window

APP_ID = "io.github.favabean.FavaBean"


class FavaBeanApp(Adw.Application):
    def __init__(self):
        super().__init__(application_id=APP_ID, flags=Gio.ApplicationFlags.DEFAULT_FLAGS)
        self.profile = load_profile()
        self.characters = {}
        self.convs: dict[str, Conversation] = {}
        self.window: Window | None = None
        self.engine = Engine(self)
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
        """Notification du bureau quand un perso écrit et qu'on ne regarde pas sa conversation."""
        if self.is_viewing(conv.id):
            return
        notif = Gio.Notification.new(conv.character.name)
        notif.set_body("\n".join(split_lines(msg["text"])[:4]))
        if conv.character.pfp:
            notif.set_icon(Gio.FileIcon.new(Gio.File.new_for_path(str(conv.character.pfp))))
        notif.set_default_action(Gio.Action.print_detailed_name("app.open-chat", GLib.Variant.new_string(conv.id)))
        self.send_notification(f"msg-{conv.id}", notif)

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

    def _about(self, *_):
        Adw.AboutDialog(
            application_name="Fava Bean",
            application_icon="user-available-symbolic",
            version="0.3",
            comments="Discute avec des personnages qui ont chacun leur soul et leur routine.",
        ).present(self.get_active_window())

    def _open_characters(self, *_):
        CHARACTERS_DIR.mkdir(exist_ok=True)
        Gtk.FileLauncher(file=Gio.File.new_for_path(str(CHARACTERS_DIR))).launch(
            self.get_active_window(), None, None)
