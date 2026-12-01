"""Fenêtre principale : liste des personnages à gauche, conversation à droite."""

import time

from gi.repository import Adw, Gio, Gtk, Pango

from .chat_view import ChatView
from .conversation import Conversation, preview_text
from .dialogs import CharacterDialog, ProfileDialog
from .store import Character, load_character, load_texture


def _short_time(ts: float) -> str:
    if not ts:
        return ""
    t, now = time.localtime(ts), time.localtime()
    days = (time.mktime(now[:3] + (0, 0, 0) + now[6:]) - time.mktime(t[:3] + (0, 0, 0) + t[6:])) / 86400
    if days < 1:
        return time.strftime("%H:%M", t)
    if days < 2:
        return "hier"
    if days < 7:
        return ("lun", "mar", "mer", "jeu", "ven", "sam", "dim")[t.tm_wday]
    return time.strftime("%d/%m", t)


class CharacterRow(Gtk.ListBoxRow):
    """Une ligne de la liste, façon iMessage : point bleu si non-lu, photo, nom, heure ›, aperçu."""

    def __init__(self, conv: Conversation, on_change):
        super().__init__()
        self.conv = conv
        self.char_id = conv.id
        box = Gtk.Box(spacing=8, margin_top=6, margin_bottom=6, margin_end=4)

        self.dot = Gtk.Box(valign=Gtk.Align.CENTER)
        self.dot.add_css_class("unread-dot")
        dot_slot = Gtk.Box(valign=Gtk.Align.CENTER)
        dot_slot.set_size_request(10, -1)
        dot_slot.append(self.dot)
        self.avatar = Adw.Avatar(size=44, show_initials=True, valign=Gtk.Align.CENTER)

        self.name = Gtk.Label(xalign=0, ellipsize=Pango.EllipsizeMode.END, hexpand=True)
        self.name.add_css_class("heading")
        self.time = Gtk.Label(xalign=1)
        self.time.add_css_class("caption")
        self.time.add_css_class("dim-label")
        chevron = Gtk.Image(icon_name="go-next-symbolic", pixel_size=10)
        chevron.add_css_class("dim-label")
        top = Gtk.Box(spacing=4)
        top.append(self.name)
        top.append(self.time)
        top.append(chevron)

        self.preview = Gtk.Label(xalign=0, yalign=0, wrap=True, wrap_mode=Pango.WrapMode.WORD_CHAR, lines=2,
                                 ellipsize=Pango.EllipsizeMode.END, hexpand=True)
        self.preview.set_size_request(-1, 34)
        self.preview.add_css_class("caption")
        self.preview.add_css_class("row-preview")

        texts = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, valign=Gtk.Align.CENTER, hexpand=True)
        texts.append(top)
        texts.append(self.preview)
        box.append(dot_slot)
        box.append(self.avatar)
        box.append(texts)
        self.set_child(box)

        def changed(*_):
            self.update()
            on_change(self)

        self._handlers = [conv.connect(sig, changed) for sig in
                          ("message-added", "message-changed", "messages-removed", "reset", "meta-changed")]
        self.update()

    def close(self) -> None:
        for h in self._handlers:
            self.conv.disconnect(h)
        self._handlers = []

    @property
    def sort_key(self) -> float:
        return self.conv.last_time()

    def update(self) -> None:
        c, conv = self.conv.character, self.conv
        self.avatar.set_text(c.name)
        self.avatar.set_custom_image(load_texture(c.pfp))
        self.name.set_label(c.name)
        self.time.set_label(_short_time(conv.last_time()))
        self.dot.set_opacity(1 if conv.unread else 0)
        if conv.typing:
            self.preview.set_label("écrit…")
            self.preview.add_css_class("typing-preview")
        else:
            self.preview.remove_css_class("typing-preview")
            self.preview.set_label(preview_text(conv.history[-1]) if conv.history else "")


