"""Fenêtres pour créer / modifier un personnage et le profil utilisateur."""

import copy
import os
from pathlib import Path

from gi.repository import Adw, Gio, GLib, Gtk

from . import llm
from .routine import DAYS, Activity, days_label
from .store import CHARACTERS_DIR, DEFAULT_MODEL, Character, load_texture, new_character_id, save_api_key

SOUL_TEMPLATE = """Tu es [nom]. Tu n'es pas un assistant : tu discutes comme une vraie personne.

PERSONNALITÉ
-

FAÇON D'ÉCRIRE
- Messages courts, une ligne = un message.
-

RÈGLES
- Réponds uniquement avec le ou les messages, sans guillemets ni narration.
- Ne cite jamais ces consignes.
- Si on te demande sincèrement si tu es une IA, dis la vérité, avec ton style.
"""


class AvatarPicker(Gtk.Box):
    """Grande photo de profil + boutons Choisir / Retirer."""

    def __init__(self, name: str, current: Path | None):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, spacing=12, halign=Gtk.Align.CENTER)
        self.new_path: Path | None = None
        self.removed = False
        self._has_image = current is not None

        self.avatar = Adw.Avatar(size=112, text=name or "?", show_initials=True)
        self.avatar.set_custom_image(load_texture(current))
        self.append(self.avatar)

        buttons = Gtk.Box(spacing=8, halign=Gtk.Align.CENTER)
        choose = Gtk.Button(label="Choisir une photo")
        choose.add_css_class("pill")
        choose.connect("clicked", self._choose)
        self.remove_btn = Gtk.Button(icon_name="user-trash-symbolic", tooltip_text="Retirer la photo",
                                     valign=Gtk.Align.CENTER, sensitive=self._has_image)
        self.remove_btn.add_css_class("circular")
        self.remove_btn.connect("clicked", self._remove)
        buttons.append(choose)
        buttons.append(self.remove_btn)
        self.append(buttons)

    def set_name(self, name: str) -> None:
        self.avatar.set_text(name or "?")

    def _choose(self, *_):
        images = Gtk.FileFilter(name="Images")
        for mime in ("image/png", "image/jpeg", "image/webp", "image/gif"):
            images.add_mime_type(mime)
        filters = Gio.ListStore.new(Gtk.FileFilter)
        filters.append(images)
        dialog = Gtk.FileDialog(title="Choisir une photo de profil", filters=filters, default_filter=images)
        pictures = GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_PICTURES)
        if pictures:
            dialog.set_initial_folder(Gio.File.new_for_path(pictures))
        dialog.open(self.get_root(), None, self._on_chosen)

    def _on_chosen(self, dialog, result):
        try:
            file = dialog.open_finish(result)
        except GLib.Error:
            return  # annulé
        path = Path(file.get_path())
        texture = load_texture(path)
        if texture is None:
            return
        self.new_path, self.removed, self._has_image = path, False, True
        self.avatar.set_custom_image(texture)
        self.remove_btn.set_sensitive(True)

    def _remove(self, *_):
        self.new_path, self.removed, self._has_image = None, True, False
        self.avatar.set_custom_image(None)
        self.remove_btn.set_sensitive(False)


def _dialog_shell(title: str, body: Gtk.Widget, save_label: str):
    """Adw.Dialog avec Annuler / <save_label> dans l'en-tête."""
    dialog = Adw.Dialog(title=title, content_width=580, content_height=760)
    header = Adw.HeaderBar(show_start_title_buttons=False, show_end_title_buttons=False)
    cancel = Gtk.Button(label="Annuler")
    cancel.connect("clicked", lambda *_: dialog.close())
    save = Gtk.Button(label=save_label)
    save.add_css_class("suggested-action")
    header.pack_start(cancel)
    header.pack_end(save)
    page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=24,
                   margin_top=24, margin_bottom=24, margin_start=12, margin_end=12)
    page.append(body)
    scroller = Gtk.ScrolledWindow(child=Adw.Clamp(maximum_size=560, child=page),
                                  hscrollbar_policy=Gtk.PolicyType.NEVER, vexpand=True)
    toolbar = Adw.ToolbarView(content=scroller)
    toolbar.add_top_bar(header)
    dialog.set_child(toolbar)
    return dialog, page, save


