#!/usr/bin/env python3
"""Fava Bean : lance l'application de bureau."""

import os
import sys
from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fava.app import FavaBeanApp  # noqa: E402

if __name__ == "__main__":
    app = FavaBeanApp()
    if os.environ.get("FAVA_SMOKE_TEST"):  # vérification automatique de la version empaquetée
        from gi.repository import GLib

        app.connect("activate", lambda a: GLib.timeout_add_seconds(5, lambda: a.quit() or False))
    sys.exit(app.run(sys.argv))
