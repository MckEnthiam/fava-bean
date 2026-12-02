"""Vue d'une conversation, façon iMessage.

Bulles groupées (queue sur la dernière), heure seulement entre deux moments éloignés,
« • • • » quand le perso écrit, « Distribué / Lu » sous ton dernier message, photos et
fichiers (bouton +, glisser-déposer, Ctrl+V d'une image). Maintenir une bulle appuyée
(ou clic droit) : répondre, copier, modifier, régénérer, revenir en arrière, supprimer.
"""

import math
import time
import uuid
from datetime import date, datetime, timedelta
from pathlib import Path

from gi.repository import Adw, Gdk, Gio, GLib, Graphene, Gtk, Pango

from . import routine as rt
from .conversation import Conversation, burst_delays, split_lines
from .llm import TAPBACKS
from .store import ATTACH_DIR, attachment_label, attachment_path, import_attachment, is_image, load_texture

CLUSTER_SECONDS = 90  # messages du même côté plus rapprochés que ça : même groupe de bulles
SEPARATOR_SECONDS = 15 * 60  # au-delà, on affiche l'heure entre les messages


def _label(text: str, *classes: str, **props) -> Gtk.Label:
    lbl = Gtk.Label(label=text, **props)
    for c in classes:
        lbl.add_css_class(c)
    return lbl


def _day_time(ts: float) -> str:
    t = datetime.fromtimestamp(ts)
    days = (date.today() - t.date()).days
    if days == 0:
        day = "Aujourd'hui"
    elif days == 1:
        day = "Hier"
    elif days < 7:
        day = rt.DAY_NAMES[t.weekday()].capitalize()
    else:
        day = f"{t.day} {rt.MONTHS[t.month - 1]}" + (f" {t.year}" if t.year != date.today().year else "")
    return f"{day} {t:%H:%M}"


def _size(n: int) -> str:
    for unit in ("o", "Ko", "Mo", "Go"):
        if n < 1024 or unit == "Go":
            return f"{n:.0f} {unit}" if unit == "o" else f"{n:.1f} {unit}"
        n /= 1024


def _elements(msg: dict) -> list[tuple[str, object]]:
    """Ce qui s'affiche d'un message, dans l'ordre : pièces jointes puis texte (ou lignes du perso)."""
    if msg["role"] == "model":
        return [("text", l) for l in split_lines(msg["text"])]
    out = [("att", a) for a in msg.get("attachments") or []]
    if msg["text"].strip() or not out:
        out.append(("text", msg["text"]))
    return out


def _element_text(kind: str, value) -> str:
    return attachment_label(value) if kind == "att" else value


class FixedPicture(Gtk.Picture):
    """Image affichée à une taille donnée (Gtk.Picture demande sinon la taille réelle du fichier)."""

    def __init__(self, paintable, width: int, height: int):
        super().__init__(paintable=paintable, content_fit=Gtk.ContentFit.COVER)
        self._size = (width, height)

    def do_measure(self, orientation, for_size):
        s = self._size[0] if orientation == Gtk.Orientation.HORIZONTAL else self._size[1]
        return s, s, -1, -1


def sidebar_button() -> Gtk.ToggleButton:
    return Gtk.ToggleButton(icon_name="sidebar-show-symbolic", tooltip_text="Discussions (F9)",
                            action_name="win.toggle-sidebar")


def _open_file(widget: Gtk.Widget, path: Path) -> None:
    Gtk.FileLauncher(file=Gio.File.new_for_path(str(path))).launch(widget.get_root(), None, None)