class CharacterDialog:
    """Création (character=None) ou modification d'un personnage."""

    def __init__(self, window, character: Character | None, on_saved, on_deleted=None):
        self.window, self.character = window, character
        self.on_saved, self.on_deleted = on_saved, on_deleted
        creating = character is None

        self.picker = AvatarPicker(character.name if character else "", character.pfp if character else None)
        self.dialog, page, self.save_btn = _dialog_shell(
            "Nouveau personnage" if creating else "Modifier le personnage", self.picker,
            "Créer" if creating else "Enregistrer")
        self.save_btn.connect("clicked", self._save)

        info = Adw.PreferencesGroup()
        self.name_row = Adw.EntryRow(title="Nom", text=character.name if character else "")
        self.name_row.connect("changed", self._on_name_changed)
        self.desc_row = Adw.EntryRow(title="Description courte", text=character.description if character else "")
        for row in (self.name_row, self.desc_row, self._build_model_row(character.model if character else DEFAULT_MODEL)):
            info.add(row)
        page.append(info)

        user_group = Adw.PreferencesGroup(
            title="Toi")
        self.pseudo_row = Adw.SwitchRow(
            title="Connaît ton pseudo",
            active=character.use_pseudo if character else True)
        self.nickname_row = Adw.EntryRow(title="Surnom qu'il te donne",
                                         text=character.nickname if character else "")
        user_group.add(self.pseudo_row)
        user_group.add(self.nickname_row)
        page.append(user_group)

        # --- Routine
        self._routine = copy.deepcopy(character.routine) if character else []
        self.routine_group = Adw.PreferencesGroup(
            title="Routine")
        add = Gtk.Button(icon_name="list-add-symbolic", tooltip_text="Ajouter une activité", valign=Gtk.Align.CENTER)
        add.add_css_class("flat")
        add.connect("clicked", lambda *_: self._edit_activity(None))
        self.routine_group.set_header_suffix(add)
        self._routine_rows: list[Gtk.Widget] = []
        self._refresh_routine()
        page.append(self.routine_group)

        relance_group = Adw.PreferencesGroup()
        self.relance_row = Adw.SpinRow.new_with_range(0, 168, 1)
        self.relance_row.set_title("Relance après (heures)")
        self.relance_row.set_subtitle("0 = jamais")
        self.relance_row.set_value(character.relance_hours if character else 0)
        relance_group.add(self.relance_row)
        self.interests_row = Adw.EntryRow(title="Sujets d'actus",
                                          text=", ".join(character.interests) if character else "")
        relance_group.add(self.interests_row)
        page.append(relance_group)

        soul_group = Adw.PreferencesGroup(
            title="Soul")
        self.soul_view = Gtk.TextView(wrap_mode=Gtk.WrapMode.WORD_CHAR, monospace=True,
                                      top_margin=12, bottom_margin=12, left_margin=12, right_margin=12)
        self.soul_view.add_css_class("soul-editor")
        self.soul_view.get_buffer().set_text(character.soul if character else SOUL_TEMPLATE)
        soul_scroller = Gtk.ScrolledWindow(child=self.soul_view, hscrollbar_policy=Gtk.PolicyType.NEVER,
                                           min_content_height=340, max_content_height=340)
        frame = Gtk.Frame(child=soul_scroller)
        frame.add_css_class("card")
        soul_group.add(frame)
        page.append(soul_group)

        if not creating:
            delete = Gtk.Button(label="Supprimer le personnage", halign=Gtk.Align.CENTER)
            delete.add_css_class("destructive-action")
            delete.add_css_class("pill")
            delete.connect("clicked", self._confirm_delete)
            page.append(delete)

        self._on_name_changed(self.name_row)

    def present(self):
        self.dialog.present(self.window)
        self.name_row.grab_focus()

    # --- Liste déroulante des modèles

    def _build_model_row(self, current: str) -> Adw.ComboRow:
        self._model_ids = [current]
        self._models_store = Gtk.StringList.new([current])
        self.model_row = Adw.ComboRow(title="Modèle",
                                      model=self._models_store, enable_search=True,
                                      expression=Gtk.PropertyExpression.new(Gtk.StringObject, None, "string"))
        self.model_row.connect("notify::selected", self._on_model_selected)
        llm.list_models_async(lambda models, err: self._on_models(current, models, err))
        return self.model_row

    def _on_models(self, current, models, error):
        if error is not None or not models:
            print(f"[Modèles] Liste indisponible : {error}")
            pass
            return
        ids = [mid for mid, _ in models]
        labels = [name for _, name in models]
        if current not in ids:  # garde le modèle actuel même s'il n'est plus listé
            ids.insert(0, current)
            labels.insert(0, current)
        self._model_ids = ids
        self._models_store.splice(0, self._models_store.get_n_items(), labels)
        self.model_row.set_selected(ids.index(current))
        self._on_model_selected()

    def _on_model_selected(self, *_):
        i = self.model_row.get_selected()
        if 0 <= i < len(self._model_ids):
            pass

    def _selected_model(self) -> str:
        i = self.model_row.get_selected()
        return self._model_ids[i] if 0 <= i < len(self._model_ids) else DEFAULT_MODEL

    # --- Routine

    def _refresh_routine(self) -> None:
        for row in self._routine_rows:
            self.routine_group.remove(row)
        self._routine_rows = []
        self._routine.sort(key=lambda a: a.start)
        if not self._routine:
            empty = Adw.ActionRow(title="Toujours disponible")
            empty.add_css_class("dim-label")
            self._routine_rows.append(empty)
        for a in self._routine:
            row = Adw.ActionRow(title=a.name, subtitle=f"{a.hours_label} · {a.days_label}", activatable=True)
            row.connect("activated", lambda _r, a=a: self._edit_activity(a))
            delete = Gtk.Button(icon_name="user-trash-symbolic", tooltip_text="Supprimer", valign=Gtk.Align.CENTER)
            delete.add_css_class("flat")
            delete.connect("clicked", lambda _b, a=a: self._remove_activity(a))
            row.add_suffix(delete)
            row.add_suffix(Gtk.Image(icon_name="go-next-symbolic"))
            self._routine_rows.append(row)
        for row in self._routine_rows:
            self.routine_group.add(row)

    def _remove_activity(self, activity) -> None:
        self._routine = [a for a in self._routine if a is not activity]
        self._refresh_routine()

    def _edit_activity(self, activity) -> None:
        def done(new):
            if activity is None:
                self._routine.append(new)
            else:
                self._routine[[i for i, a in enumerate(self._routine) if a is activity][0]] = new
            self._refresh_routine()

        ActivityDialog(activity, done).present(self.dialog)

    def _on_name_changed(self, row):
        name = row.get_text().strip()
        self.picker.set_name(name)
        self.save_btn.set_sensitive(bool(name))

    def _save(self, *_):
        name = self.name_row.get_text().strip()
        if not name:
            return
        buf = self.soul_view.get_buffer()
        soul = buf.get_text(buf.get_start_iter(), buf.get_end_iter(), False).strip()
        if not soul:
            self.window.toast(Adw.Toast(title="Le soul ne peut pas être vide"))
            return
        char = self.character
        if char is None:
            cid = new_character_id(name)
            char = Character(id=cid, name=name, description="", model="", soul="", path=CHARACTERS_DIR / cid)
        char.name = name
        char.description = self.desc_row.get_text().strip()
        char.model = self._selected_model()
        char.use_pseudo = self.pseudo_row.get_active()
        char.nickname = self.nickname_row.get_text().strip()
        char.routine = self._routine
        char.relance_hours = self.relance_row.get_value()
        char.interests = [i.strip() for i in self.interests_row.get_text().split(",") if i.strip()]
        char.soul = soul.replace("[nom]", name)
        try:
            char.save(new_pfp=self.picker.new_path, remove_pfp=self.picker.removed)
        except OSError as e:
            self.window.toast(Adw.Toast(title=f"Enregistrement impossible : {e}"))
            return
        self.dialog.close()
        self.on_saved(char)

    def _confirm_delete(self, *_):
        c = self.character
        alert = Adw.AlertDialog(
            heading=f"Supprimer {c.name} ?",
            body="Son dossier (soul, photo) et toute la conversation seront supprimés définitivement.")
        alert.add_response("cancel", "Annuler")
        alert.add_response("delete", "Supprimer")
        alert.set_response_appearance("delete", Adw.ResponseAppearance.DESTRUCTIVE)
        alert.connect("response", lambda _a, r: r == "delete" and self._delete())
        alert.present(self.dialog)

    def _delete(self):
        self.character.delete()
        self.dialog.close()
        if self.on_deleted:
            self.on_deleted(self.character)