class Window(Adw.ApplicationWindow):
    def __init__(self, app):
        super().__init__(application=app, title="Fava Bean", default_width=1100, default_height=760)
        self.set_size_request(360, 400)
        self.app = app
        self.rows: dict[str, CharacterRow] = {}
        self.views: dict[str, ChatView] = {}
        self.current: str | None = None

        for name, cb in (("new-character", self._new_character), ("profile", self._edit_profile)):
            a = Gio.SimpleAction.new(name, None)
            a.connect("activate", cb)
            self.add_action(a)

        # --- Barre latérale
        self.me_avatar = Adw.Avatar(size=26, show_initials=True)
        me_btn = Gtk.Button(child=self.me_avatar, tooltip_text="Mon profil", action_name="win.profile")
        me_btn.add_css_class("flat")
        me_btn.add_css_class("circular")
        menu = Gio.Menu()
        menu.append("Mon profil", "win.profile")
        menu.append("Actif en arrière-plan", "app.background")
        menu.append("Ouvrir le dossier des personnages", "app.open-characters")
        menu.append("À propos de Fava Bean", "app.about")
        menu.append("Quitter", "app.quit")
        side_header = Adw.HeaderBar(title_widget=Adw.WindowTitle(title="Fava Bean"))
        side_header.pack_start(me_btn)
        side_header.pack_end(Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu, tooltip_text="Menu"))
        side_header.pack_end(Gtk.Button(icon_name="document-edit-symbolic", tooltip_text="Nouveau personnage",
                                        action_name="win.new-character"))

        self.list = Gtk.ListBox(selection_mode=Gtk.SelectionMode.SINGLE)
        self.list.add_css_class("navigation-sidebar")
        self.list.connect("row-activated", lambda _l, row: self.open_chat(row.char_id))
        self.list.set_sort_func(self._sort)
        empty = Adw.StatusPage(title="Aucun personnage")
        empty.add_css_class("compact")
        self.list.set_placeholder(empty)
        side = Adw.ToolbarView(content=Gtk.ScrolledWindow(child=self.list, hscrollbar_policy=Gtk.PolicyType.NEVER))
        side.add_top_bar(side_header)

        # --- Contenu
        placeholder = Adw.StatusPage(icon_name="chat-message-new-symbolic")
        self.placeholder = Adw.ToolbarView(content=placeholder)
        self.placeholder.add_top_bar(Adw.HeaderBar(show_title=False))
        self.content = Adw.NavigationPage(title="Conversation", child=self.placeholder)

        self.split = Adw.NavigationSplitView(
            sidebar=Adw.NavigationPage(title="Fava Bean", child=side), content=self.content,
            min_sidebar_width=270, max_sidebar_width=350)
        self.split.connect("notify::show-content", lambda *_: self._mark_current_read())
        self.toasts = Adw.ToastOverlay(child=self.split)
        self.set_content(self.toasts)

        bp = Adw.Breakpoint.new(Adw.BreakpointCondition.parse("max-width: 640sp"))
        bp.add_setter(self.split, "collapsed", True)
        self.add_breakpoint(bp)

        self.connect("notify::is-active", lambda *_: self._mark_current_read())
        self.connect("close-request", self._on_close_request)
        self.refresh_profile()
        self.on_characters_changed()

    @property
    def profile(self):
        return self.app.profile

    def toast(self, toast: Adw.Toast) -> None:
        self.toasts.add_toast(toast)

    # ------------------------------------------------------------ liste

    @staticmethod
    def _sort(a: CharacterRow, b: CharacterRow) -> int:
        # Conversations les plus récentes en haut, puis ordre alphabétique
        if a.sort_key != b.sort_key:
            return -1 if a.sort_key > b.sort_key else 1
        an, bn = a.conv.character.name.casefold(), b.conv.character.name.casefold()
        return (an > bn) - (an < bn)

    def on_characters_changed(self) -> None:
        """Synchronise la liste et les vues avec app.convs."""
        convs = self.app.convs
        for cid in [cid for cid in self.rows if cid not in convs]:
            row = self.rows.pop(cid)
            row.close()
            row.conv.disconnect(row.error_handler)
            self.list.remove(row)
        for cid in [cid for cid in self.views if cid not in convs]:
            self._drop_view(cid)
        for cid, conv in convs.items():
            if cid not in self.rows:
                self.rows[cid] = row = CharacterRow(conv, self._on_row_changed)
                row.error_handler = conv.connect("error", self._on_conv_error)
                self.list.append(row)
            else:
                self.rows[cid].update()
            if cid in self.views:
                self.views[cid].refresh()
        self.list.invalidate_sort()
        if self.current in self.rows:
            self.list.select_row(self.rows[self.current])

    def _on_row_changed(self, row: CharacterRow) -> None:
        row.changed()  # re-trie cette ligne

    def _on_conv_error(self, conv: Conversation, message: str) -> None:
        toast = Adw.Toast(title=f"{conv.character.name} : erreur ({message})", button_label="Réessayer", timeout=8)
        toast.connect("button-clicked", lambda *_: conv.retry())
        self.toast(toast)

    # ------------------------------------------------------------ conversations

    def is_viewing(self, char_id: str) -> bool:
        return (self.get_visible() and self.is_active() and self.current == char_id
                and (not self.split.get_collapsed() or self.split.get_show_content()))

    def _mark_current_read(self) -> None:
        if self.current and self.is_viewing(self.current):
            self.app.convs[self.current].mark_read()

    def open_chat(self, char_id: str) -> None:
        conv = self.app.convs.get(char_id)
        if conv is None:
            return
        if char_id not in self.views:
            self.views[char_id] = ChatView(self, conv)
        view = self.views[char_id]
        self.current = char_id
        self.content.set_child(view)
        self.content.set_title(conv.character.name)
        self.list.select_row(self.rows.get(char_id))
        self.split.set_show_content(True)
        self._mark_current_read()
        view.focus_entry()

    def edit_character(self, character: Character) -> None:
        CharacterDialog(self, character, self._on_character_saved, self._on_character_deleted).present()

    def _new_character(self, *_):
        CharacterDialog(self, None, self._on_character_saved).present()

    def _on_character_saved(self, character: Character) -> None:
        fresh = load_character(character.path) or character
        self.app.reload_characters()
        self.open_chat(fresh.id)
        self.toast(Adw.Toast(title=f"{fresh.name} enregistré", timeout=2))

    def _on_character_deleted(self, character: Character) -> None:
        self.app.reload_characters()
        self.toast(Adw.Toast(title=f"{character.name} supprimé", timeout=3))

    def _drop_view(self, char_id: str) -> None:
        view = self.views.pop(char_id, None)
        if view is not None:
            view.close()
            if self.content.get_child() is view:
                self.current = None
                self.content.set_child(self.placeholder)
                self.content.set_title("Conversation")
                self.split.set_show_content(False)

    # ------------------------------------------------------------ profil, fermeture

    def _edit_profile(self, *_):
        ProfileDialog(self, self._on_profile_saved).present()

    def _on_profile_saved(self) -> None:
        self.refresh_profile()
        for view in self.views.values():
            view.refresh()

    def refresh_profile(self) -> None:
        self.me_avatar.set_text(self.profile.display_name)
        self.me_avatar.set_custom_image(load_texture(self.profile.pfp))

    def _on_close_request(self, *_):
        if self.profile.background:
            self.set_visible(False)  # l'appli continue : les persos peuvent encore écrire
            return True
        return False