class ChatView(Adw.Bin):
    def __init__(self, window, conv: Conversation):
        super().__init__()
        self.window = window
        self.conv = conv
        self._editing: str | None = None
        self._rows: dict[str, Adw.Bin] = {}
        self._bubbles: dict[tuple[str, int], Gtk.Widget] = {}
        self._receipt_id: str | None = None
        self._reply_to: dict | None = None
        self._pending: list[Path] = []

        actions = Gio.SimpleActionGroup()
        for name, cb, param in (
            ("edit", lambda *_: self.window.edit_character(self.conv.character), None),
            ("clear", self._on_clear, None),
            ("regen", lambda *_: self.conv.regenerate(), None),
            ("prev-version", lambda *_: self.conv.swipe(-1), None),
            ("next-version", lambda *_: self.conv.swipe(1), None),
            ("reply", self._on_reply, "s"),
            ("copy", self._on_copy, "s"),
            ("open", self._on_open, "s"),
            ("edit-msg", self._on_edit_msg, "s"),
            ("rewind", self._on_rewind, "s"),
            ("delete-msg", self._on_delete_msg, "s"),
            ("react", self._on_react, "s"),
        ):
            a = Gio.SimpleAction.new(name, GLib.VariantType.new(param) if param else None)
            a.connect("activate", cb)
            actions.add_action(a)
        self.insert_action_group("chat", actions)

        # --- En-tête : photo + nom (+ statut s'il écrit ou est absent) ; clic = routine
        self.header_avatar = Adw.Avatar(size=32, show_initials=True)
        self.header_name = _label("", "heading", xalign=0)
        self.header_status = _label("", "caption", "soft", xalign=0)
        names = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, valign=Gtk.Align.CENTER)
        names.append(self.header_name)
        names.append(self.header_status)
        title_box = Gtk.Box(spacing=10)
        title_box.append(self.header_avatar)
        title_box.append(names)
        self.routine_pop = Gtk.Popover()
        self.routine_pop.connect("show", lambda *_: self._fill_routine_popover())
        title_btn = Gtk.MenuButton(child=title_box, popover=self.routine_pop)
        title_btn.add_css_class("flat")
        menu = Gio.Menu()
        menu.append("Modifier le personnage", "chat.edit")
        menu.append("Effacer la conversation", "chat.clear")
        header = Adw.HeaderBar(title_widget=title_btn)
        header.pack_start(sidebar_button())
        header.pack_end(Gtk.MenuButton(icon_name="help-about-symbolic", menu_model=menu))

        # --- Messages + bulle « • • • »
        self.messages = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        self.messages.add_css_class("chat-messages")
        dots = _label("•  •  •", "bubble", "bubble-them", "typing-dots", halign=Gtk.Align.START)
        self.typing = Gtk.Revealer(child=dots, transition_type=Gtk.RevealerTransitionType.SLIDE_UP)
        self.typing.add_css_class("typing-row")
        column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        column.append(self.messages)
        column.append(self.typing)
        clamp = Adw.Clamp(maximum_size=760, tightening_threshold=560, child=column)
        self.scroller = Gtk.ScrolledWindow(child=clamp, vexpand=True, hscrollbar_policy=Gtk.PolicyType.NEVER)
        self._stick = True
        vadj = self.scroller.get_vadjustment()
        vadj.connect("value-changed", self._on_scrolled)
        vadj.connect("notify::upper", self._on_content_grew)

        # --- Barre « Réponse à … »
        self.reply_title = _label("", "caption-heading", "reply-title", xalign=0)
        self.reply_text = _label("", "bubble", "bubble-quote", xalign=0, ellipsize=Pango.EllipsizeMode.END,
                                 halign=Gtk.Align.START, margin_top=3)
        reply_texts = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, hexpand=True, margin_start=4)
        reply_texts.append(self.reply_title)
        reply_texts.append(self.reply_text)
        reply_close = Gtk.Button(icon_name="window-close-symbolic", valign=Gtk.Align.CENTER)
        reply_close.add_css_class("flat")
        reply_close.add_css_class("circular")
        reply_close.connect("clicked", lambda *_: self._set_reply(None))
        reply_box = Gtk.Box(spacing=8)
        reply_box.add_css_class("reply-bar")
        reply_box.append(reply_texts)
        reply_box.append(reply_close)
        self.reply_revealer = Gtk.Revealer(child=reply_box, transition_type=Gtk.RevealerTransitionType.SLIDE_UP)

        # --- Pièces jointes en attente
        self.tray = Gtk.Box(spacing=8)
        self.tray_revealer = Gtk.Revealer(child=self.tray, transition_type=Gtk.RevealerTransitionType.SLIDE_UP)

        # --- Saisie : [+] ( Message        ⬆ )
        attach = Gtk.Button(icon_name="list-add-symbolic", valign=Gtk.Align.CENTER, tooltip_text="Photo ou fichier")
        attach.add_css_class("circular")
        attach.add_css_class("attach-button")
        attach.connect("clicked", lambda *_: self._choose_files())
        self.entry = Gtk.Entry(hexpand=True, placeholder_text="Message", has_frame=False)
        self.entry.connect("activate", lambda *_: self._send())
        self.entry.set_text(conv.draft)
        self.entry.connect("changed", lambda *_: (self._update_send(), self.conv.set_draft(self.entry.get_text())))
        keys = Gtk.EventControllerKey(propagation_phase=Gtk.PropagationPhase.CAPTURE)
        keys.connect("key-pressed", self._on_entry_key)
        self.entry.add_controller(keys)
        self.send_btn = Gtk.Button(icon_name="go-up-symbolic", valign=Gtk.Align.CENTER, visible=False)
        self.send_btn.add_css_class("circular")
        self.send_btn.add_css_class("send-button")
        self.send_btn.connect("clicked", lambda *_: self._send())
        pill = Gtk.Box(hexpand=True)
        pill.add_css_class("compose-pill")
        pill.append(self.entry)
        pill.append(self.send_btn)
        input_row = Gtk.Box(spacing=8)
        input_row.append(attach)
        input_row.append(pill)
        bottom = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        bottom.add_css_class("chat-input")
        bottom.append(self.reply_revealer)
        bottom.append(self.tray_revealer)
        bottom.append(input_row)

        toolbar = Adw.ToolbarView(content=self.scroller)
        toolbar.add_top_bar(header)
        toolbar.add_bottom_bar(Adw.Clamp(maximum_size=760, tightening_threshold=560, child=bottom))
        self.set_child(toolbar)

        drop = Gtk.DropTarget.new(Gdk.FileList, Gdk.DragAction.COPY)
        drop.connect("drop", lambda _t, value, _x, _y: self._add_pending(
            [Path(f.get_path()) for f in value.get_files() if f.get_path()]) or True)
        self.add_controller(drop)

        self._handlers = [
            conv.connect("message-added", self._on_added),
            conv.connect("message-changed", lambda _c, mid: self._render(mid) or self._update_receipt()),
            conv.connect("messages-removed", self._on_removed),
            conv.connect("reset", lambda *_: self._rebuild()),
            conv.connect("meta-changed", lambda *_: self._update_header()),
        ]
        self._rebuild()

    def close(self) -> None:
        for h in self._handlers:
            self.conv.disconnect(h)
        self._handlers = []

    @property
    def character(self):
        return self.conv.character

    # ================================================================ en-tête

    def refresh(self) -> None:
        self._rebuild()

    def _update_header(self) -> None:
        c, conv = self.character, self.conv
        self.header_avatar.set_text(c.name)
        self.header_avatar.set_custom_image(load_texture(c.pfp))
        self.header_name.set_label(c.name)
        status = conv.status_text()
        self.header_status.set_label(status)
        self.header_status.set_visible(status != "en ligne")
        self.typing.set_reveal_child(conv.typing)

    def _fill_routine_popover(self) -> None:
        c = self.character
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, margin_top=10, margin_bottom=10,
                      margin_start=12, margin_end=12)
        box.set_size_request(280, -1)
        box.append(_label("Routine", "heading", xalign=0))
        cur = self.conv.activity()
        if not c.routine:
            box.append(_label("Toujours disponible", "soft", xalign=0))
        grid = Gtk.Grid(column_spacing=12, row_spacing=4)
        for r, a in enumerate(c.routine):
            cells = (_label(a.hours_label, "numeric", xalign=0), _label(a.name, xalign=0, hexpand=True, wrap=True),
                     _label(a.days_label, "soft", "caption", xalign=1))
            for col, w in enumerate(cells):
                if cur is not None and cur[0] is a:
                    w.add_css_class("routine-now")
                grid.attach(w, col, r, 1, 1)
        box.append(grid)
        edit = Gtk.Button(label="Modifier", halign=Gtk.Align.END)
        edit.add_css_class("flat")

        def on_edit(*_):
            self.routine_pop.popdown()
            self.window.edit_character(c)

        edit.connect("clicked", on_edit)
        box.append(edit)
        self.routine_pop.set_child(box)

    # ================================================================ messages

    def _rebuild(self) -> None:
        self._update_header()
        self._release_focus(self.messages)
        while (child := self.messages.get_first_child()) is not None:
            self.messages.remove(child)
        self._rows.clear()
        self._bubbles.clear()

        c = self.character
        self._intro = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, margin_top=48, margin_bottom=24)
        big = Adw.Avatar(size=80, text=c.name, show_initials=True, halign=Gtk.Align.CENTER)
        big.set_custom_image(load_texture(c.pfp))
        self._intro.append(big)
        self._intro.append(_label(c.name, "title-3"))
        self.messages.append(self._intro)
        self._intro.set_visible(not self.conv.history)

        self._receipt_id = self._last_user_id()
        for msg in self.conv.history:
            self._append_row(msg["id"])
        self._stick = True

    def _last_user_id(self) -> str | None:
        return next((m["id"] for m in reversed(self.conv.history) if m["role"] == "user"), None)

    def _update_receipt(self) -> None:
        new = self._last_user_id()
        if new != self._receipt_id:
            old, self._receipt_id = self._receipt_id, new
            for mid in (old, new):
                if mid:
                    self._render(mid)

    def _append_row(self, mid: str, animate: bool = False) -> None:
        bin_ = Adw.Bin()
        self._rows[mid] = bin_
        self.messages.append(bin_)
        self._render(mid, animate)

    def _render(self, mid: str | None, animate: bool = False) -> None:
        i = self.conv.index(mid) if mid else None
        bin_ = self._rows.get(mid)
        if i is None or bin_ is None:
            return
        history = self.conv.history
        msg = history[i]
        prev = history[i - 1] if i > 0 else None
        nxt = history[i + 1] if i + 1 < len(history) else None
        is_me = msg["role"] == "user"
        align = Gtk.Align.END if is_me else Gtk.Align.START
        t = msg.get("time", time.time())
        for key in [k for k in self._bubbles if k[0] == mid]:
            del self._bubbles[key]

        outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        new_moment = prev is None or t - prev.get("time", t) > SEPARATOR_SECONDS
        if new_moment:
            outer.append(_label(_day_time(t), "caption", "soft", "time-separator"))
        elif prev["role"] != msg["role"] or t - prev.get("time", t) > CLUSTER_SECONDS:
            outer.set_margin_top(10)
        ends_cluster = (nxt is None or nxt["role"] != msg["role"]
                        or nxt.get("time", t) - t > CLUSTER_SECONDS)

        column = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, halign=align)
        bubbles = []
        if self._editing == mid:
            if msg.get("reply_to"):
                column.append(self._quote(msg["reply_to"]))
            column.append(self._editor(msg))
        else:
            replies = self._reply_counts(mid)
            elements = _elements(msg)
            for n, (kind, value) in enumerate(elements):
                w = self._attachment(value, align) if kind == "att" else _label(
                    value, "bubble", "bubble-me" if is_me else "bubble-them", wrap=True,
                    wrap_mode=Pango.WrapMode.WORD_CHAR, xalign=0, max_width_chars=44, halign=align)
                if kind == "text" and n == len(elements) - 1 and ends_cluster:
                    w.add_css_class("tail")
                self._attach_menu(w, mid, n)
                if self._reply_to and (self._reply_to["id"], self._reply_to["line"]) != (mid, n):
                    w.add_css_class("dimmed")
                shown = self._with_reactions(w, (msg.get("reactions") or {}).get(str(n)), is_me, align)
                column.append(self._threaded(msg["reply_to"], shown) if n == 0 and msg.get("reply_to") else shown)
                bubbles.append(w)
                self._bubbles[(mid, n)] = w
                if n in replies:
                    column.append(self._reply_link(replies[n], align))
            if msg.get("edited"):
                column.append(_label("Modifié", "caption", "edited-label", halign=align))
        if is_me and mid == self._receipt_id:
            read_at = msg.get("read_at")
            column.append(_label(f"Lu à {datetime.fromtimestamp(read_at):%H:%M}" if read_at
                                 else ("Lu" if msg.get("read") else "Distribué"),
                                 "caption", "soft", "receipt", halign=Gtk.Align.END))
        outer.append(column)

        if bin_.get_child() is not None:
            self._release_focus(bin_.get_child())
        bin_.set_child(outer)

        if animate and len(bubbles) > 1:
            for b in bubbles[1:]:
                b.set_visible(False)
            self._reveal(bubbles[1:], burst_delays([getattr(b, "get_label", lambda: "")() for b in bubbles]))

    @staticmethod
    def _with_reactions(bubble: Gtk.Widget, reactions: dict | None, is_me: bool, align: Gtk.Align) -> Gtk.Widget:
        """Tapbacks en pastille sur le coin haut de la bulle (côté opposé à l'expéditeur, comme iMessage)."""
        if not reactions:
            return bubble
        overlay = Gtk.Overlay(child=bubble, halign=align)
        bubble.set_margin_top(14)
        (bubble.set_margin_start if is_me else bubble.set_margin_end)(20)
        badges = Gtk.Box(spacing=2, halign=Gtk.Align.START if is_me else Gtk.Align.END, valign=Gtk.Align.START)
        for who in ("user", "model"):
            if emoji := reactions.get(who):
                b = _label(emoji, "tapback", "tapback-me" if who == "user" else "tapback-them",
                           tooltip_text="Toi" if who == "user" else None)
                badges.append(b)
        overlay.add_overlay(badges)
        overlay.set_measure_overlay(badges, True)
        return overlay

    def _reveal(self, bubbles: list[Gtk.Widget], delays: list[int]) -> None:
        if not bubbles:
            return

        def show():
            bubbles[0].set_visible(True)
            self._reveal(bubbles[1:], delays[1:])
            return GLib.SOURCE_REMOVE

        GLib.timeout_add(delays[0], show)

    def _attachment(self, att: dict, align: Gtk.Align) -> Gtk.Widget:
        path = attachment_path(att)
        texture = load_texture(path) if is_image(att) else None
        if texture is not None:
            w, h = texture.get_width(), texture.get_height()
            scale = min(260 / w, 300 / h, 1)
            pic = FixedPicture(texture, max(60, int(w * scale)), max(60, int(h * scale)))
            box = Gtk.Box(halign=align, overflow=Gtk.Overflow.HIDDEN)
            box.add_css_class("attach-image")
            box.append(pic)
        else:
            mime = att.get("mime", "")
            icon = Gtk.Image(gicon=Gio.content_type_get_symbolic_icon(Gio.content_type_from_mime_type(mime) or mime),
                             pixel_size=24)
            texts = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
            texts.append(_label(att.get("name", "Fichier"), xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE,
                                max_width_chars=28))
            texts.append(_label(_size(att.get("size", 0)) if path.exists() else "Introuvable",
                                "caption", "soft", xalign=0))
            box = Gtk.Box(spacing=10, halign=align)
            box.add_css_class("bubble")
            box.add_css_class("bubble-them")
            box.add_css_class("attach-file")
            box.append(icon)
            box.append(texts)
        box.set_cursor_from_name("pointer")
        click = Gtk.GestureClick()
        click.connect("released", lambda *_: path.exists() and _open_file(self, path))
        box.add_controller(click)
        return box

    # --- Réponses façon iMessage

    def _quote(self, reply_to: dict) -> Gtk.Widget:
        own = reply_to.get("role") == "user"
        quote = _label(reply_to.get("text", ""), "bubble", "bubble-quote", "bubble-me" if own else "bubble-them",
                       wrap=True, wrap_mode=Pango.WrapMode.WORD_CHAR, lines=3, ellipsize=Pango.EllipsizeMode.END,
                       xalign=0, max_width_chars=36, halign=Gtk.Align.END if own else Gtk.Align.START)
        click = Gtk.GestureClick()
        click.connect("released", lambda *_: self._jump_to(reply_to.get("id"), reply_to.get("line", 0)))
        quote.add_controller(click)
        quote.set_cursor_from_name("pointer")
        return quote

    def _threaded(self, reply_to: dict, bubble: Gtk.Widget) -> Gtk.Widget:
        own = reply_to.get("role") == "user"
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        box.append(self._quote(reply_to))
        line = Gtk.DrawingArea(hexpand=not own)
        line.set_size_request(22 if own else 32, -1)
        line.set_draw_func(self._draw_thread, own)
        row = Gtk.Box(halign=Gtk.Align.END if own else Gtk.Align.FILL)
        bubble.set_halign(Gtk.Align.END)
        for w in ((bubble, line) if own else (line, bubble)):
            row.append(w)
        box.append(row)
        return box

    @staticmethod
    def _draw_thread(area, cr, width, height, mirror) -> None:
        color = area.get_color()
        cr.set_source_rgba(color.red, color.green, color.blue, 0.3)
        cr.set_line_width(2)
        mid = height / 2
        r = max(1.0, min(10.0, mid - 1))
        if mirror:
            x0 = width - 8
            cr.move_to(x0, 0)
            cr.line_to(x0, mid - r)
            cr.arc(x0 - r, mid - r, r, 0, math.pi / 2)
            cr.line_to(2, mid)
        else:
            x0 = 14
            cr.move_to(x0, 0)
            cr.line_to(x0, mid - r)
            cr.arc_negative(x0 + r, mid - r, r, math.pi, math.pi / 2)
            cr.line_to(width - 2, mid)
        cr.stroke()

    def _reply_counts(self, mid: str) -> dict[int, list[str]]:
        out: dict[int, list[str]] = {}
        for m in self.conv.history:
            rt_ = m.get("reply_to")
            if rt_ and rt_.get("id") == mid:
                out.setdefault(rt_.get("line", 0), []).append(m["id"])
        return out

    def _reply_link(self, reply_ids: list[str], align: Gtk.Align) -> Gtk.Widget:
        n = len(reply_ids)
        btn = Gtk.Button(label=f"{n} réponse{'s' if n > 1 else ''}", halign=align)
        btn.add_css_class("flat")
        btn.add_css_class("reply-count")
        btn.connect("clicked", lambda *_: self._jump_to(reply_ids[-1], 0))
        return btn

    def _jump_to(self, mid: str | None, line: int) -> None:
        bubble = self._bubbles.get((mid, line)) or self._bubbles.get((mid, 0))
        if bubble is None:
            self.window.toast(Adw.Toast(title="Message supprimé", timeout=2))
            return
        ok, point = bubble.compute_point(self.messages, Graphene.Point())
        if ok:
            self._stick = False
            self.scroller.get_vadjustment().set_value(max(0, point.y - 120))
        bubble.add_css_class("flash")
        GLib.timeout_add(1200, lambda: bubble.remove_css_class("flash") or False)

    # --- Menu d'une bulle

    def _attach_menu(self, bubble: Gtk.Widget, mid: str, line: int) -> None:
        hold = Gtk.GestureLongPress()
        hold.connect("begin", lambda *_: bubble.add_css_class("holding"))
        hold.connect("end", lambda *_: bubble.remove_css_class("holding"))
        hold.connect("pressed", lambda _g, x, y: self._popup_menu(bubble, mid, line, x, y))
        bubble.add_controller(hold)
        right_click = Gtk.GestureClick(button=Gdk.BUTTON_SECONDARY)
        right_click.connect("pressed", lambda _g, _n, x, y: self._popup_menu(bubble, mid, line, x, y))
        bubble.add_controller(right_click)

    def _popup_menu(self, bubble: Gtk.Widget, mid: str, line: int, x: float, y: float) -> None:
        bubble.remove_css_class("holding")
        i = self.conv.index(mid)
        if i is None or self._editing == mid:
            return
        pop = Gtk.PopoverMenu.new_from_model(self._menu(i, line))
        pop.set_parent(bubble)
        rect = Gdk.Rectangle()
        rect.x, rect.y, rect.width, rect.height = int(x), int(y), 1, 1
        pop.set_pointing_to(rect)
        pop.connect("closed", lambda p: GLib.idle_add(lambda: p.get_parent() and p.unparent() and False))
        pop.popup()

    def _menu(self, i: int, line: int) -> Gio.Menu:
        history = self.conv.history
        msg = history[i]
        is_last = i == len(history) - 1
        elements = _elements(msg)
        kind = elements[min(line, len(elements) - 1)][0]

        def item(label, action, target):
            it = Gio.MenuItem.new(label, None)
            it.set_action_and_target_value(action, GLib.Variant.new_string(target))
            return it

        bubble_target = f"{msg['id']}|{line}"
        tapbacks = Gio.Menu()
        for emoji in TAPBACKS:
            tapbacks.append_item(item(emoji, "chat.react", f"{bubble_target}|{emoji}"))
        tapback_section = Gio.MenuItem.new_section(None, tapbacks)
        tapback_section.set_attribute_value("display-hint", GLib.Variant.new_string("horizontal-buttons"))
        main = Gio.Menu()
        main.append_item(item("Répondre", "chat.reply", bubble_target))
        if kind == "att":
            main.append_item(item("Ouvrir", "chat.open", bubble_target))
        main.append_item(item("Copier", "chat.copy", bubble_target))
        if kind == "text":
            main.append_item(item("Modifier", "chat.edit-msg", msg["id"]))
        if msg["role"] == "model" and is_last:
            main.append("Régénérer", "chat.regen")
            alts, sel = msg.get("alts") or [msg["text"]], msg.get("sel", 0)
            if len(alts) > 1:
                versions = Gio.Menu()
                if sel > 0:
                    versions.append(f"Version précédente ({sel}/{len(alts)})", "chat.prev-version")
                if sel < len(alts) - 1:
                    versions.append(f"Version suivante ({sel + 2}/{len(alts)})", "chat.next-version")
                main.append_section(None, versions)
        if not is_last:
            main.append_item(item("Revenir à ce message", "chat.rewind", msg["id"]))
        danger = Gio.Menu()
        danger.append_item(item("Supprimer", "chat.delete-msg", msg["id"]))
        menu = Gio.Menu()
        menu.append_item(tapback_section)
        menu.append_section(None, main)
        menu.append_section(None, danger)
        return menu

    def _editor(self, msg: dict) -> Gtk.Widget:
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        view = Gtk.TextView(wrap_mode=Gtk.WrapMode.WORD_CHAR, top_margin=8, bottom_margin=8,
                            left_margin=10, right_margin=10, accepts_tab=False)
        view.get_buffer().set_text(msg["text"])
        frame = Gtk.Frame(child=view)
        frame.add_css_class("msg-editor")
        frame.set_size_request(360, -1)
        box.append(frame)

        def text():
            buf = view.get_buffer()
            return buf.get_text(buf.get_start_iter(), buf.get_end_iter(), False).strip()

        def save(resend=False):
            self._editing = None
            self.conv.edit(msg["id"], text(), resend=resend)
            self._render(msg["id"])

        buttons = Gtk.Box(spacing=6, halign=Gtk.Align.END)
        cancel = Gtk.Button(label="Annuler")
        cancel.connect("clicked", lambda *_: self._stop_editing())
        buttons.append(cancel)
        if msg["role"] == "user":
            resend = Gtk.Button(label="Renvoyer")
            resend.connect("clicked", lambda *_: save(resend=True))
            buttons.append(resend)
        ok = Gtk.Button(label="OK")
        ok.add_css_class("suggested-action")
        ok.connect("clicked", lambda *_: save())
        buttons.append(ok)
        box.append(buttons)

        keys = Gtk.EventControllerKey()

        def on_key(_c, keyval, _code, state):
            if keyval == Gdk.KEY_Escape:
                self._stop_editing()
                return True
            if keyval in (Gdk.KEY_Return, Gdk.KEY_KP_Enter) and state & Gdk.ModifierType.CONTROL_MASK:
                save()
                return True
            return False

        keys.connect("key-pressed", on_key)
        view.add_controller(keys)
        GLib.idle_add(lambda: view.grab_focus() and False)
        return box

    def _on_scrolled(self, adj) -> None:
        self._stick = adj.get_value() >= adj.get_upper() - adj.get_page_size() - 60

    def _on_content_grew(self, adj, _pspec) -> None:
        if self._stick:
            adj.set_value(adj.get_upper() - adj.get_page_size())

    # ================================================================ signaux de la conversation

    def _on_added(self, _conv, mid: str, animate: bool) -> None:
        msg = self.conv.get(mid)
        if msg and msg["role"] == "user":
            self._stick = True
        self._intro.set_visible(False)
        self._append_row(mid, animate)
        if msg and msg.get("reply_to"):
            self._render(msg["reply_to"].get("id"))
        if len(self.conv.history) >= 2:  # l'avant-dernier : queue de bulle, options de fin…
            self._render(self.conv.history[-2]["id"])
        self._update_receipt()

    def _on_removed(self, _conv, ids) -> None:
        for mid in ids:
            if mid == self._editing:
                self._editing = None
            if self._reply_to and self._reply_to["id"] == mid:
                self._set_reply(None)
            bin_ = self._rows.pop(mid, None)
            if bin_ is not None:
                self._release_focus(bin_)
                self.messages.remove(bin_)
        for m in self.conv.history:
            self._render(m["id"])
        self._intro.set_visible(not self.conv.history)
        self._update_receipt()

    def _release_focus(self, widget: Gtk.Widget) -> None:
        root = self.get_root()
        focus = root.get_focus() if root else None
        if focus is not None and (focus is widget or focus.is_ancestor(widget)):
            self.entry.grab_focus()

    # ================================================================ saisie, pièces jointes

    def focus_entry(self) -> None:
        self.entry.grab_focus()

    def _update_send(self) -> None:
        self.send_btn.set_visible(bool(self.entry.get_text().strip() or self._pending))

    def _choose_files(self) -> None:
        dialog = Gtk.FileDialog(title="Envoyer")

        def done(d, result):
            try:
                files = d.open_multiple_finish(result)
            except GLib.Error:
                return
            self._add_pending([Path(f.get_path()) for f in files if f.get_path()])

        dialog.open_multiple(self.get_root(), None, done)

    def _add_pending(self, paths: list[Path]) -> None:
        for p in paths:
            if p.is_file() and p not in self._pending:
                self._pending.append(p)
        self._refresh_tray()
        self.entry.grab_focus()

    def _refresh_tray(self) -> None:
        while (child := self.tray.get_first_child()) is not None:
            self.tray.remove(child)
        for p in self._pending:
            texture = load_texture(p) if (Gio.content_type_guess(p.name, None)[0] or "").startswith("image/") else None
            if texture is not None:
                pic = FixedPicture(texture, 64, 64)
                thumb = Gtk.Box(overflow=Gtk.Overflow.HIDDEN, valign=Gtk.Align.END)
                thumb.add_css_class("tray-thumb")
                thumb.append(pic)
            else:
                thumb = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, valign=Gtk.Align.END)
                thumb.add_css_class("tray-file")
                thumb.append(Gtk.Image(icon_name="text-x-generic-symbolic", pixel_size=20))
                thumb.append(_label(p.name, "caption", ellipsize=Pango.EllipsizeMode.MIDDLE, max_width_chars=10))
            remove = Gtk.Button(icon_name="window-close-symbolic", halign=Gtk.Align.END, valign=Gtk.Align.START)
            remove.add_css_class("circular")
            remove.add_css_class("osd")
            remove.add_css_class("tray-remove")
            remove.connect("clicked", lambda _b, p=p: (self._pending.remove(p), self._refresh_tray()))
            item = Gtk.Overlay(child=thumb)
            item.add_overlay(remove)
            self.tray.append(item)
        self.tray_revealer.set_reveal_child(bool(self._pending))
        self._update_send()

    def _on_entry_key(self, _c, keyval, _code, state) -> bool:
        if keyval == Gdk.KEY_Escape and self._reply_to is not None:
            self._set_reply(None)
            return True
        if keyval in (Gdk.KEY_v, Gdk.KEY_V) and state & Gdk.ModifierType.CONTROL_MASK:
            return self._paste_files()
        return False

    def _paste_files(self) -> bool:
        """Ctrl+V : une image ou des fichiers copiés deviennent des pièces jointes."""
        clip = self.get_clipboard()
        formats = clip.get_formats()
        if formats.contain_gtype(Gdk.FileList):
            def got_files(c, res):
                try:
                    files = c.read_value_finish(res).get_files()
                except GLib.Error:
                    return
                self._add_pending([Path(f.get_path()) for f in files if f.get_path()])

            clip.read_value_async(Gdk.FileList, GLib.PRIORITY_DEFAULT, None, got_files)
            return True
        if formats.contain_gtype(Gdk.Texture) and not formats.contain_mime_type("text/plain"):
            def got_texture(c, res):
                try:
                    texture = c.read_texture_finish(res)
                except GLib.Error:
                    return
                folder = ATTACH_DIR / "_presse-papiers"
                folder.mkdir(parents=True, exist_ok=True)
                path = folder / f"image-{uuid.uuid4().hex[:6]}.png"
                texture.save_to_png(str(path))
                self._add_pending([path])

            clip.read_texture_async(None, got_texture)
            return True
        return False

    def _send(self) -> None:
        text = self.entry.get_text().strip()
        if not text and not self._pending:
            return
        try:
            atts = [import_attachment(self.conv.id, p) for p in self._pending]
        except OSError as e:
            self.window.toast(Adw.Toast(title=f"Envoi impossible : {e}"))
            return
        self.entry.set_text("")
        self._pending = []
        self._refresh_tray()
        reply_to = self._reply_to
        self._set_reply(None)
        self.conv.send(text, reply_to, atts)

    # ================================================================ actions

    def _parse_bubble(self, param) -> tuple[dict, int, str, object] | None:
        mid, _, line = param.get_string().partition("|")
        msg = self.conv.get(mid)
        if msg is None:
            return None
        elements = _elements(msg)
        line = min(int(line or 0), len(elements) - 1)
        kind, value = elements[line]
        return msg, line, _element_text(kind, value), value if kind == "att" else None

    def _set_reply(self, reply_to: dict | None) -> None:
        self._reply_to = reply_to
        target = (reply_to["id"], reply_to["line"]) if reply_to else None
        for key, bubble in self._bubbles.items():
            (bubble.add_css_class if target and key != target else bubble.remove_css_class)("dimmed")
        if reply_to:
            own = reply_to["role"] == "user"
            self.reply_title.set_label(f"Réponse à {'toi-même' if own else self.character.name}")
            self.reply_text.set_label(reply_to["text"])
            for cls, on in (("bubble-me", own), ("bubble-them", not own)):
                (self.reply_text.add_css_class if on else self.reply_text.remove_css_class)(cls)
            self.entry.grab_focus()
        self.reply_revealer.set_reveal_child(reply_to is not None)

    def _on_reply(self, _action, param) -> None:
        if parsed := self._parse_bubble(param):
            msg, line, text, _att = parsed
            self._set_reply({"id": msg["id"], "line": line, "text": text, "role": msg["role"]})

    def _on_copy(self, _action, param) -> None:
        if not (parsed := self._parse_bubble(param)):
            return
        _msg, _line, text, att = parsed
        clip = self.get_clipboard()
        if att is not None and is_image(att) and (texture := load_texture(attachment_path(att))):
            clip.set_texture(texture)
        else:
            value = str(attachment_path(att)) if att is not None else text
            clip.set_content(Gdk.ContentProvider.new_for_bytes("text/plain;charset=utf-8",
                                                               GLib.Bytes.new(value.encode())))
        self.window.toast(Adw.Toast(title="Copié", timeout=2))

    def _on_react(self, _action, param) -> None:
        mid, line, emoji = param.get_string().split("|", 2)
        self.conv.react(mid, int(line), emoji)

    def _on_open(self, _action, param) -> None:
        if (parsed := self._parse_bubble(param)) and parsed[3] is not None:
            _open_file(self, attachment_path(parsed[3]))

    def _on_edit_msg(self, _action, param) -> None:
        previous, self._editing = self._editing, param.get_string()
        if previous:
            self._render(previous)
        self._render(self._editing)

    def _stop_editing(self) -> None:
        mid, self._editing = self._editing, None
        if mid:
            self._render(mid)

    def _undo_toast(self, label: str, snapshot: list[dict]) -> None:
        toast = Adw.Toast(title=label, button_label="Annuler", timeout=6)
        toast.connect("button-clicked", lambda *_: self.conv.restore(snapshot))
        self.window.toast(toast)

    def _on_rewind(self, _action, param) -> None:
        snapshot, n = self.conv.rewind(param.get_string())
        if n:
            self._undo_toast(f"{n} message{'s' if n > 1 else ''} supprimé{'s' if n > 1 else ''}", snapshot)

    def _on_delete_msg(self, _action, param) -> None:
        if self.conv.get(param.get_string()):
            self._undo_toast("Message supprimé", self.conv.remove([param.get_string()]))

    def _on_clear(self, *_):
        dialog = Adw.AlertDialog(heading="Effacer la conversation ?")
        dialog.add_response("cancel", "Annuler")
        dialog.add_response("clear", "Effacer")
        dialog.set_response_appearance("clear", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.connect("response", lambda _d, r: r == "clear" and self.conv.clear())
        dialog.present(self.window)