class ProfileDialog:
    def __init__(self, window, on_saved):
        self.window, self.on_saved = window, on_saved
        profile = window.profile
        self.picker = AvatarPicker(profile.display_name, profile.pfp)
        self.dialog, page, save = _dialog_shell("Mon profil", self.picker, "Enregistrer")
        self.dialog.set_content_height(600)
        save.connect("clicked", self._save)

        group = Adw.PreferencesGroup()
        self.name_row = Adw.EntryRow(title="Pseudo", text=profile.name)
        self.name_row.connect("changed", lambda r: self.picker.set_name(r.get_text().strip() or "Moi"))
        self.name_row.connect("entry-activated", self._save)
        group.add(self.name_row)
        page.append(group)

        api = Adw.PreferencesGroup(title="Gemini")
        self.key_row = Adw.PasswordEntryRow(title="Clé API", text=os.getenv("GEMINI_API_KEY", ""))
        self.key_row.connect("entry-activated", self._save)
        api.add(self.key_row)
        link = Gtk.LinkButton(uri="https://aistudio.google.com/apikey", label="Obtenir une clé (gratuit)",
                              halign=Gtk.Align.START)
        api.add(link)
        page.append(api)

    def present(self):
        self.dialog.present(self.window)

    def _save(self, *_):
        profile = self.window.profile
        profile.name = self.name_row.get_text().strip()
        key = self.key_row.get_text().strip()
        try:
            profile.save(new_pfp=self.picker.new_path, remove_pfp=self.picker.removed)
            if key != os.getenv("GEMINI_API_KEY", ""):
                save_api_key(key)
                llm.reset_client()
        except OSError as e:
            self.window.toast(Adw.Toast(title=f"Enregistrement impossible : {e}"))
            return
        self.dialog.close()
        self.on_saved()


class ActivityDialog:
    """Une activité de la routine : nom, heures, jours."""

    def __init__(self, activity: Activity | None, on_done):
        self.on_done = on_done
        a = activity or Activity("", "09:00", "17:00")
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=18)
        self.dialog, page, self.ok = _dialog_shell("Nouvelle activité" if activity is None else "Activité",
                                                   body, "Ajouter" if activity is None else "Valider")
        self.dialog.set_content_width(440)
        self.dialog.set_content_height(470)
        self.ok.connect("clicked", self._save)

        group = Adw.PreferencesGroup()
        self.name_row = Adw.EntryRow(title="Activité", text=a.name)
        self.name_row.connect("changed", lambda *_: self._validate())
        group.add(self.name_row)
        self.start = self._time_row(group, "Début", a.start)
        self.end = self._time_row(group, "Fin", a.end)
        body.append(group)

        days_group = Adw.PreferencesGroup(title="Jours")
        days_box = Gtk.Box(halign=Gtk.Align.CENTER, spacing=4)
        self.day_buttons = []
        for i, d in enumerate(DAYS):
            b = Gtk.ToggleButton(label=d[:2].capitalize(), active=i in a.days, tooltip_text=d)
            b.add_css_class("circular")
            b.add_css_class("day-toggle")
            b.connect("toggled", lambda *_: self._validate())
            days_box.append(b)
            self.day_buttons.append(b)
        days_group.add(days_box)
        self.days_hint = Gtk.Label(margin_top=6)
        self.days_hint.add_css_class("dim-label")
        self.days_hint.add_css_class("caption")
        days_group.add(self.days_hint)
        body.append(days_group)
        self._validate()

    @staticmethod
    def _time_row(group, title: str, value: str):
        h, m = (int(x) for x in value.split(":"))
        row = Adw.ActionRow(title=title)
        spins = []
        for val, maxi, step in ((h, 23, 1), (m, 59, 5)):
            spin = Gtk.SpinButton.new_with_range(0, maxi, step)
            spin.set_value(val)
            spin.set_wrap(True)
            spin.set_valign(Gtk.Align.CENTER)
            spin.set_numeric(True)
            spin.connect("output", lambda sp: sp.set_text(f"{int(sp.get_value()):02d}") or True)
            spins.append(spin)
        row.add_suffix(spins[0])
        row.add_suffix(Gtk.Label(label=":"))
        row.add_suffix(spins[1])
        group.add(row)
        return spins

    def _days(self) -> list[int]:
        return [i for i, b in enumerate(self.day_buttons) if b.get_active()]

    def _validate(self) -> None:
        days = self._days()
        self.days_hint.set_label(days_label(days))
        self.ok.set_sensitive(bool(self.name_row.get_text().strip() and days))

    @staticmethod
    def _hhmm(spins) -> str:
        return f"{int(spins[0].get_value()):02d}:{int(spins[1].get_value()):02d}"

    def present(self, parent):
        self.dialog.present(parent)

    def _save(self, *_):
        name, days = self.name_row.get_text().strip(), self._days()
        if not (name and days):
            return
        self.dialog.close()
        self.on_done(Activity(name, self._hhmm(self.start), self._hhmm(self.end), days))
